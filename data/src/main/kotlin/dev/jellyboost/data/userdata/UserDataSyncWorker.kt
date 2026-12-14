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
 * Enqueued by a failed local push, by app start with rows pending, and by every transition back to
 * `ConnectionState.ONLINE`. Any of the three can run before `MainViewModel` restored the session — a
 * reconnect right after process death races it — hence the [SessionGate] check in [doWork].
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
        private val followUp: DrainFollowUp,
    ) : CoroutineWorker(appContext, workerParameters) {
        /**
         * A failed drain is [Result.retry], never [Result.failure]: the rows are still pending, and
         * a permanent failure would silently strand the user's watch state on the device.
         */
        @Suppress("TooGenericExceptionCaught")
        override suspend fun doWork(): Result {
            val identity = sessionGate.activeIdentity()
            if (identity == null) {
                Timber.i("No session yet; the user-data sync will be retried")
                return Result.retry()
            }

            return try {
                val decision = syncer.sync(identity).workDecision(followUpRequested = followUp.take())
                if (decision.freshDrain) scheduler.enqueueAfterCurrent()
                decision.result
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                // An exception outside the mapped taxonomy must not kill the work chain; the pending
                // rows are untouched and the next attempt sees them again.
                Timber.e(error, "User-data sync failed unexpectedly")
                Result.retry()
            }
        }

        companion object {
            /** Unique-work name; one drain at a time, app-wide. */
            const val UNIQUE_WORK_NAME = "user-data-sync"
        }
    }

/** What a drain tells WorkManager, and whether a fresh drain follows it. */
internal data class WorkDecision(
    val result: ListenableWorker.Result,
    val freshDrain: Boolean,
)

/**
 * A drained queue is a success. A failed one retries with backoff, unless a reconnect or a switch asked for a drain
 * while this one ran ([followUpRequested]): then it hands over to a fresh drain, which starts with no backoff, as
 * does a drain stopped by a switch ([SyncOutcome.IDENTITY_CHANGED]) — a retry would make the identity now signed in
 * wait out the backoff the previous one built up, up to five hours.
 */
internal fun SyncOutcome.workDecision(followUpRequested: Boolean): WorkDecision =
    when (this) {
        SyncOutcome.NOTHING_PENDING, SyncOutcome.DRAINED ->
            WorkDecision(ListenableWorker.Result.success(), freshDrain = followUpRequested)

        SyncOutcome.IDENTITY_CHANGED -> WorkDecision(ListenableWorker.Result.success(), freshDrain = true)

        SyncOutcome.RETRY ->
            if (followUpRequested) {
                WorkDecision(ListenableWorker.Result.success(), freshDrain = true)
            } else {
                WorkDecision(ListenableWorker.Result.retry(), freshDrain = false)
            }
    }
