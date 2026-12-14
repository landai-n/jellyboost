package dev.jellyboost.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import dev.jellyboost.core.database.entities.UserDataEntity
import java.time.Instant
import java.util.UUID

/** Statements shared with the real-SQLite tests, which run them against the exported schema. */
internal object UserDataSql {
    const val DOWNLOAD_OWNERS_ROWS =
        "SELECT user_data.* FROM user_data INNER JOIN downloads " +
            "ON downloads.itemId = user_data.itemId AND downloads.userId = user_data.userId " +
            "AND downloads.serverId = user_data.serverId " +
            "WHERE downloads.serverId = :serverId AND user_data.itemId IN (:itemIds)"

    const val DELETE_SYNCED = "DELETE FROM user_data WHERE userId = :userId AND toBeSynced = 0"

    const val DELETE_SYNCED_OF_ITEMS =
        "DELETE FROM user_data WHERE serverId = :serverId AND itemId IN (:itemIds) AND toBeSynced = 0"

    const val CLEAR_PENDING =
        "UPDATE user_data SET toBeSynced = 0, dirtyFields = 0, syncFailures = 0, syncRetryAfter = NULL, " +
            "syncFailingSince = NULL " +
            "WHERE itemId = :itemId AND userId = :userId AND updatedAt <= :syncedAt"

    /** The fields this device has not written since the sender read the row: their stamps are still the ones read. */
    private const val UNWRITTEN =
        "((CASE WHEN playedChangedAt IS :playedAt THEN ${UserDataEntity.PLAYED} ELSE 0 END) | " +
            "(CASE WHEN playStateChangedAt IS :playStateAt THEN ${UserDataEntity.POSITION} ELSE 0 END) | " +
            "(CASE WHEN favoriteChangedAt IS :favoriteAt THEN ${UserDataEntity.FAVORITE} ELSE 0 END))"

    private const val SETTLED = "(:owed & $UNWRITTEN)"

    const val SETTLE_SENT =
        "UPDATE user_data SET " +
            "played = CASE WHEN (:taken & ${UserDataEntity.PLAYED}) != 0 " +
            "AND playedChangedAt IS :playedAt THEN :played ELSE played END, " +
            "isFavorite = CASE WHEN (:taken & ${UserDataEntity.FAVORITE}) != 0 " +
            "AND favoriteChangedAt IS :favoriteAt THEN :isFavorite ELSE isFavorite END, " +
            "playbackPositionTicks = CASE WHEN (:taken & ${UserDataEntity.POSITION}) != 0 " +
            "AND playStateChangedAt IS :playStateAt THEN :positionTicks ELSE playbackPositionTicks END, " +
            "lastPlayedDate = CASE WHEN :takeLastPlayed " +
            "AND playStateChangedAt IS :playStateAt THEN :lastPlayedDate ELSE lastPlayedDate END, " +
            "toBeSynced = CASE WHEN (dirtyFields & ~$SETTLED) = 0 THEN 0 ELSE 1 END, " +
            "dirtyFields = (dirtyFields & ~$SETTLED), " +
            "syncFailures = 0, syncRetryAfter = NULL, syncFailingSince = NULL " +
            // A row from before the mask is settled whole, by CLEAR_PENDING, never field by field.
            "WHERE itemId = :itemId AND userId = :userId AND dirtyFields != 0"

    /** Guarded on the `updatedAt` the sender read: a row written since starts its count afresh. */
    const val RECORD_SYNC_FAILURE =
        "UPDATE user_data SET syncFailures = syncFailures + 1, " +
            "syncFailingSince = COALESCE(syncFailingSince, :now), " +
            "syncRetryAfter = CASE WHEN syncFailures + 1 >= :limit " +
            "AND COALESCE(syncFailingSince, :now) <= :spanStartedBy THEN :retryAfter ELSE syncRetryAfter END " +
            "WHERE itemId = :itemId AND userId = :userId AND updatedAt = :readAt AND toBeSynced = 1"

    const val PENDING_SYNC =
        "SELECT * FROM user_data WHERE serverId = :serverId AND userId = :userId AND toBeSynced = 1 " +
            "ORDER BY updatedAt ASC"
}

@Dao
interface UserDataDao {
    @Upsert
    suspend fun upsert(userData: UserDataEntity)

    /**
     * Callers refreshing rows from a server read **must** filter the list against [getPendingSyncIds] first:
     * this replaces rows unconditionally, and overwriting a `toBeSynced = true` row drops a local change the
     * server has never seen.
     */
    @Upsert
    suspend fun upsertAll(userData: List<UserDataEntity>)

