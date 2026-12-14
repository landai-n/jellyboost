package dev.jellyboost.data.userdata

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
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
 * The two drains, under two unique names, so that a backoff one can never hold up a trigger. Both are the same
 * worker, each retrying with its own exponential backoff from 30 s, and run the same `sync()`, whose mutex makes
 * two of them at once safe.
 */
internal enum class Drain(
    val uniqueName: String,
    val policy: ExistingWorkPolicy,
) {
    /**
     * After a failed in-app run. `KEEP`, since it drains whatever is pending when it runs and a burst of failed
     * writes must not push the one scheduled run further out.
     */
    BACKOFF("user-data-sync", ExistingWorkPolicy.KEEP),

    /**
     * App start, back online, another account: a moment that may have made rows sendable. `REPLACE`, so a triggered
     * drain still backing off, or running, for the moment before (an earlier outage, the previous account) gives
     * way to a fresh one with a fresh backoff.
     */
    TRIGGERED("user-data-sync-trigger", ExistingWorkPolicy.REPLACE),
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
                    ).build()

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
