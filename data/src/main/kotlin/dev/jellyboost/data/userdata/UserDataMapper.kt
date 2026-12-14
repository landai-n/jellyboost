package dev.jellyboost.data.userdata

import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.toSdkInstant
import org.jellyfin.sdk.model.api.UserItemDataDto
import java.time.Instant
import java.util.UUID

/**
 * `playedPercentage` and `playCount` are deliberately not persisted and come back at their defaults;
 * progress then falls back to `playbackPositionTicks / runTimeTicks`, the same number.
 */
internal fun UserDataEntity.toDomain(): UserData =
    UserData(
        played = played,
        isFavorite = isFavorite,
        playbackPositionTicks = playbackPositionTicks,
        lastPlayedDate = lastPlayedDate,
    )

/**
 * Only for a row that is **not** pending sync, hence `toBeSynced = false`: a copy of server state,
 * not a change the server owes us.
 *
 * The two timestamps are sourced differently on purpose. [UserDataEntity.lastPlayedDate] is the
 * server's value copied verbatim, `null` included — it is the *server* half of most-recent-wins, and
 * inventing one here would make an unplayed item look freshly watched.
 * [UserDataEntity.updatedAt] is [adoptedAt], the *local* half, which only decides anything for a
 * `toBeSynced = true` row this function never produces.
 */
internal fun UserItemDataDto.toEntity(
    itemId: UUID,
    serverId: UUID,
    userId: UUID,
    adoptedAt: Instant,
): UserDataEntity =
    UserDataEntity(
        itemId = itemId,
        userId = userId,
        serverId = serverId,
        played = played,
        isFavorite = isFavorite,
        playbackPositionTicks = playbackPositionTicks,
        lastPlayedDate = lastPlayedDate?.toSdkInstant(),
        toBeSynced = false,
        updatedAt = adoptedAt,
    )

/** The fields a write changes; marking watched also clears the resume position, so it changes that too. */
internal val UserDataRepository.Write.fields: Int
    get() =
        when (this) {
            is UserDataRepository.Write.Played ->
                if (played) UserDataEntity.PLAYED or UserDataEntity.POSITION else UserDataEntity.PLAYED

            is UserDataRepository.Write.Favorite -> UserDataEntity.FAVORITE

            is UserDataRepository.Write.Position -> UserDataEntity.POSITION
        }

/** This row with the stamp of every field in [fields] — what a write changed — set to [at]. */
internal fun UserDataEntity.stampedFor(
    fields: Int,
    at: Instant,
): UserDataEntity {
    fun wrote(field: Int) = fields and field != 0

    return copy(
        playedChangedAt = if (wrote(UserDataEntity.PLAYED)) at else playedChangedAt,
        playStateChangedAt =
            if (wrote(UserDataEntity.PLAYED or UserDataEntity.POSITION)) at else playStateChangedAt,
        favoriteChangedAt = if (wrote(UserDataEntity.FAVORITE)) at else favoriteChangedAt,
    )
}

/** Whether this device wrote any of [fields] of this row after [snapshot] of it was read. */
internal fun UserDataEntity.wroteSince(
    snapshot: UserDataEntity,
    fields: Int,
): Boolean {
    fun has(field: Int) = fields and field != 0

    fun after(
        now: Instant?,
        then: Instant?,
    ) = now != null && (then == null || now.isAfter(then))

    return (has(UserDataEntity.PLAYED) && after(playedChangedAt, snapshot.playedChangedAt)) ||
        (has(UserDataEntity.POSITION) && after(playStateChangedAt, snapshot.playStateChangedAt)) ||
        (has(UserDataEntity.FAVORITE) && after(favoriteChangedAt, snapshot.favoriteChangedAt))
}

/** [UserDataEntity.dirtyFields] as the drain reads it: a legacy pending row's `0` is every field. */
internal val UserDataEntity.changedFields: Int
    get() = if (dirtyFields == 0) UserDataEntity.ALL_FIELDS else dirtyFields

/**
 * This row's [fields] over [server]'s values for the rest. `lastPlayedDate` travels with the played state and the
 * position, which are the writes that stamp it. With no server state there is nothing to merge.
 */
internal fun UserDataEntity.mergedOver(
    server: UserItemDataDto?,
    fields: Int = changedFields,
): UserDataEntity {
    if (server == null) return this
    val changed = fields

    fun has(field: Int) = changed and field != 0

    return copy(
        played = if (has(UserDataEntity.PLAYED)) played else server.played,
        isFavorite = if (has(UserDataEntity.FAVORITE)) isFavorite else server.isFavorite,
        playbackPositionTicks =
            if (has(UserDataEntity.POSITION)) playbackPositionTicks else server.playbackPositionTicks,
        lastPlayedDate =
            if (has(UserDataEntity.PLAYED or UserDataEntity.POSITION)) {
                lastPlayedDate
            } else {
                server.lastPlayedDate?.toSdkInstant()
            },
    )
}
