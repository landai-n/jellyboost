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
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/** Behind an interface so the local-first write path is unit-testable without WorkManager. */
internal interface UserDataSyncScheduler {
    /** Unique work: a second call while one is pending is a no-op. */
    fun enqueue()

    /**
     * A drain as soon as the network allows, for a moment that may have made rows sendable the pending one never
     * saw (back online, another account, app start): one waiting out a long backoff is replaced; a running one is
     * kept and told to hand over to a fresh drain when it ends ([DrainFollowUp]).
     */
    suspend fun enqueueReplacingParked()

    /** From the running drain itself: a fresh drain, with no backoff, once this one has ended in success. */
    fun enqueueAfterCurrent()
}

/**
 * Asked for while a drain was running: its listing, its session or its last request may predate the moment that
 * asked (a switch, a reconnect), so it hands over to a fresh drain instead of retrying with its own backoff.
 */
@Singleton
internal class DrainFollowUp
    @Inject
    constructor() {
        private val requested = AtomicBoolean(false)

        fun request() = requested.set(true)

        fun take(): Boolean = requested.getAndSet(false)
    }

/**
 * Anything merely waiting (a backoff, the network) is replaced. A running drain is kept, since replacing it would
 * cancel it mid-request, and asked to hand over to a fresh one when it ends.
 */
internal fun DrainFollowUp.policyReplacingParked(states: List<WorkInfo.State>): ExistingWorkPolicy =
    if (WorkInfo.State.RUNNING in states) {
        request()
        ExistingWorkPolicy.KEEP
    } else {
        ExistingWorkPolicy.REPLACE
    }

@Singleton
internal class WorkManagerUserDataSyncScheduler
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val followUp: DrainFollowUp,
    ) : UserDataSyncScheduler {
        override fun enqueue() = enqueue(ExistingWorkPolicy.KEEP)

        // Appended, so it starts once the calling drain has succeeded; REPLACE would cancel the caller itself.
        override fun enqueueAfterCurrent() = enqueue(ExistingWorkPolicy.APPEND_OR_REPLACE)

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
            enqueue(followUp.policyReplacingParked(states))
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
