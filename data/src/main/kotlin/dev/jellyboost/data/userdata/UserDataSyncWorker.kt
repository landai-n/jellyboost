package dev.jellyboost.data.userdata

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.jellyboost.core.network.session.SessionGate
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * Thin on purpose: the session check is [SessionGate]'s and the decision matrix is
 * [UserDataSyncer]'s, both JVM-testable, while a `CoroutineWorker` only runs on a device.
 *
 * Runs as either [Drain]: the backoff one, enqueued after a failed run, or the triggered one, enqueued by app
 * start with rows pending, by every transition back to `ConnectionState.ONLINE` and by an account switch while
 * online. Any of them can run before `MainViewModel` restored the session — a reconnect right after process death
 * races it — hence the [SessionGate] check.
 */
@HiltWorker
internal class UserDataSyncWorker
    @AssistedInject
    constructor(
        @Assisted appContext: Context,
        @Assisted workerParameters: WorkerParameters,
        private val sessionGate: SessionGate,
        private val syncer: UserDataSyncer,
        private val scheduler: UserDataSyncScheduler,
    ) : CoroutineWorker(appContext, workerParameters) {
        /**
         * A failed drain is never [Result.failure]: the rows are still pending, and a permanent failure would
         * silently strand the user's watch state on the device. How it retries is [Drain.decide]'s.
         */
        override suspend fun doWork(): Result {
            val drain = inputData.getString(KEY_DRAIN)?.let { name -> Drain.entries.find { it.name == name } }
            // Work enqueued before the two drains existed is the backoff one.
            val decision = (drain ?: Drain.BACKOFF).decide(needsRetry = drainFailed())
            if (decision.scheduleBackoffDrain) scheduler.enqueue()
            return decision.result
        }

        @Suppress("TooGenericExceptionCaught")
        private suspend fun drainFailed(): Boolean {
            val identity = sessionGate.activeIdentity()
            if (identity == null) {
                Timber.i("No session yet; the user-data sync will be retried")
                return true
            }
            return try {
                syncer.sync(identity).needsRetry
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                // An exception outside the mapped taxonomy must not kill the work chain; the pending
                // rows are untouched and the next attempt sees them again.
                Timber.e(error, "User-data sync failed unexpectedly")
                true
            }
        }

        companion object {
            /** Which [Drain] a request is, by name. */
            const val KEY_DRAIN = "drain"
        }
    }

/** What a drain tells WorkManager, and whether the backoff drain takes over from it. */
internal data class WorkDecision(
    val result: ListenableWorker.Result,
    val scheduleBackoffDrain: Boolean,
)

/**
 * A session switch ([SyncOutcome.IDENTITY_CHANGED]) is no failure: the switch's own trigger drains the account
 * now signed in, and the previous one's rows wait for its next session.
 */
internal val SyncOutcome.needsRetry: Boolean
    get() = this == SyncOutcome.RETRY

/** The backoff drain retries with its backoff; a triggered one never does, and hands over to the backoff drain. */
internal fun Drain.decide(needsRetry: Boolean): WorkDecision =
    when {
        !needsRetry -> WorkDecision(ListenableWorker.Result.success(), scheduleBackoffDrain = false)
        retriesWithBackoff -> WorkDecision(ListenableWorker.Result.retry(), scheduleBackoffDrain = false)
        else -> WorkDecision(ListenableWorker.Result.success(), scheduleBackoffDrain = true)
    }
