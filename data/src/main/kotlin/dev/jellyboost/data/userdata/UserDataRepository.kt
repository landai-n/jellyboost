package dev.jellyboost.data.userdata

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.UserData
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow

/**
 * **Local-first, always**: every operation writes Room with `toBeSynced = true` and never contacts a server
 * itself, so the returned [AppResult] describes the **local** write. A [AppResult.Success] means the
 * change is durable and visible, not that a server has heard about it. The signed-in account's writes
 * are published on [changes]; [writeForDownloadOwner]'s on [downloadOwnerChanges] instead.
 */
interface UserDataRepository {
    /**
     * The signed-in account's writes. With [downloadOwnerChanges], the only observation surface offered:
     * a per-item `observe(itemId)` Room `Flow` is deliberately absent, since a rendered screen wants the
     * *delta*, not a subscription re-reading the table on every write.
     */
    val changes: SharedFlow<UserDataChange>

    /**
     * What [writeForDownloadOwner] stored for downloads of [serverId], as stored, in write order. Kept
     * apart from [changes] because item ids repeat across servers.
     */
    fun downloadOwnerChanges(serverId: String): Flow<UserDataChange>

    /**
     * Marking watched also clears the resume position and stamps `lastPlayedDate`, matching the
     * server — otherwise the item returns with a stale progress bar after the next sync.
     */
    suspend fun setPlayed(
        itemId: String,
        played: Boolean,
    ): AppResult<UserData>

    suspend fun setFavorite(
        itemId: String,
        favorite: Boolean,
    ): AppResult<UserData>

    /** In Jellyfin ticks. Called by the player on every progress tick. */
    suspend fun setPosition(
        itemId: String,
        positionTicks: Long,
    ): AppResult<UserData>

    /**
     * [setPosition] for a position the signed-in server already holds, because the stop report that carried it
     * was accepted: stored and published, but not owed. Pushing it as well would undo what the server decided on
     * that report — past its resume threshold, the item is marked played and its resume position cleared.
     */
    suspend fun setReportedPosition(
        itemId: String,
        positionTicks: Long,
    ): AppResult<UserData>

    /**
     * [write] for the account that downloaded [itemId] from [serverId] — another server's download —
     * rather than the signed-in one. The account is read from that download row, never from the
     * session, and a missing row refuses the write with [dev.jellyboost.core.common.AppError.NotFound].
     *
     * Local only: the row is stored `toBeSynced = true` under that account, nothing is sent to any
     * server, and it is published on [downloadOwnerChanges], never on [changes]. The account's own drain
     * pushes it the next time it is the active one.
     * A first write starts from the download's cached item, so a field it does not touch keeps the
     * value that server last gave.
     */
    suspend fun writeForDownloadOwner(
        serverId: String,
        itemId: String,
        write: Write,
    ): AppResult<UserData>

    /** One of the three changes this repository makes, as a value. */
    sealed interface Write {
        /** [setPlayed]'s change, resume position cleared alike. */
        data class Played(
            val played: Boolean,
        ) : Write

        data class Favorite(
            val favorite: Boolean,
        ) : Write

        /** In Jellyfin ticks. */
        data class Position(
            val positionTicks: Long,
        ) : Write
    }
}
