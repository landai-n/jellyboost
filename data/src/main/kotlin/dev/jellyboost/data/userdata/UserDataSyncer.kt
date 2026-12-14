package dev.jellyboost.data.userdata

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.runCatchingApi
import dev.jellyboost.core.network.session.SessionGate
import dev.jellyboost.core.network.toSdkInstant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.UserItemDataDto
import timber.log.Timber
import java.time.Clock
import java.time.Instant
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
 * Most-recent-wins reconciliation of the `user_data` rows the server has never seen. Separate from
 * [UserDataSyncWorker] so the rule is JVM-testable with a fixed clock.
 *
 * The two compared instants are deliberately **different fields**: the server's `lastPlayedDate`
 * (its only timestamp for this state) against the local `updatedAt`, because a favourite toggle
 * never touches `lastPlayedDate` and comparing those two would make every offline favourite lose to
 * a film watched last week. A server row with no `lastPlayedDate` is never newer; a tie goes to the
 * server, since adopting is idempotent and pushing is a wasted round trip. A newer server wins the
 * played state and the position only: a favourite the row changed is not covered by that timestamp
 * and is pushed over it. A row written before the mask existed is decided whole.
 *
 * A push asserts what the row **changed** ([UserDataEntity.dirtyFields]: an offline session may have
 * batched several operations into it) and takes the fields it did not change from the server state it has
 * just fetched, since the row may have been started from an older copy of it — a stale cache, or a
 * download's blob. A row written before the mask existed is pushed whole, as it always was.
 *
 * A drain belongs to one [SessionIdentity] and reads that identity's rows only. The client may be
 * re-pointed at another server mid-drain, and an answer from that server — a `404` above all — says
 * nothing about this identity's item; so [SessionGate.currentIdentity] is re-checked before every
 * request and again before acting on its answer, and a mismatch ends the drain with the row untouched.
 */
@Singleton
internal class UserDataSyncer
    @Inject
    constructor(
        private val userDataDao: UserDataDao,
        private val apiClient: ApiClient,
        private val sessionGate: SessionGate,
        private val eventBus: UserDataEventBus,
        private val clock: Clock,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) {
        /** One row failing must not abandon the rest — a 404 on a deleted item holds back nothing. */
        suspend fun sync(identity: SessionIdentity): SyncOutcome =
            withContext(ioDispatcher) {
                if (sessionGate.currentIdentity() != identity) return@withContext identityChanged()

                val pending = userDataDao.getPendingSync(identity.serverId, identity.userId)
                if (pending.isEmpty()) return@withContext SyncOutcome.NOTHING_PENDING

                Timber.i("Reconciling %d pending user-data row(s)", pending.size)
                var anyFailed = false
                for (row in pending) {
                    when (reconcile(identity, row)) {
                        SyncResolution.STOPPED -> return@withContext identityChanged()
                        SyncResolution.FAILED -> anyFailed = true
                        SyncResolution.PUSHED, SyncResolution.ADOPTED, SyncResolution.ABANDONED -> Unit
                    }
                }

                if (anyFailed) SyncOutcome.RETRY else SyncOutcome.DRAINED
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
            val fetched = requestAs(identity) { fetchServerUserData(row) } ?: return SyncResolution.STOPPED
            val server =
                when (fetched) {
                    is AppResult.Failure ->
                        return when (fetched.error) {
                            // The change has nowhere to go; retrying forever would keep the worker
                            // permanently dirty.
                            is AppError.NotFound -> abandon(row)
                            else -> fail(row, fetched.error)
                        }

                    is AppResult.Success -> fetched.value
                }

            val newer = server?.takeIf { it.isNewerThan(row) }
            // The server's `lastPlayedDate` outranks the played state and the position, which are what it
            // stamps; it says nothing about a favourite, so a favourite the row changed is pushed regardless.
            val favourite = row.dirtyFields and UserDataEntity.FAVORITE
            return when {
                newer == null -> push(identity, row, server)
                favourite == 0 -> adopt(row, newer)
                else -> push(identity, row.copy(dirtyFields = favourite), newer)
            }
        }

        private suspend fun fetchServerUserData(row: UserDataEntity): AppResult<UserItemDataDto?> =
            runCatchingApi {
                apiClient.userLibraryApi
                    .getItem(itemId = row.itemId, userId = row.userId)
                    .content.userData
            }

        /** "At least as fresh": a tie counts as the server being newer. */
        private fun UserItemDataDto.isNewerThan(row: UserDataEntity): Boolean {
            val serverInstant: Instant = lastPlayedDate?.toSdkInstant() ?: return false
            return !row.updatedAt.isAfter(serverInstant)
        }

        /**
         * The upsert replaces the row outright, flag included, rather than going through
         * [UserDataDao.clearPendingSync]'s timestamp guard: the local value is meant to lose. The
         * one-round-trip window for a local write is closed by the next drain.
         */
        private suspend fun adopt(
            row: UserDataEntity,
            server: UserItemDataDto,
        ): SyncResolution {
            val adopted = server.toEntity(row.itemId, row.serverId, row.userId, clock.instant())
            userDataDao.upsert(adopted)
            eventBus.emit(UserDataChange(itemId = row.itemId.toString(), userData = adopted.toDomain()))
            Timber.i("Adopted the server's user data for %s (it was newer)", row.itemId)
            return SyncResolution.ADOPTED
        }

        /** Request order matters and is defined once, in [pushUserData]. */
        private suspend fun push(
            identity: SessionIdentity,
            row: UserDataEntity,
            server: UserItemDataDto?,
        ): SyncResolution {
            val merged = row.mergedOver(server)
            val pushed =
                requestAs(identity) { runCatchingApi { apiClient.pushUserData(merged) } }
                    ?: return SyncResolution.STOPPED

            return when (pushed) {
                is AppResult.Failure ->
                    when (pushed.error) {
                        is AppError.NotFound -> abandon(row)
                        else -> fail(row, pushed.error)
                    }

                is AppResult.Success -> {
                    if (merged != row) adoptUnchangedFields(merged)
                    // Guarded on `updatedAt`: a local write that landed mid-flight keeps its flag.
                    userDataDao.clearPendingSync(row.itemId, row.userId, row.updatedAt)
                    Timber.i("Pushed the local user data for %s (it was newer)", row.itemId)
                    SyncResolution.PUSHED
                }
            }
        }

        private suspend fun adoptUnchangedFields(merged: UserDataEntity) {
            val written =
                userDataDao.adoptUnchangedFields(
                    itemId = merged.itemId,
                    userId = merged.userId,
                    syncedAt = merged.updatedAt,
                    played = merged.played,
                    isFavorite = merged.isFavorite,
                    positionTicks = merged.playbackPositionTicks,
                    lastPlayedDate = merged.lastPlayedDate,
                )
            if (written > 0) {
                eventBus.emit(UserDataChange(itemId = merged.itemId.toString(), userData = merged.toDomain()))
            }
        }

        private fun fail(
            row: UserDataEntity,
            error: AppError,
        ): SyncResolution {
            Timber.w("User data for %s stays pending: %s", row.itemId, error)
            return SyncResolution.FAILED
        }

        private suspend fun abandon(row: UserDataEntity): SyncResolution {
            Timber.w("Item %s is gone from the server; dropping its pending user data", row.itemId)
            userDataDao.clearPendingSync(row.itemId, row.userId, row.updatedAt)
            return SyncResolution.ABANDONED
        }
    }
