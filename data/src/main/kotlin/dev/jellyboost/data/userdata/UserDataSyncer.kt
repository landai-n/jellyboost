package dev.jellyboost.data.userdata

import android.database.sqlite.SQLiteException
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.runCatchingApi
import dev.jellyboost.core.network.session.SessionGate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import timber.log.Timber
import java.net.HttpURLConnection
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/** What [UserDataSyncWorker] turns into a WorkManager result. */
internal enum class SyncOutcome {
    NOTHING_PENDING,

    DRAINED,

    /** A transport failure stopped the run, or a row failed on the server and is retried later. */
    RETRY,

    /**
     * The client is no longer signed in as the identity the drain was started for. Not a failure of
     * the rows: they are untouched and wait for that identity's next online stretch.
     */
    IDENTITY_CHANGED,
}

/** What most-recent-wins decided for one row. Named so the tests can assert on the *rule*. */
internal enum class SyncResolution {
    PUSHED,

    ADOPTED,

    /** The server could not be reached: every row behind this one would fail the same way. */
    FAILED,

    /** The server answered this row's request with an error about the item; the rows behind it go on. */
    ITEM_FAILED,

    /** The item is gone from the server; the row was dropped rather than retried forever. */
    ABANDONED,

    /** The session moved to another identity around a request; the row was left exactly as it was. */
    STOPPED,
}

/**
 * **The one sender of user data.** A write never talks to a server: it stores its row local-first and calls
 * [requestSync]; [UserDataSyncWorker] calls [sync] for the offline, background and retry cases. Both run under
 * one [Mutex], so there is never a second request in flight for the same row, and nothing else in the app sends
 * user data.
 *
 * Per pending row of the active identity, under the mutex: read the row as it is now, take the server's state,
 * decide per field, push, then settle in one statement ([UserDataDao.settleSent]).
 * - **Most-recent-wins, per field.** A favourite the row changed is always pushed: the server's `lastPlayedDate`
 *   stamps playing, never favouriting. The played state ([UserDataEntity.playedChangedAt]) and the position
 *   ([UserDataEntity.playStateChangedAt]) are pushed only when this device wrote them after the server's
 *   `lastPlayedDate`; a tie goes to the server, which already holds that state. A field the row did not change
 *   keeps the server's value. A row written before the mask existed is decided whole on its `updatedAt`.
 * - **The settle** clears every field the row owed that this device has not written since the read — pushed or
 *   lost — and writes the server's value back over the ones it lost. A field written during the round trip keeps
 *   its newer value and stays owed for the next run, so nothing the server never received is ever marked sent.
 *
 * **Request volume.** The server's state is fetched per row, except for a row whose every owed field was written
 * inside the current uninterrupted online stretch ([OnlineStretch]) and that no run has failed on. Such a write
 * can lose only to a play made elsewhere between it and its push, the window the old immediate push had; it is
 * sent through its own endpoints alone, with no full state built from fields it did not change. Anything written
 * offline, before the process started, under another session or before a transport failure is fetched first.
 *
 * **Failures.** A transport failure stops the run: every row behind it would fail the same way, and the worker
 * retries with backoff. An error the server answers about one item marks that row and the run goes on; after
 * [ITEM_FAILURE_LIMIT] such runs in a row the row is left until [ITEM_RETRY_INTERVAL] has passed or it is written
 * again, still pending. A `404` drops the row (the item is gone) — only for the identity the client is signed in
 * as, since [SessionGate.currentIdentity] is re-checked before every request and before acting on its answer.
 *
 * A run that settles a played state or a position announces it ([UserDataEventBus.synced]), so a screen showing
 * server-derived membership refreshes once the server holds the change, not when it was only written here.
 */
