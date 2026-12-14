package dev.jellyboost.data.userdata

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Behind an interface so the local-first write path is unit-testable without WorkManager. */
internal interface UserDataSyncScheduler {
    /** A [Drain.BACKOFF] drain: a second call while one is pending, or backing off, is a no-op. */
    fun enqueue()

    /** A [Drain.TRIGGERED] drain, now, whatever the backoff drain is doing. */
    fun enqueueTriggered()
}

/**
 * The two drains, under two unique names, so that neither can hold the other up. Both run the same `sync()`,
 * whose mutex makes two of them at once safe.
 */
internal enum class Drain(
    val uniqueName: String,
    val policy: ExistingWorkPolicy,
    val retriesWithBackoff: Boolean,
) {
    /**
     * After a failed run. Exponential backoff from 30 s; `KEEP`, since it drains whatever is pending when it runs
     * and a burst of failed writes must not push the one scheduled run further out.
     */
    BACKOFF("user-data-sync", ExistingWorkPolicy.KEEP, retriesWithBackoff = true),

    /**
     * App start, back online, another account: a moment that may have made rows sendable. Never retries, so it is
     * never parked in a backoff; `REPLACE`, so one still running for the moment before (the previous account, the
     * attempt the outage failed) gives way to this one. A failed run hands over to [BACKOFF].
     */
    TRIGGERED("user-data-sync-trigger", ExistingWorkPolicy.REPLACE, retriesWithBackoff = false),
}

@Singleton
internal class WorkManagerUserDataSyncScheduler
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : UserDataSyncScheduler {
        override fun enqueue() = enqueue(Drain.BACKOFF)

        override fun enqueueTriggered() = enqueue(Drain.TRIGGERED)

        private fun enqueue(drain: Drain) {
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
                    ).setInputData(workDataOf(UserDataSyncWorker.KEY_DRAIN to drain.name))
                    .build()

            runCatching {
                WorkManager
                    .getInstance(context)
                    .enqueueUniqueWork(drain.uniqueName, drain.policy, request)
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
