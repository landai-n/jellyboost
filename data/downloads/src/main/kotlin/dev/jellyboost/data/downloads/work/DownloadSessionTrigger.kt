package dev.jellyboost.data.downloads.work

import dev.jellyboost.core.common.StartOnce
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.common.runCatchingUnlessCancelled
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.identity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts the download queue for whichever identity the session lands on.
 *
 * The queue only ever drains the active server's rows, and holds every other server's — so the moment
 * the session becomes somebody, that identity's waiting rows need a run, and a transfer still fetching
 * for the identity just left needs stopping. Nothing else would do either: a run that parked for want
 * of a session sits out WorkManager's backoff, and a row of the old server mid-file keeps transferring
 * until its next file boundary.
 *
 * Fires on every change to a new non-null identity, including signing back in as the one signed out of.
 */
@Singleton
class DownloadSessionTrigger
    @Inject
    internal constructor(
        private val sessionRepository: SessionRepository,
        private val downloadDao: DownloadDao,
        private val scheduler: DownloadScheduler,
        @ApplicationScope private val scope: CoroutineScope,
    ) {
        private val startOnce = StartOnce()

        /** Begins watching the session. Idempotent — see [StartOnce]. */
        fun start() {
            startOnce {
                scope.launch { identities().collect { kick(it) } }
            }
        }

        /** `distinctUntilChanged` before the null filter, so sign-out and back in again is a change. */
        internal fun identities(): Flow<SessionIdentity> =
            sessionRepository.sessionState
                .map { it.identity }
                .distinctUntilChanged()
                .filterNotNull()

        /**
         * A restart cancels the running job, which costs a live transcode every byte it had, so it is only
         * issued when the job is not already serving [identity]:
         * - runnable rows of [identity] and no transfer of its own → restart, which also stops another
         *   server's transfer;
         * - [identity]'s own transfer under way → join it;
         * - nothing of [identity]'s, but another server's transfer → stop it;
         * - otherwise nothing: an empty run would only flash a notification.
         *
         * A failure is transient by nature — the rows stay in Room, and the next identity change or
         * mutation kicks again — so it is logged, never thrown into the collector.
         */
        internal suspend fun kick(identity: SessionIdentity) {
            runCatchingUnlessCancelled {
                val pending = downloadDao.pending()
                val (own, others) = pending.partition { it.serverId == identity.serverId }
                val ownTransfer = own.any { it.status == DownloadStatus.DOWNLOADING }
                val ownRunnable = own.any { it.status == DownloadStatus.QUEUED }
                val otherTransfer = others.any { it.status == DownloadStatus.DOWNLOADING }
                when {
                    ownTransfer -> scheduler.ensureRunning()
                    ownRunnable -> scheduler.restart()
                    otherTransfer -> scheduler.stop()
                }
            }.onFailure { Timber.w(it, "Could not start the download queue for the new session") }
        }
    }
