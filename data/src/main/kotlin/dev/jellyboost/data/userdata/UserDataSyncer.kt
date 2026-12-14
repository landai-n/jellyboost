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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import timber.log.Timber
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/** What [UserDataSyncWorker] turns into a WorkManager result. */
internal enum class SyncOutcome {
    NOTHING_PENDING,

    DRAINED,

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

    FAILED,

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
 *   its newer value and stays owed for the next pass, so nothing the server never received is ever marked sent.
 *
 * **Request volume.** The server's state is fetched per row, except for a row that owes its position alone and
 * whose position was written after the last play this sender saw on, or left on, the server for that item in
 * this process ([lastPlayKnown]). Such a row cannot lose most-recent-wins to anything this sender has seen, so it
 * is pushed as it stands, its other fields being the ones the previous pass settled: a playback tick costs the
 * one request it always did, with the same blind spot as before (a change made elsewhere since that pass).
 *
 * **Failures.** A transport failure, a 5xx or any other error stops the pass with the rows untouched and asks for
 * the worker's backoff; a `404` drops the row (the item is gone) — only for the identity the client is signed in
 * as, since [SessionGate.currentIdentity] is re-checked before every request and before acting on its answer.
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

        /** The server's `lastPlayedDate` per identity and item, as last seen or left; touched under [mutex] only. */
        private val lastPlayKnown =
            object : LinkedHashMap<Pair<SessionIdentity, UUID>, Instant>(KNOWN_LIMIT, LOAD_FACTOR, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<SessionIdentity, UUID>, Instant>) =
                    size > KNOWN_LIMIT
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
            val pending = userDataDao.getPendingSync(identity.serverId, identity.userId)
            if (pending.isEmpty()) return SyncOutcome.NOTHING_PENDING

            Timber.i("Reconciling %d pending user-data row(s)", pending.size)
            return pending.firstNotNullOfOrNull { listed -> stopAfter(identity, listed) } ?: SyncOutcome.DRAINED
        }

        /** @return what ends the run at [listed], or `null` to go on to the next row. */
        private suspend fun stopAfter(
            identity: SessionIdentity,
            listed: UserDataEntity,
        ): SyncOutcome? {
            // The row as it is now: a write since the listing is what gets pushed.
            val row = userDataDao.getUserData(listed.itemId, listed.userId)?.takeIf { it.toBeSynced } ?: return null
            return when (reconcile(identity, row)) {
                SyncResolution.STOPPED -> identityChanged()
                SyncResolution.FAILED -> SyncOutcome.RETRY
                SyncResolution.PUSHED, SyncResolution.ADOPTED, SyncResolution.ABANDONED -> null
            }
        }

        private fun identityChanged(): SyncOutcome {
            Timber.i("The session changed; the remaining user data waits for its own account")
            return SyncOutcome.IDENTITY_CHANGED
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
        ): SyncResolution {
            val fetched = serverStateFor(identity, row) ?: return SyncResolution.STOPPED
            val server =
                when (fetched) {
                    is AppResult.Failure -> return failed(row, fetched.error)
                    is AppResult.Success -> fetched.value
                }
            return when (row.dirtyFields) {
                0 -> reconcileWhole(identity, row, server)
                else -> reconcileFields(identity, row, server)
            }
        }

        /**
         * The one place the request-volume rule lives (see the class KDoc): `Success(null)`, no state to merge,
         * for a row it lets through unfetched.
         */
        private suspend fun serverStateFor(
            identity: SessionIdentity,
            row: UserDataEntity,
        ): AppResult<ServerUserData?>? {
            val lastPlay = lastPlayKnown[identity to row.itemId]
            val written = row.playStateChangedAt
            if (row.dirtyFields == UserDataEntity.POSITION && lastPlay != null && written?.isAfter(lastPlay) == true) {
                return AppResult.Success(null)
            }
            return requestAs(identity) {
                runCatchingApi {
                    apiClient.userLibraryApi
                        .getItem(itemId = row.itemId, userId = row.userId)
                        .content.userData
                        ?.toServerUserData()
                }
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
                remember(identity, row.itemId, server.lastPlayedDate)
                Timber.i("Adopted the server's user data for %s (it was newer)", row.itemId)
                return SyncResolution.ADOPTED
            }
            return send(identity, row, UserDataEntity.ALL_FIELDS) {
                // Guarded on `updatedAt`: a write that landed mid-flight keeps its flag.
                userDataDao.clearPendingSync(row.itemId, row.userId, row.updatedAt)
                remember(identity, row.itemId, row.lastPlayedDate)
            }
        }

        private suspend fun reconcileFields(
            identity: SessionIdentity,
            row: UserDataEntity,
            server: ServerUserData?,
        ): SyncResolution {
            val wins = server?.let { row.fieldsWinningOver(it) } ?: row.dirtyFields
            val merged = row.mergedOver(server, fields = wins)
            if (wins == 0) {
                settle(row, wins, server)
                remember(identity, row.itemId, merged.lastPlayedDate)
                Timber.i("Adopted the server's user data for %s (it was newer)", row.itemId)
                return SyncResolution.ADOPTED
            }
            return send(identity, merged, wins) {
                settle(row, wins, server)
                remember(identity, row.itemId, merged.lastPlayedDate)
            }
        }

        private fun remember(
            identity: SessionIdentity,
            itemId: UUID,
            lastPlay: Instant?,
        ) {
            if (lastPlay == null) {
                lastPlayKnown.remove(identity to itemId)
            } else {
                lastPlayKnown[identity to itemId] = lastPlay
            }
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
            settled: suspend () -> Unit,
        ): SyncResolution {
            val pushed =
                requestAs(identity) { runCatchingApi { apiClient.pushUserData(merged, fields) } }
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
         * [UserDataDao.settleSent] for [read], the row as this pass read it: the fields it lost to [server] are the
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

        /** A `404` drops the row; anything else stops the pass with the row untouched. */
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
            Timber.w("User data for %s stays pending: %s", row.itemId, error)
            return SyncResolution.FAILED
        }

        private companion object {
            const val PLAY_STATE = UserDataEntity.PLAYED or UserDataEntity.POSITION
            const val KNOWN_LIMIT = 32
            const val LOAD_FACTOR = 0.75f
        }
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
