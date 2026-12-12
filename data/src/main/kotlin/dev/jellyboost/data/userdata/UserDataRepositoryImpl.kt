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
import kotlinx.coroutines.flow.SharedFlow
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
 * 4. on success clear `toBeSynced`; on failure leave it set and enqueue [UserDataSyncWorker].
 *
 * Steps 1 and 2 are the contract; 3 and 4 are best effort — a failing push is a logged warning and
 * a scheduled retry, never a failed operation, because the change is already durable and on screen.
 *
 * A row belongs to the identity signed in when it was written, and is pushed and cleared only while
 * [SessionGate.currentIdentity] still names that identity; otherwise it stays pending and the drain is
 * scheduled, since a client that is merely not carrying the session yet is a transient state.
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
        private val clock: Clock,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : UserDataRepository {
        override val changes: SharedFlow<UserDataChange> get() = eventBus.changes

        override suspend fun setPlayed(
            itemId: String,
            played: Boolean,
        ): AppResult<UserData> =
            write(
                itemId = itemId,
                edit = { current ->
                    current.copy(
                        played = played,
                        // The server clears the resume position when an item is marked watched;
                        // mirror it or a watched card keeps its progress bar until the next sync.
                        playbackPositionTicks = if (played) 0L else current.playbackPositionTicks,
                        lastPlayedDate = if (played) clock.instant() else current.lastPlayedDate,
                    )
                },
                // No position re-assertion: the edit above already mirrors what `markPlayedItem`
                // clears server-side. See [pushUserData] for the rule.
                push = { row -> apiClient.pushPlayedState(row) },
            )

        override suspend fun setFavorite(
            itemId: String,
            favorite: Boolean,
        ): AppResult<UserData> =
            write(
                itemId = itemId,
                edit = { current -> current.copy(isFavorite = favorite) },
                push = { row -> apiClient.pushFavoriteState(row) },
            )

        override suspend fun setPosition(
            itemId: String,
            positionTicks: Long,
        ): AppResult<UserData> =
            write(
                itemId = itemId,
                edit = { current ->
                    current.copy(
                        playbackPositionTicks = positionTicks.coerceAtLeast(0L),
                        lastPlayedDate = clock.instant(),
                    )
                },
                push = { row -> apiClient.pushFullState(row) },
            )

        @Suppress(
            "ReturnCount",
        )
        private suspend fun write(
            itemId: String,
            edit: (UserDataEntity) -> UserDataEntity,
            push: suspend (UserDataEntity) -> Unit,
        ): AppResult<UserData> {
            val owner = currentIdentity() ?: return AppResult.Failure(AppError.Unauthorized())
            val id = itemId.toUuidOrNull() ?: return AppResult.Failure(AppError.NotFound(itemId))

            val stored =
                when (val result = storeLocally(id, owner, edit)) {
                    is AppResult.Failure -> return result
                    is AppResult.Success -> result.value
                }

            // Publish before touching the network: the whole point of local-first.
            eventBus.emit(UserDataChange(itemId = itemId, userData = stored.toDomain()))

            pushToServer(stored, push)

            return AppResult.Success(stored.toDomain())
        }

        /**
         * Read-modify-write over a row two independent callers touch, so it must stay **one
         * transaction**: `PlaybackReporter` calls [setPosition] every five seconds and rewrites the
         * whole row, so a "mark watched" landing between a tick's read and its write would be
         * overwritten locally *and* pushed back as `played = false`.
         */
        private suspend fun storeLocally(
            id: UUID,
            owner: SessionIdentity,
            edit: (UserDataEntity) -> UserDataEntity,
        ): AppResult<UserDataEntity> =
            withContext(ioDispatcher) {
                try {
                    val next =
                        transactionRunner.inTransaction {
                            val current =
                                userDataDao.getUserData(id, owner.userId)
                                    ?: UserDataEntity(
                                        itemId = id,
                                        userId = owner.userId,
                                        serverId = owner.serverId,
                                        updatedAt = clock.instant(),
                                    )
                            edit(current)
                                .copy(serverId = owner.serverId, toBeSynced = true, updatedAt = clock.instant())
                                .also { userDataDao.upsert(it) }
                        }
                    AppResult.Success(next)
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
            push: suspend (UserDataEntity) -> Unit,
        ) {
            if (!connectionState.state.value.isOnline) {
                Timber.d("User data for %s stays pending (offline, not pushing)", row.itemId)
                return
            }
            val owner = SessionIdentity(serverId = row.serverId, userId = row.userId)
            // The session the push goes out under, generation and all: the check after the push must
            // fail for an A → B → A switch, which a comparison with the row's account cannot see.
            val sentAs = sessionGate.currentIdentity()?.takeIf { it.isSameAccountAs(owner) }
            if (sentAs == null) {
                Timber.i("User data for %s stays pending (the client is not signed in as its owner)", row.itemId)
                syncScheduler.enqueue()
                return
            }

            val pushed = withContext(ioDispatcher) { runCatchingApi { push(row) } }

            when (pushed) {
                // Which server answered is unknowable once the session moved, so the row stays
                // pending and its owner's drain settles it.
                is AppResult.Success ->
                    if (sessionGate.currentIdentity() == sentAs) {
                        clearPendingFlag(row)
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

        private suspend fun clearPendingFlag(row: UserDataEntity) {
            withContext(ioDispatcher) {
                try {
                    // Guarded on `updatedAt`: a row the user toggled again mid-push keeps its flag
                    // instead of being declared synced.
                    userDataDao.clearPendingSync(row.itemId, row.userId, row.updatedAt)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: SQLiteException) {
                    Timber.w(error, "Could not clear the pending flag for %s", row.itemId)
                }
            }
        }

        private fun currentIdentity(): SessionIdentity? = sessionRepository.sessionState.value.identity
    }

private fun String.toUuidOrNull(): UUID? = runCatching { UUID.fromString(this) }.getOrNull()
