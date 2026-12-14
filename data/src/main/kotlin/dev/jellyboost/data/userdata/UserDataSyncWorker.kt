package dev.jellyboost.data.userdata

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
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
    ) : CoroutineWorker(appContext, workerParameters) {
        /**
         * A failed drain is [Result.retry] with its own drain's backoff, never [Result.failure]: the rows are still
         * pending, and a permanent failure would silently strand the user's watch state on the device. Both drains
         * behave alike here; only their unique names and policies differ ([Drain]).
         */
        override suspend fun doWork(): Result = if (drainFailed()) Result.retry() else Result.success()

        /**
         * No session is a failure, for either drain: [SessionGate.activeIdentity] has already tried to restore it,
         * so what is left is a restore that failed, perhaps for a moment, and a trigger does not fire again for the
         * same session. With no stored session at all the retry only waits, and the next trigger replaces it.
         */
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
    }

/**
 * A session switch ([SyncOutcome.IDENTITY_CHANGED]) is no failure: the switch's own trigger drains the account
 * now signed in, and the previous one's rows wait for its next session.
 */
internal val SyncOutcome.needsRetry: Boolean
    get() = this == SyncOutcome.RETRY
