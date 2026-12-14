package dev.jellyboost.data.userdata

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.UserData
import kotlinx.coroutines.flow.SharedFlow

/**
 * **Local-first, always**: every operation writes Room with `toBeSynced = true` and publishes on
 * [changes] *before* the server is contacted, so the returned [AppResult] describes the **local**
 * write. A [AppResult.Success] means the change is durable and visible, not that the server has
 * heard about it.
 */
interface UserDataRepository {
    /**
     * The **only** observation surface offered. A per-item `observe(itemId)` Room `Flow` is
     * deliberately absent: a rendered screen wants the *delta*, not a subscription re-reading the
     * table on every write.
     */
    val changes: SharedFlow<UserDataChange>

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
     * [write] for the account that downloaded [itemId] from [serverId] — another server's download —
     * rather than the signed-in one. The account is read from that download row, never from the
     * session, and a missing row refuses the write with [dev.jellyboost.core.common.AppError.NotFound].
     *
     * Local only: the row is stored `toBeSynced = true` under that account, nothing is sent to any
     * server, and nothing is published on [changes], which carries the signed-in account's state (item
     * ids repeat across servers). The account's own drain pushes it the next time it is the active one.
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
