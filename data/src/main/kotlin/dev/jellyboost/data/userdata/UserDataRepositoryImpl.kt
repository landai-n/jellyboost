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
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.identity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.Clock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local-first, and it never talks to a server. Every write follows the same steps, in this order:
 *
 * 1. in one transaction, read the row, apply the change, and upsert it with `toBeSynced = true`, the field it
 *    changed added to the mask ([UserDataEntity.dirtyFields]) and that field's write stamp set;
 * 2. publish the new value on [UserDataEventBus];
 * 3. signal [UserDataSyncer], the one sender, which pushes it at once when online.
 *
 * Steps 1 and 2 are the contract: a [AppResult.Success] means the change is durable and on screen. Whether and
 * when it reaches the server is the sender's business, never the write's.
 *
 * A row belongs to the identity signed in when it was written. [writeForDownloadOwner] takes steps 1 and 2 for
 * the identity a download row names, publishing on its own feed; that identity's drain pushes it.
 */
@Singleton
internal class UserDataRepositoryImpl
    @Suppress(
        "LongParameterList",
    )
    @Inject
    constructor(
        private val userDataDao: UserDataDao,
        private val sessionRepository: SessionRepository,
        private val eventBus: UserDataEventBus,
        private val transactionRunner: TransactionRunner,
        private val downloadOwners: DownloadOwners,
        private val clock: Clock,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        private val sender: UserDataSyncer,
    ) : UserDataRepository {
        override val changes: SharedFlow<UserDataChange> get() = eventBus.changes

        override fun downloadOwnerChanges(serverId: String): Flow<UserDataChange> {
            val server = serverId.toUuidOrNull() ?: return emptyFlow()
            return eventBus.downloadOwnerChanges(server).distinctUntilChanged().flowOn(ioDispatcher)
        }

        override suspend fun setPlayed(
            itemId: String,
            played: Boolean,
        ): AppResult<UserData> = write(itemId, UserDataRepository.Write.Played(played))

        override suspend fun setFavorite(
            itemId: String,
            favorite: Boolean,
        ): AppResult<UserData> = write(itemId, UserDataRepository.Write.Favorite(favorite))

        override suspend fun setPosition(
            itemId: String,
            positionTicks: Long,
        ): AppResult<UserData> = write(itemId, UserDataRepository.Write.Position(positionTicks))

        override suspend fun setReportedPosition(
            itemId: String,
            positionTicks: Long,
        ): AppResult<UserData> = write(itemId, UserDataRepository.Write.Position(positionTicks), reported = true)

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
            reported: Boolean = false,
        ): AppResult<UserData> {
            val owner = currentIdentity() ?: return AppResult.Failure(AppError.Unauthorized())
            val id = itemId.toUuidOrNull() ?: return AppResult.Failure(AppError.NotFound(itemId))

            val stored =
                when (val result = storeLocally(id, owner = { owner }, change = change, reported = reported)) {
                    is AppResult.Failure -> return result
                    is AppResult.Success -> result.value
                    null -> return AppResult.Failure(AppError.Unauthorized())
                }

            eventBus.emit(UserDataChange(itemId = itemId, userData = stored.toDomain()))
            if (!reported) sender.requestSync(writtenFor = owner)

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

        /**
         * A change the server already holds, from the report that carried it: [change]'s fields leave what the row
         * owes rather than join it. A row pending since before the mask owes an unknown set and stays pending whole.
         */
        private fun UserDataEntity.reportedOver(
            current: UserDataEntity,
            change: UserDataRepository.Write,
        ): UserDataEntity {
            if (current.toBeSynced && current.dirtyFields == 0) return this
            val owed = if (current.toBeSynced) current.dirtyFields and change.fields.inv() else 0
            return copy(dirtyFields = owed, toBeSynced = owed != 0)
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
            reported: Boolean = false,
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
                                    syncFailures = 0,
                                    syncRetryAfter = null,
                                    syncFailingSince = null,
                                ).let { next -> if (reported) next.reportedOver(current, change) else next }
                                .stampedFor(change.fields, clock.instant())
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

        private fun currentIdentity(): SessionIdentity? = sessionRepository.sessionState.value.identity
    }

private fun String.toUuidOrNull(): UUID? = runCatching { UUID.fromString(this) }.getOrNull()
