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
 * count) the merge endpoint does not. Then, when [fetched], the whole state goes out, every field the row did
 * not win carrying the server's own value (`mergedOver`); unfetched, a position goes out alone with its play
 * date, and nothing the row does not owe is sent. A position-only row is one request either way.
 */
internal suspend fun ApiClient.pushUserData(
    row: UserDataEntity,
    fields: Int,
    fetched: Boolean,
) {
    if (fields and UserDataEntity.PLAYED != 0) pushPlayedState(row)
    if (fields and UserDataEntity.FAVORITE != 0) pushFavoriteState(row)
    // Last, per the rule at the top of this file.
    when {
        fetched -> pushFullState(row)
        row.positionStillOwed(fields) -> pushPosition(row)
    }
}

/** A watched mark pushed with it already cleared the position, which is what the row says too. */
private fun UserDataEntity.positionStillOwed(fields: Int): Boolean =
    fields and UserDataEntity.POSITION != 0 && !(fields and UserDataEntity.PLAYED != 0 && played)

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

/** Every field: only ever built from a state merged over the server's, fetched in the same run. */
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

/**
 * The position and its play date alone. The server applies only the fields a body carries and leaves the rest as
 * it holds them (`UserDataManager.SaveUserData(User, BaseItem, UpdateUserItemDataDto, …)`, every field behind
 * `HasValue`, stock since 10.9), and the SDK's serializer leaves null fields out of the body.
 */
private suspend fun ApiClient.pushPosition(row: UserDataEntity) {
    itemsApi.updateItemUserData(
        itemId = row.itemId,
        userId = row.userId,
        data =
            UpdateUserItemDataDto(
                playbackPositionTicks = row.playbackPositionTicks,
                lastPlayedDate = row.lastPlayedDate?.toSdkDateTime(),
            ),
    )
}