@Singleton
internal class UserDataSyncer
    @Suppress(
        "LongParameterList",
    )
    @Inject
    constructor(
        private val userDataDao: UserDataDao,
        private val apiClient: ApiClient,
        private val sessionGate: SessionGate,
        private val eventBus: UserDataEventBus,
        private val clock: Clock,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        private val connectionState: ConnectionStateProvider,
        private val scheduler: UserDataSyncScheduler,
        @ApplicationScope private val scope: CoroutineScope,
    ) {
        private val mutex = Mutex()
        private val signalled = AtomicBoolean(false)
        private val running = AtomicBoolean(false)
        private val stretch = OnlineStretch(clock)

        init {
            scope.launch(ioDispatcher) {
                connectionState.state
                    .map { it.isOnline }
                    .distinctUntilChanged()
                    .collect(stretch::onConnectivity)
            }
        }

        /**
         * Sends what the signed-in identity owes, now, when online. Signals landing during a run make it run once
         * more rather than queueing; offline, nothing is sent and the rows wait for [UserDataSyncTrigger]. A row
         * [writtenFor] an account the client is not carrying (a session not restored yet, or another account) is
         * left to the worker, which waits for the session it drains.
         */
        fun requestSync(writtenFor: SessionIdentity? = null) {
            if (!connectionState.state.value.isOnline) return
            if (writtenFor != null && sessionGate.currentIdentity()?.isSameAccountAs(writtenFor) != true) {
                Timber.i("User data stays pending: the client is not signed in as the account it was written for")
                scheduler.enqueue()
                return
            }
            signalled.set(true)
            if (!running.compareAndSet(false, true)) return
            // On completion rather than in a `finally`: a launch into a cancelled scope never runs its body.
            scope.launch(ioDispatcher) { runWhileSignalled() }.invokeOnCompletion { failure ->
                running.set(false)
                // A signal that landed after the run's last check, while it was finishing.
                if (failure == null && signalled.get()) requestSync()
            }
        }

        private suspend fun runWhileSignalled() {
            while (signalled.getAndSet(false)) {
                val outcome =
                    try {
                        sessionGate.currentIdentity()?.let { sync(it) }
                    } catch (error: SQLiteException) {
                        Timber.w(error, "User data stays pending: the store could not be read or settled")
                        null
                    }
                if (outcome == null || outcome == SyncOutcome.RETRY || outcome == SyncOutcome.IDENTITY_CHANGED) {
                    // What the worker would retry with backoff; the next write tries again at once.
                    scheduler.enqueue()
                    return
                }
            }
        }

        suspend fun sync(identity: SessionIdentity): SyncOutcome =
            mutex.withLock { withContext(ioDispatcher) { drain(identity) } }

        private suspend fun drain(identity: SessionIdentity): SyncOutcome {
            if (sessionGate.currentIdentity() != identity) return identityChanged()
            stretch.restartUnlessFor(identity)
            val pending = userDataDao.getPendingSync(identity.serverId, identity.userId)
            if (pending.isEmpty()) return SyncOutcome.NOTHING_PENDING

            val now = clock.instant()
            val (resting, due) = pending.partition { it.syncRetryAfter?.isAfter(now) == true }
            if (resting.isNotEmpty()) {
                Timber.w("%d user-data row(s) the server keeps refusing wait for their retry time", resting.size)
            }
            Timber.i("Reconciling %d pending user-data row(s)", due.size)
            val run = Run(identity)
            val outcome = run.over(due)
            run.announce()
            return outcome
        }

        private fun identityChanged(): SyncOutcome {
            Timber.i("The session changed; the remaining user data waits for its own account")
            return SyncOutcome.IDENTITY_CHANGED
        }

        /** One pass over the due rows, and the played states and positions it settled. */
        private inner class Run(
            private val identity: SessionIdentity,
        ) {
            private val playedSettled = mutableSetOf<String>()
            private val positionsSettled = mutableSetOf<String>()

            suspend fun over(due: List<UserDataEntity>): SyncOutcome {
                var outcome = SyncOutcome.DRAINED
                for (listed in due) {
                    // The row as it is now: a write since the listing is what gets pushed.
                    val row =
                        userDataDao.getUserData(listed.itemId, listed.userId)?.takeIf { it.toBeSynced }
                            ?: continue
                    when (reconcile(identity, row)) {
                        SyncResolution.STOPPED -> return identityChanged()
                        SyncResolution.FAILED -> return SyncOutcome.RETRY
                        SyncResolution.ITEM_FAILED -> outcome = SyncOutcome.RETRY
                        SyncResolution.PUSHED, SyncResolution.ADOPTED -> noteSettled(row)
                        SyncResolution.ABANDONED -> Unit
                    }
                }
                return outcome
            }

            private fun noteSettled(read: UserDataEntity) {
                val owed = read.changedFields
                if (owed and UserDataEntity.PLAYED != 0) playedSettled += read.itemId.toString()
                if (owed and UserDataEntity.POSITION != 0) positionsSettled += read.itemId.toString()
            }

            fun announce() {
                if (playedSettled.isEmpty() && positionsSettled.isEmpty()) return
                eventBus.emitSynced(
                    UserDataEventBus.Synced(
                        serverId = identity.serverId,
                        userId = identity.userId,
                        playedItemIds = playedSettled.toSet(),
                        positionItemIds = positionsSettled.toSet(),
                    ),
                )
            }
        }

        /**
         * @return `null` when [identity] stopped being the client's before [request] was sent or before
         *   its answer could be acted on.
         */
        private suspend fun <T> requestAs(
            identity: SessionIdentity,
            request: suspend () -> AppResult<T>,
        ): AppResult<T>? {
            if (sessionGate.currentIdentity() != identity) return null
            val answer = request()
            return answer.takeIf { sessionGate.currentIdentity() == identity }
        }

        private suspend fun reconcile(
            identity: SessionIdentity,
            row: UserDataEntity,
        ): SyncResolution =
            if (row.dirtyFields != 0 && row.syncFailures == 0 && stretch.covers(row.owedStamps())) {
                reconcileFields(identity, row, Fetch.Skipped)
            } else {
                reconcileFetched(identity, row)
            }

        private suspend fun reconcileFetched(
            identity: SessionIdentity,
            row: UserDataEntity,
        ): SyncResolution {
            val fetched =
                requestAs(identity) {
                    runCatchingApi {
                        apiClient.userLibraryApi
                            .getItem(itemId = row.itemId, userId = row.userId)
                            .content.userData
                            ?.toServerUserData()
                    }
                } ?: return SyncResolution.STOPPED
            val server =
                when (fetched) {
                    is AppResult.Failure -> return failed(row, fetched.error)
                    is AppResult.Success -> fetched.value
                }
            return when (row.dirtyFields) {
                0 -> reconcileWhole(identity, row, server)
                else -> reconcileFields(identity, row, Fetch.Done(server))
            }
        }

        /** A row from before the mask: decided whole on its `updatedAt`, pushed whole or adopted whole. */
        private suspend fun reconcileWhole(
            identity: SessionIdentity,
            row: UserDataEntity,
            server: ServerUserData?,
        ): SyncResolution {
            if (server != null && server.isAtLeastAsNewAs(row.updatedAt)) {
                val adopted = server.toEntity(row, clock.instant())
                userDataDao.upsert(adopted)
                eventBus.emit(UserDataChange(itemId = row.itemId.toString(), userData = adopted.toDomain()))
                Timber.i("Adopted the server's user data for %s (it was newer)", row.itemId)
                return SyncResolution.ADOPTED
            }
            return send(identity, row, UserDataEntity.ALL_FIELDS, fullState = true) {
                // Guarded on `updatedAt`: a write that landed mid-flight keeps its flag.
                userDataDao.clearPendingSync(row.itemId, row.userId, row.updatedAt)
            }
        }

        private suspend fun reconcileFields(
            identity: SessionIdentity,
            row: UserDataEntity,
            fetch: Fetch,
        ): SyncResolution {
            val server = (fetch as? Fetch.Done)?.server
            val wins = server?.let { row.fieldsWinningOver(it) } ?: row.dirtyFields
            if (wins == 0) {
                settle(row, wins, server)
                Timber.i("Adopted the server's user data for %s (it was newer)", row.itemId)
                return SyncResolution.ADOPTED
            }
            // Unfetched, a full state would assert fields this row did not change from what it last knew of them.
            val fullState = fetch is Fetch.Done || row.positionNeedsFullState(wins)
            return send(identity, row.mergedOver(server, fields = wins), wins, fullState) { settle(row, wins, server) }
        }

        /**
         * The fields of a masked row pushed over [server]: a favourite it changed, always; the played state and the
         * position, each only when this device wrote it after the server's last play. A row from before a stamp
         * falls back to the next-best one, then to its `updatedAt`.
         */
        private fun UserDataEntity.fieldsWinningOver(server: ServerUserData): Int {
            val playStateAt = playStateChangedAt ?: updatedAt
            val played = if (server.isAtLeastAsNewAs(playedChangedAt ?: playStateAt)) 0 else UserDataEntity.PLAYED
            val position = if (server.isAtLeastAsNewAs(playStateAt)) 0 else UserDataEntity.POSITION
            return dirtyFields and (played or position or UserDataEntity.FAVORITE)
        }

        /** A tie counts as the server being newer: it already holds that state. */
        private fun ServerUserData.isAtLeastAsNewAs(local: Instant): Boolean {
            val serverInstant = lastPlayedDate ?: return false
            return !local.isAfter(serverInstant)
        }

        /** Request order is defined once, in [pushUserData]. */
        private suspend fun send(
            identity: SessionIdentity,
            merged: UserDataEntity,
            fields: Int,
            fullState: Boolean,
            settled: suspend () -> Unit,
        ): SyncResolution {
            val pushed =
                requestAs(identity) { runCatchingApi { apiClient.pushUserData(merged, fields, fullState) } }
                    ?: return SyncResolution.STOPPED
            return when (pushed) {
                is AppResult.Failure -> failed(merged, pushed.error)

                is AppResult.Success -> {
                    settled()
                    Timber.i("Pushed the local user data for %s", merged.itemId)
                    SyncResolution.PUSHED
                }
            }
        }

        /**
         * [UserDataDao.settleSent] for [read], the row as this run read it: the fields it lost to [server] are the
         * ones taken from it. The change is announced only when a server value actually landed over a local one.
         */
        private suspend fun settle(
            read: UserDataEntity,
            wins: Int,
            server: ServerUserData?,
        ) {
            val taken = if (server == null) 0 else UserDataEntity.ALL_FIELDS and wins.inv()
            userDataDao.settleSent(
                itemId = read.itemId,
                userId = read.userId,
                owed = read.dirtyFields,
                taken = taken,
                playedAt = read.playedChangedAt,
                playStateAt = read.playStateChangedAt,
                favoriteAt = read.favoriteChangedAt,
                played = server?.played ?: read.played,
                isFavorite = server?.isFavorite ?: read.isFavorite,
                positionTicks = server?.playbackPositionTicks ?: read.playbackPositionTicks,
                lastPlayedDate = server?.lastPlayedDate,
                takeLastPlayed = server != null && wins and PLAY_STATE == 0,
            )
            if (server == null || taken == 0) return
            val now = userDataDao.getUserData(read.itemId, read.userId) ?: return
            if (now.tookOver(read, server, taken)) {
                eventBus.emit(UserDataChange(itemId = read.itemId.toString(), userData = now.toDomain()))
            }
        }

        /**
         * A `404` drops the row. A transport failure stops the run and starts the online stretch again; an error
         * about the item counts against the row (`UserDataDao.recordSyncFailure`) and the run goes on.
         */
        private suspend fun failed(
            row: UserDataEntity,
            error: AppError,
        ): SyncResolution {
            if (error is AppError.NotFound) {
                // The change has nowhere to go; retrying forever would keep the worker permanently dirty.
                Timber.w("Item %s is gone from the server; dropping its pending user data", row.itemId)
                userDataDao.clearPendingSync(row.itemId, row.userId, row.updatedAt)
                return SyncResolution.ABANDONED
            }
            if (error.stopsTheRun()) {
                Timber.w("User data stays pending, the server could not be reached: %s", error)
                stretch.restart()
                return SyncResolution.FAILED
            }
            Timber.w("The server refused the user data for %s; it stays pending: %s", row.itemId, error)
            userDataDao.recordSyncFailure(
                itemId = row.itemId,
                userId = row.userId,
                readAt = row.updatedAt,
                limit = ITEM_FAILURE_LIMIT,
                retryAfter = clock.instant().plus(ITEM_RETRY_INTERVAL),
            )
            return SyncResolution.ITEM_FAILED
        }

        private companion object {
            const val PLAY_STATE = UserDataEntity.PLAYED or UserDataEntity.POSITION

            /** Runs in a row a row may fail on the server before it is left alone for [ITEM_RETRY_INTERVAL]. */
            const val ITEM_FAILURE_LIMIT = 3
            val ITEM_RETRY_INTERVAL: Duration = Duration.ofHours(6)
        }
    }