    /**
     * The guard the browse-cache refresh reads before adopting server user data: a pending row is the only
     * copy of that change, so the server's older value must not land on top of it.
     */
    @Query(
        "SELECT itemId FROM user_data " +
            "WHERE userId = :userId AND itemId IN (:itemIds) AND toBeSynced = 1",
    )
    suspend fun getPendingSyncIds(
        itemIds: List<UUID>,
        userId: UUID,
    ): List<UUID>

    @Query("SELECT * FROM user_data WHERE itemId = :itemId AND userId = :userId")
    suspend fun getUserData(
        itemId: UUID,
        userId: UUID,
    ): UserDataEntity?

    /**
     * **One-shot on purpose, and this DAO deliberately exposes no `Flow` at all.** Screens are patched by
     * `UserDataEventBus`, which broadcasts the optimistic write that has *already* landed; a Room
     * subscription per open page would re-read this table on every progress tick to re-deliver the same thing.
     */
    @Query("SELECT * FROM user_data WHERE userId = :userId AND itemId IN (:itemIds)")
    suspend fun getUserDataFor(
        itemIds: List<UUID>,
        userId: UUID,
    ): List<UserDataEntity>

    /**
     * Another server's items as the account that downloaded each one left them: per item, the row of the
     * user its `downloads` row names. An item with no download row of [serverId] (a series, a season)
     * has no owner and answers nothing.
     */
    @Query(UserDataSql.DOWNLOAD_OWNERS_ROWS)
    suspend fun getDownloadOwnersUserData(
        serverId: UUID,
        itemIds: List<UUID>,
    ): List<UserDataEntity>

    /**
     * One identity's rows only. Unfiltered, a drain pushed every account's pending rows at whichever server
     * the client happened to be pointed at, and that server's `404` then read as "the item is gone".
     */
    @Query(UserDataSql.PENDING_SYNC)
    suspend fun getPendingSync(
        serverId: UUID,
        userId: UUID,
    ): List<UserDataEntity>

    @Query("SELECT COUNT(*) FROM user_data WHERE serverId = :serverId AND userId = :userId AND toBeSynced = 1")
    suspend fun countPendingSync(
        serverId: UUID,
        userId: UUID,
    ): Int

    /**
     * The `updatedAt <= :syncedAt` guard makes this safe after a slow push: if the user toggled the same item
     * again while the request was in flight, the row is newer than what the server accepted and keeps its flag.
     *
     * @return the number of rows cleared (0 when a newer local write superseded this one).
     */
    @Query(UserDataSql.CLEAR_PENDING)
    suspend fun clearPendingSync(
        itemId: UUID,
        userId: UUID,
        syncedAt: Instant,
    ): Int

    /**
     * One more run, at [now], in which the server answered this row's request with an error about the item. Once
     * that makes [limit] in a row and the first of them was at or before [spanStartedBy], the sender leaves the
     * row until [retryAfter]: failures crowded into a short outage never park it. Nothing is recorded against a
     * row written since [readAt], the `updatedAt` the sender read.
     *
     * @return the number of rows matched.
     */
    @Query(UserDataSql.RECORD_SYNC_FAILURE)
    @Suppress("LongParameterList")
    suspend fun recordSyncFailure(
        itemId: UUID,
        userId: UUID,
        readAt: Instant,
        now: Instant,
        limit: Int,
        spanStartedBy: Instant,
        retryAfter: Instant,
    ): Int

    /**
     * The sender's settle of a row it has just reconciled, in one statement. [owed] is the row's mask as read and
     * [playedAt], [playStateAt] (the position's stamp) and [favoriteAt] its stamps as read. Every owed field this
     * device has not written since — its stamp unchanged — leaves the mask, whether it was pushed or lost to the
     * server; the flag clears once nothing is left owed. Every field in [taken] (the ones the server's state was
     * kept for) that has not been written since gets the server's value written back, and so does
     * `lastPlayedDate` when [takeLastPlayed]. A field written since keeps its newer local value and stays owed.
     * A row written before the mask existed is not touched. A settled row's failure count starts again.
     *
     * @return the number of rows matched.
     */
    @Query(UserDataSql.SETTLE_SENT)
    @Suppress("LongParameterList")
    suspend fun settleSent(
        itemId: UUID,
        userId: UUID,
        owed: Int,
        taken: Int,
        playedAt: Instant?,
        playStateAt: Instant?,
        favoriteAt: Instant?,
        played: Boolean,
        isFavorite: Boolean,
        positionTicks: Long,
        lastPlayedDate: Instant?,
        takeLastPlayed: Boolean,
    ): Int

    /**
     * Keeps the rows still pending: a synced row is pure cache, while a pending one is the only copy of a
     * change the server has not seen and must survive to be pushed when the account signs back in. (The
     * per-item version of the rule is `DownloadDao.deleteSyncedUserData`.)
     */
    @Query(UserDataSql.DELETE_SYNCED)
    suspend fun deleteSynced(userId: UUID)
}
