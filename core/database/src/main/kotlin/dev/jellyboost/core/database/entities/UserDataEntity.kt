package dev.jellyboost.core.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import dev.jellyboost.core.database.DatabaseConstants
import java.time.Instant
import java.util.UUID

/**
 * Per-user playback state for one item, held locally so every user-data write is **local-first**: the row is
 * updated (and the UI patched) before the server is told anything.
 *
 * [toBeSynced] marks a row the server has not accepted yet. `UserDataSyncWorker` drains those rows
 * (most-recent-wins), and the download-delete cascade keeps a `UserDataEntity` only while the flag is set.
 *
 * @property dirtyFields which of [PLAYED], [FAVORITE] and [POSITION] this device changed since the row was last
 *   synced: the drain pushes those and takes the rest from the server, since a pending row may have been started
 *   from an older copy of the server's state. `0` on a pending row means it was written before the column existed
 *   (v17), and every field is pushed, as it was then.
 * @property playStateChangedAt when this device last wrote [PLAYED] or [POSITION]: the instant the drain weighs
 *   against the server's `lastPlayedDate` for those two fields. Not [updatedAt], which a favourite write moves
 *   too, and not [lastPlayedDate], which marking unwatched leaves alone and a seed copies from the server.
 *   `null` when this device never wrote either (v18). It is also the stamp a push of the position is settled
 *   against.
 * @property playedChangedAt when this device last wrote [PLAYED], and [favoriteChangedAt] when it last wrote
 *   [FAVORITE] (v19): a push of a field is settled only while that field's stamp is still the one pushed, so a
 *   field written again since — even back to the value sent — stays owed.
 * @property syncFailures how many runs in a row the server answered this row's request with an error about the
 *   item (v20), [syncFailingSince] when the first of them was (v21), and [syncRetryAfter] until when the sender
 *   leaves it be once enough of them span enough time. A local write or a settle resets all three.
 * @property serverId the server [userId] belongs to. Not part of the key — a user id is a random GUID, so
 *   it already names its server — but the pending drain filters on it: a row may only ever be pushed to the
 *   server it was written against.
 *
 * Carries NO access token — tokens live only in `SecureCredentialStore`.
 */
@Entity(
    tableName = "user_data",
    primaryKeys = ["itemId", "userId"],
    indices = [
        Index(value = ["toBeSynced"]),
    ],
)
data class UserDataEntity(
    val itemId: UUID,
    val userId: UUID,
    @ColumnInfo(defaultValue = DatabaseConstants.LEGACY_OWNER)
    val serverId: UUID,
    val played: Boolean = false,
    val isFavorite: Boolean = false,
    val playbackPositionTicks: Long = 0L,
    val lastPlayedDate: Instant? = null,
    val toBeSynced: Boolean = false,
    /** The local half of most-recent-wins. */
    val updatedAt: Instant,
    @ColumnInfo(defaultValue = "0")
    val dirtyFields: Int = 0,
    val playStateChangedAt: Instant? = null,
    val playedChangedAt: Instant? = null,
    val favoriteChangedAt: Instant? = null,
    @ColumnInfo(defaultValue = "0")
    val syncFailures: Int = 0,
    val syncRetryAfter: Instant? = null,
    val syncFailingSince: Instant? = null,
) {
    companion object {
        const val PLAYED = 1
        const val FAVORITE = 2
        const val POSITION = 4
        const val ALL_FIELDS = PLAYED or FAVORITE or POSITION
    }
}
