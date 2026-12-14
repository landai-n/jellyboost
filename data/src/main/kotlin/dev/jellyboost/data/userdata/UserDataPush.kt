package dev.jellyboost.data.userdata

import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.toSdkDateTime
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto

/**
 * > `markPlayedItem` **clears the server's resume position**. Anything asserting a position
 * > alongside a played state must send the position *after* it, never before.
 *
 * [pushUserData] is the only way user data reaches a server, and `UserDataSyncer` its only caller. Only the
 * [fields] being pushed go through their dedicated endpoints, which carry server-side side effects (the play
 * count) the merge endpoint does not; then, with [fullState], the whole state goes out, carrying the server's
 * own values for the rest when they were fetched (`mergedOver`). A position-only row is therefore one request:
 * a playback tick costs what it always did.
 */
internal suspend fun ApiClient.pushUserData(
    row: UserDataEntity,
    fields: Int,
    fullState: Boolean,
) {
    if (fields and UserDataEntity.PLAYED != 0) pushPlayedState(row)
    if (fields and UserDataEntity.FAVORITE != 0) pushFavoriteState(row)
    // Last, per the rule at the top of this file.
    if (fullState) pushFullState(row)
}

/** The dedicated endpoints — the ones that also move the play count. */
private suspend fun ApiClient.pushPlayedState(row: UserDataEntity) {
    if (row.played) {
        playStateApi.markPlayedItem(
            itemId = row.itemId,
            userId = row.userId,
            datePlayed = row.lastPlayedDate?.toSdkDateTime(),
        )
    } else {
        playStateApi.markUnplayedItem(itemId = row.itemId, userId = row.userId)
    }
}

private suspend fun ApiClient.pushFavoriteState(row: UserDataEntity) {
    if (row.isFavorite) {
        userLibraryApi.markFavoriteItem(itemId = row.itemId, userId = row.userId)
    } else {
        userLibraryApi.unmarkFavoriteItem(itemId = row.itemId, userId = row.userId)
    }
}

/** The **whole** state, not the changed field: the endpoint merges, so a partial DTO resets the rest. */
private suspend fun ApiClient.pushFullState(row: UserDataEntity) {
    itemsApi.updateItemUserData(
        itemId = row.itemId,
        userId = row.userId,
        data =
            UpdateUserItemDataDto(
                playbackPositionTicks = row.playbackPositionTicks,
                played = row.played,
                isFavorite = row.isFavorite,
                lastPlayedDate = row.lastPlayedDate?.toSdkDateTime(),
            ),
    )
}
