package dev.jellyboost.data.userdata

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.jellyboost.core.common.runCatchingUnlessCancelled
import kotlinx.coroutines.flow.first
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Behind an interface so the local-first write path is unit-testable without WorkManager. */
internal interface UserDataSyncScheduler {
    /** Unique work: a second call while one is pending is a no-op. */
    fun enqueue()

    /**
     * A drain as soon as the network allows, for a moment that may have made rows sendable the pending one never
     * saw (back online, another account, app start): one waiting out a long backoff is replaced, a running one kept.
     */
    suspend fun enqueueReplacingParked()
}

/** A running drain lists the pending rows itself; anything else is merely waiting and must not hold up a new one. */
internal fun policyReplacingParked(states: List<WorkInfo.State>): ExistingWorkPolicy =
    if (WorkInfo.State.RUNNING in states) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE

@Singleton
internal class WorkManagerUserDataSyncScheduler
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : UserDataSyncScheduler {
        override fun enqueue() = enqueue(ExistingWorkPolicy.KEEP)

        override suspend fun enqueueReplacingParked() {
            val states =
                runCatchingUnlessCancelled {
                    WorkManager
                        .getInstance(context)
                        .getWorkInfosForUniqueWorkFlow(UserDataSyncWorker.UNIQUE_WORK_NAME)
                        .first()
                        .map { it.state }
                }.getOrElse {
                    Timber.w(it, "Could not read the user-data sync worker's state")
                    emptyList()
                }
            enqueue(policyReplacingParked(states))
        }

        private fun enqueue(policy: ExistingWorkPolicy) {
            val request =
                OneTimeWorkRequestBuilder<UserDataSyncWorker>()
                    .setConstraints(
                        Constraints
                            .Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .build(),
                    ).setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        BACKOFF_SECONDS,
                        TimeUnit.SECONDS,
                    ).build()

            // KEEP for a failed run: the worker drains whatever is pending when it runs, so a burst of
            // failed toggles must not push the one scheduled run further into the future.
            runCatching {
                WorkManager
                    .getInstance(context)
                    .enqueueUniqueWork(UserDataSyncWorker.UNIQUE_WORK_NAME, policy, request)
            }.onFailure {
                // Losing the retry must not break the local write that triggered it — the row keeps
                // `toBeSynced = true`.
                Timber.w(it, "Could not enqueue the user-data sync worker")
            }
        }

        private companion object {
            /** WorkManager's own minimum backoff; anything smaller is silently clamped anyway. */
            const val BACKOFF_SECONDS = 30L
        }
    }
