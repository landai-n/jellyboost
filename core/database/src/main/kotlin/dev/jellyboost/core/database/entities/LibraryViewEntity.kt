package dev.jellyboost.core.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import dev.jellyboost.core.database.DatabaseConstants
import java.time.Instant
import java.util.UUID

/**
 * Only the libraries this app supports are stored — `getUserViews` results are filtered before they reach
 * this table, so [collectionType] is the domain `CollectionKind` name.
 *
 * Keyed by user as well as server: which libraries exist is a per-account answer (library access is a user
 * policy), and a row per account is what lets an account switched to while offline still see its own list.
 *
 * @property sortIndex the position the server returned this library at; the offline read replays that order
 *   rather than sorting alphabetically, so *My Media* looks the same either way.
 */
@Entity(tableName = "library_views", primaryKeys = ["id", "serverId", "userId"])
data class LibraryViewEntity(
    val id: UUID,
    @ColumnInfo(defaultValue = DatabaseConstants.LEGACY_OWNER)
    val serverId: UUID,
    @ColumnInfo(defaultValue = DatabaseConstants.LEGACY_OWNER)
    val userId: UUID,
    val name: String,
    val collectionType: String,
    val sortIndex: Int,
    val cachedAt: Instant,
    val primaryImageTag: String? = null,
    val thumbImageTag: String? = null,
)
