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
        "UPDATE user_data SET toBeSynced = 0, dirtyFields = 0 " +
            "WHERE itemId = :itemId AND userId = :userId AND updatedAt <= :syncedAt"

    const val ADOPT_UNCHANGED_FIELDS =
        "UPDATE user_data SET played = :played, isFavorite = :isFavorite, " +
            "playbackPositionTicks = :positionTicks, lastPlayedDate = :lastPlayedDate " +
            "WHERE itemId = :itemId AND userId = :userId AND updatedAt <= :syncedAt"

    const val KEEP_PENDING_FIELDS =
        "UPDATE user_data SET dirtyFields = :fields " +
            "WHERE itemId = :itemId AND userId = :userId AND updatedAt <= :syncedAt AND toBeSynced = 1"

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
     * The fields a drain took from the server rather than pushed, written back so the row matches what the server
     * now holds. Guarded on `updatedAt` as [clearPendingSync] is: a newer local write keeps its own values.
     *
     * @return the number of rows written (0 when a newer local write superseded the pushed one).
     */
    @Query(UserDataSql.ADOPT_UNCHANGED_FIELDS)
    @Suppress("LongParameterList")
    suspend fun adoptUnchangedFields(
        itemId: UUID,
        userId: UUID,
        syncedAt: Instant,
        played: Boolean,
        isFavorite: Boolean,
        positionTicks: Long,
        lastPlayedDate: Instant?,
    ): Int

    /**
     * Narrows a pending row to the [fields] a single-field push left unsent, so the drain pushes those and only
     * those. Guarded on `updatedAt` as [clearPendingSync] is: a newer local write keeps its own mask.
     *
     * @return the number of rows narrowed (0 when a newer local write superseded the pushed one).
     */
    @Query(UserDataSql.KEEP_PENDING_FIELDS)
    suspend fun keepPendingFields(
        itemId: UUID,
        userId: UUID,
        syncedAt: Instant,
        fields: Int,
    ): Int

    /**
     * Keeps the rows still pending: a synced row is pure cache, while a pending one is the only copy of a
     * change the server has not seen and must survive to be pushed when the account signs back in. (The
     * per-item version of the rule is `DownloadDao.deleteSyncedUserData`.)
     */
    @Query(UserDataSql.DELETE_SYNCED)
    suspend fun deleteSynced(userId: UUID)
}
