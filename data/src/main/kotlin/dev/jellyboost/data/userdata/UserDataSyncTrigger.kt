package dev.jellyboost.data.userdata

import android.database.sqlite.SQLiteException
import dev.jellyboost.core.common.StartOnce
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.identity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Drains at the moments a failed write cannot ask for itself: **app start**, **every return to the
 * network**, and **every switch to another identity while online**. An offline write never enqueues
 * anything and waits for this trigger; a process killed with rows pending leaves nothing enqueued for
 * WorkManager to persist; `NetworkType.CONNECTED` only revives a job that is still pending, not one
 * that exhausted its retries; and an account switched to may hold rows its last session left behind.
 * [drainableIdentity] covers all three with one path. Its first value is deliberately not dropped:
 * it is the app-start check.
 *
 * The count query guards the enqueue so a normal launch costs one indexed `COUNT(*)` and no work.
 * It counts the active identity's rows only: another account's pending rows are not this session's
 * to drain, and a worker scheduled for them would find nothing it may push.
 */
@Singleton
class UserDataSyncTrigger
    @Inject
    internal constructor(
        private val connectionState: ConnectionStateProvider,
        private val userDataDao: UserDataDao,
        private val sessionRepository: SessionRepository,
        private val scheduler: UserDataSyncScheduler,
        @ApplicationScope private val scope: CoroutineScope,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) {
        private val startOnce = StartOnce()

        fun start() {
            startOnce {
                scope.launch { drainableIdentity().collect { enqueueIfPending(it) } }
            }
        }

        /** The signed-in identity while online, once per online stretch and once per switch within one. */
        private fun drainableIdentity(): Flow<SessionIdentity> =
            combine(
                connectionState.state.map { it.isOnline }.distinctUntilChanged(),
                sessionRepository.sessionState.map { it.identity }.distinctUntilChanged(),
            ) { isOnline, identity -> identity.takeIf { isOnline } }
                .distinctUntilChanged()
                .filterNotNull()

        suspend fun enqueueIfPending(identity: SessionIdentity) {
            val pending =
                try {
                    withContext(ioDispatcher) { userDataDao.countPendingSync(identity.serverId, identity.userId) }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: SQLiteException) {
                    Timber.w(error, "Could not count pending user-data rows")
                    return
                }

            if (pending == 0) return

            Timber.i("%d user-data row(s) pending and the server is reachable; scheduling a sync", pending)
            // Not KEEP: a worker parked in a long backoff from an earlier outage would swallow this drain.
            scheduler.enqueueReplacingParked()
        }
    }
