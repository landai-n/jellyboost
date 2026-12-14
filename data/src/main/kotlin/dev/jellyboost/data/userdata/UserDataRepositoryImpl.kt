package dev.jellyboost.data.userdata

import android.database.sqlite.SQLiteException
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.database.TransactionRunner
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.identity
import dev.jellyboost.core.network.runCatchingApi
import dev.jellyboost.core.network.session.SessionGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import timber.log.Timber
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local-first. Every write follows the same four steps, in this order:
 *
 * 1. upsert the Room row with `toBeSynced = true` and a fresh `updatedAt`;
 * 2. publish the new value on [UserDataEventBus];
 * 3. push to the server;
 * 4. on success settle the fields it sent (the flag clears once the row owes nothing else); on failure leave
 *    it set and enqueue [UserDataSyncWorker].
 *
 * Steps 1 and 2 are the contract; 3 and 4 are best effort — a failing push is a logged warning and
 * a scheduled retry, never a failed operation, because the change is already durable and on screen.
 *
 * A row belongs to the identity signed in when it was written, and is pushed and cleared only while
 * [SessionGate.currentIdentity] still names that identity; otherwise it stays pending and the drain is
 * scheduled, since a client that is merely not carrying the session yet is a transient state.
 * [writeForDownloadOwner] takes step 1 alone, for the identity a download row names.
 */