/** Whether the server's state was fetched for this row, and what it held. */
private sealed interface Fetch {
    data object Skipped : Fetch

    data class Done(
        val server: ServerUserData?,
    ) : Fetch
}

/** The write stamps of the fields this row owes. */
private fun UserDataEntity.owedStamps(): List<Instant?> =
    buildList {
        if (dirtyFields and UserDataEntity.PLAYED != 0) add(playedChangedAt)
        if (dirtyFields and UserDataEntity.POSITION != 0) add(playStateChangedAt)
        if (dirtyFields and UserDataEntity.FAVORITE != 0) add(favoriteChangedAt)
    }

/** Marking watched clears the server's resume position itself; any other position needs the full state. */
private fun UserDataEntity.positionNeedsFullState(fields: Int): Boolean =
    fields and UserDataEntity.POSITION != 0 && !(fields and UserDataEntity.PLAYED != 0 && played)

/**
 * Transport failures, and a `401` (the session itself refused), say nothing about one item: every row would fail
 * the same way. A status the server answers about the item — `5xx`, `400`, a `403` for an item the account may
 * not see — does.
 */
private fun AppError.stopsTheRun(): Boolean =
    when (this) {
        is AppError.Network, is AppError.ServerResolution, is AppError.Storage -> true
        is AppError.Unauthorized -> (cause as? InvalidStatusException)?.status != HttpURLConnection.HTTP_FORBIDDEN
        is AppError.NotFound, is AppError.Server, is AppError.Unknown -> false
    }