@Singleton
internal class UserDataRepositoryImpl
    @Suppress(
        "LongParameterList",
    )
    @Inject
    constructor(
        private val userDataDao: UserDataDao,
        private val apiClient: ApiClient,
        private val sessionRepository: SessionRepository,
        private val sessionGate: SessionGate,
        private val eventBus: UserDataEventBus,
        private val syncScheduler: UserDataSyncScheduler,
        private val connectionState: ConnectionStateProvider,
        private val transactionRunner: TransactionRunner,
        private val downloadOwners: DownloadOwners,
        private val clock: Clock,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        /** Defaulted so a repository built alone serialises only its own pushes; the graph shares one. */
        private val syncLock: UserDataSyncLock = UserDataSyncLock(),
    ) : UserDataRepository {
        override val changes: SharedFlow<UserDataChange> get() = eventBus.changes

        override fun downloadOwnerChanges(serverId: String): Flow<UserDataChange> {
            val server = serverId.toUuidOrNull() ?: return emptyFlow()
            return eventBus.downloadOwnerChanges(server).distinctUntilChanged().flowOn(ioDispatcher)
        }

        override suspend fun setPlayed(
            itemId: String,
            played: Boolean,
        ): AppResult<UserData> =
            // No position re-assertion: the edit already mirrors what `markPlayedItem` clears
            // server-side. See [pushUserData] for the rule.
            write(itemId, UserDataRepository.Write.Played(played)) { row -> apiClient.pushPlayedState(row) }

        override suspend fun setFavorite(
            itemId: String,
            favorite: Boolean,
        ): AppResult<UserData> =
            write(itemId, UserDataRepository.Write.Favorite(favorite)) { row -> apiClient.pushFavoriteState(row) }

        override suspend fun setPosition(
            itemId: String,
            positionTicks: Long,
        ): AppResult<UserData> =
            write(itemId, UserDataRepository.Write.Position(positionTicks)) { row -> apiClient.pushFullState(row) }

        override suspend fun writeForDownloadOwner(
            serverId: String,
            itemId: String,
            write: UserDataRepository.Write,
        ): AppResult<UserData> {
            val server = serverId.toUuidOrNull() ?: return AppResult.Failure(AppError.NotFound(serverId))
            val id = itemId.toUuidOrNull() ?: return AppResult.Failure(AppError.NotFound(itemId))
            val stored =
                storeLocally(
                    id = id,
                    owner = { downloadOwners.ownerOf(server, id) },
                    seed = { owner -> downloadOwners.cachedRow(owner, id, clock.instant()) },
                    change = write,
                )
            return when (stored) {
                is AppResult.Failure -> stored

                null -> {
                    Timber.w("Refusing a user-data write for %s: no download of it from %s names an owner", id, server)
                    AppResult.Failure(AppError.NotFound(itemId))
                }

                is AppResult.Success -> {
                    val userData = stored.value.toDomain()
                    eventBus.emitForDownloadOwner(server, UserDataChange(itemId = itemId, userData = userData))
                    AppResult.Success(userData)
                }
            }
        }

        @Suppress(
            "ReturnCount",
        )
        private suspend fun write(
            itemId: String,
            change: UserDataRepository.Write,
            push: suspend (UserDataEntity) -> Unit,
        ): AppResult<UserData> {
            val owner = currentIdentity() ?: return AppResult.Failure(AppError.Unauthorized())
            val id = itemId.toUuidOrNull() ?: return AppResult.Failure(AppError.NotFound(itemId))

            val stored =
                when (val result = storeLocally(id, owner = { owner }, change = change)) {
                    is AppResult.Failure -> return result
                    is AppResult.Success -> result.value
                    null -> return AppResult.Failure(AppError.Unauthorized())
                }

            // Publish before touching the network: the whole point of local-first.
            eventBus.emit(UserDataChange(itemId = itemId, userData = stored.toDomain()))

            pushToServer(stored, change.fields, push)

            return AppResult.Success(stored.toDomain())
        }

        /**
         * A legacy pending row (`dirtyFields = 0`, written before the mask existed) stays whole: what else it
         * changed is unknown.
         */
        private fun UserDataEntity.dirtyFieldsAfter(change: UserDataRepository.Write): Int =
            when {
                !toBeSynced -> change.fields
                dirtyFields == 0 -> 0
                else -> dirtyFields or change.fields
            }

        private fun UserDataRepository.Write.applyTo(current: UserDataEntity): UserDataEntity =
            when (this) {
                is UserDataRepository.Write.Played ->
                    current.copy(
                        played = played,
                        // The server clears the resume position when an item is marked watched;
                        // mirror it or a watched card keeps its progress bar until the next sync.
                        playbackPositionTicks = if (played) 0L else current.playbackPositionTicks,
                        lastPlayedDate = if (played) clock.instant() else current.lastPlayedDate,
                    )

                is UserDataRepository.Write.Favorite -> current.copy(isFavorite = favorite)

                is UserDataRepository.Write.Position ->
                    current.copy(
                        playbackPositionTicks = positionTicks.coerceAtLeast(0L),
                        lastPlayedDate = clock.instant(),
                    )
            }

        /**
         * Read-modify-write over a row two independent callers touch, so it must stay **one
         * transaction**: `PlaybackReporter` calls [setPosition] every five seconds and rewrites the
         * whole row, so a "mark watched" landing between a tick's read and its write would be
         * overwritten locally *and* pushed back as `played = false`. [owner] is read inside it too, so
         * a download row deleted mid-write cannot leave a row filed under an owner it no longer names.
         *
         * @return `null` when [owner] names nobody.
         */
        private suspend fun storeLocally(
            id: UUID,
            owner: suspend () -> SessionIdentity?,
            seed: suspend (SessionIdentity) -> UserDataEntity? = { null },
            change: UserDataRepository.Write,
        ): AppResult<UserDataEntity>? =
            withContext(ioDispatcher) {
                try {
                    val next =
                        transactionRunner.inTransaction {
                            val account = owner() ?: return@inTransaction null
                            val current =
                                userDataDao.getUserData(id, account.userId)
                                    ?: seed(account)
                                    ?: UserDataEntity(
                                        itemId = id,
                                        userId = account.userId,
                                        serverId = account.serverId,
                                        updatedAt = clock.instant(),
                                    )
                            change
                                .applyTo(current)
                                .copy(
                                    serverId = account.serverId,
                                    toBeSynced = true,
                                    updatedAt = clock.instant(),
                                    dirtyFields = current.dirtyFieldsAfter(change),
                                ).stampedFor(change.fields, clock.instant())
                                .also { userDataDao.upsert(it) }
                        }
                    next?.let { AppResult.Success(it) }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: SQLiteException) {
                    // Narrowed to Room's own failure: any other exception here is a bug, not a full
                    // disk, and must not be dressed up as one.
                    Timber.e(error, "Could not write user data for %s", id)
                    AppResult.Failure(AppError.Storage(error))
                }
            }

        /**
         * Offline the push is skipped entirely — it could only fail, and [setPosition] ticks every
         * five seconds during playback. Nothing is lost: the row is already `toBeSynced`, and
         * [UserDataSyncTrigger] drains on the next `OFFLINE → ONLINE` edge and at app start, which
         * is also why the offline path does not schedule the worker per write.
         */
        private suspend fun pushToServer(
            row: UserDataEntity,
            sent: Int,
            push: suspend (UserDataEntity) -> Unit,
        ) {
            if (!connectionState.state.value.isOnline) {
                Timber.d("User data for %s stays pending (offline, not pushing)", row.itemId)
                return
            }
            syncLock.withLock { pushAsOwner(row, sent, push) }
        }

        /** Under [syncLock], so the session it checks is the one the push goes out under. */
        private suspend fun pushAsOwner(
            row: UserDataEntity,
            sent: Int,
            push: suspend (UserDataEntity) -> Unit,
        ) {
            val owner = SessionIdentity(serverId = row.serverId, userId = row.userId)
            // The session the push goes out under, generation and all: the check after the push must
            // fail for an A → B → A switch, which a comparison with the row's account cannot see.
            val sentAs = sessionGate.currentIdentity()?.takeIf { it.isSameAccountAs(owner) }
            if (sentAs == null) {
                Timber.i("User data for %s stays pending (the client is not signed in as its owner)", row.itemId)
                syncScheduler.enqueue()
                return
            }

            val pushing = latest(row, sent)
            val pushed = withContext(ioDispatcher) { runCatchingApi { push(pushing) } }

            when (pushed) {
                // Which server answered is unknowable once the session moved, so the row stays
                // pending and its owner's drain settles it.
                is AppResult.Success ->
                    if (sessionGate.currentIdentity() == sentAs) {
                        settlePushed(pushing, sent)
                    } else {
                        Timber.i("User data for %s stays pending (the session changed during the push)", row.itemId)
                        syncScheduler.enqueue()
                    }

                is AppResult.Failure -> {
                    Timber.w("User data for %s stays pending: %s", row.itemId, pushed.error)
                    syncScheduler.enqueue()
                }
            }
        }

        /**
         * The row as it is now, when a write of a [sent] field landed after [row] while this push waited for the
         * lock: its value is the one to send — never the one it replaced — and its stamps the ones to settle
         * against. Otherwise [row] itself, which is also what a failed read falls back to.
         */
        private suspend fun latest(
            row: UserDataEntity,
            sent: Int,
        ): UserDataEntity =
            withContext(ioDispatcher) {
                try {
                    userDataDao.getPendingRow(row.itemId, row.userId)?.takeIf { it.wroteSince(row, sent) } ?: row
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: SQLiteException) {
                    Timber.w(error, "Could not read %s again before pushing it", row.itemId)
                    row
                }
            }

        /**
         * A push sends the field its write changed ([sent]) and settles exactly that one
         * ([UserDataDao.settlePushedFields]), unless it has been written again since. Whatever the row still owes
         * the server — an offline session's played state under an online heart, a field written again while this
         * push was out — keeps it pending, and the drain is scheduled. A row written before the mask existed owes
         * an unknown set and stays pending whole.
         */
        private suspend fun settlePushed(
            row: UserDataEntity,
            sent: Int,
        ) {
            val legacy = row.dirtyFields == 0
            val stillOwed =
                withContext(ioDispatcher) {
                    try {
                        if (!legacy) {
                            userDataDao.settlePushedFields(
                                itemId = row.itemId,
                                userId = row.userId,
                                sent = sent,
                                playedAt = row.playedChangedAt,
                                playStateAt = row.playStateChangedAt,
                                favoriteAt = row.favoriteChangedAt,
                            )
                        }
                        legacy || userDataDao.getPendingRow(row.itemId, row.userId) != null
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: SQLiteException) {
                        Timber.w(error, "Could not clear the pending flag for %s", row.itemId)
                        true
                    }
                }
            if (stillOwed) {
                Timber.i("User data for %s stays pending for what this push did not settle", row.itemId)
                syncScheduler.enqueue()
            }
        }

        private fun currentIdentity(): SessionIdentity? = sessionRepository.sessionState.value.identity
    }

private fun String.toUuidOrNull(): UUID? = runCatching { UUID.fromString(this) }.getOrNull()