/** A server state adopted whole over a row from before the mask: synced, with [adoptedAt] as its local stamp. */
private fun ServerUserData.toEntity(
    row: UserDataEntity,
    adoptedAt: Instant,
): UserDataEntity =
    UserDataEntity(
        itemId = row.itemId,
        userId = row.userId,
        serverId = row.serverId,
        played = played,
        isFavorite = isFavorite,
        playbackPositionTicks = playbackPositionTicks,
        lastPlayedDate = lastPlayedDate,
        toBeSynced = false,
        updatedAt = adoptedAt,
    )

/** Whether the settle wrote [server]'s value over [read]'s: a field in [taken] that differed, unwritten since. */
private fun UserDataEntity.tookOver(
    read: UserDataEntity,
    server: ServerUserData,
    taken: Int,
): Boolean {
    fun takes(field: Int) = taken and field != 0

    val played = takes(UserDataEntity.PLAYED) && playedChangedAt == read.playedChangedAt && read.played != server.played
    val favorite =
        takes(UserDataEntity.FAVORITE) &&
            favoriteChangedAt == read.favoriteChangedAt &&
            read.isFavorite != server.isFavorite
    val position =
        takes(UserDataEntity.POSITION) &&
            playStateChangedAt == read.playStateChangedAt &&
            read.playbackPositionTicks != server.playbackPositionTicks
    return played || favorite || position
}
