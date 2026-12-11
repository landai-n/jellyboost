package dev.jellyboost.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import dev.jellyboost.core.database.DatabaseConstants.LEGACY_OWNER
import java.util.UUID

/**
 * The statements [ServerScopeDao.claimLegacyRows] runs, in order. Constants rather than inline strings so
 * the JVM test can run the very same SQL against a real SQLite file.
 */
object LegacyClaimSql {
    /** A user row survives sign-out, so it still says which server a pending change was written against. */
    const val USER_DATA_FROM_USERS =
        "UPDATE user_data SET serverId = (SELECT u.serverId FROM users AS u WHERE u.id = user_data.userId) " +
            "WHERE serverId = '$LEGACY_OWNER' AND userId IN (SELECT id FROM users)"

    const val USER_DATA_OF_USER =
        "UPDATE user_data SET serverId = :serverId WHERE serverId = '$LEGACY_OWNER' AND userId = :userId"

    /**
     * A claim that failed once leaves the session running beside unclaimed rows, and a re-tapped download
     * then exists twice. The older row wins — it is the one whose files are complete — and the newer one
     * goes before the claim would collide with it on the key.
     */
    const val DOWNLOADS_SHADOWING_USERS_ROWS =
        "DELETE FROM downloads WHERE serverId != '$LEGACY_OWNER' AND itemId IN (" +
            "SELECT l.itemId FROM downloads AS l INNER JOIN users AS u ON u.id = l.userId " +
            "WHERE l.serverId = '$LEGACY_OWNER' AND u.serverId = downloads.serverId)"

    /** `download_files` follows through its `ON UPDATE CASCADE` key. */
    const val DOWNLOADS_FROM_USERS =
        "UPDATE downloads SET serverId = (SELECT u.serverId FROM users AS u WHERE u.id = downloads.userId) " +
            "WHERE serverId = '$LEGACY_OWNER' AND userId IN (SELECT id FROM users)"

    const val DOWNLOADS_SHADOWING_REMAINING_ROWS =
        "DELETE FROM downloads WHERE serverId = :serverId " +
            "AND itemId IN (SELECT itemId FROM downloads WHERE serverId = '$LEGACY_OWNER')"

    const val DOWNLOADS_REMAINING =
        "UPDATE downloads SET serverId = :serverId WHERE serverId = '$LEGACY_OWNER'"

    /** A download enqueued on another server takes its own cached item with it. */
    const val ITEMS_OF_FOREIGN_DOWNLOADS =
        "UPDATE OR IGNORE items SET serverId = " +
            "(SELECT d.serverId FROM downloads AS d WHERE d.itemId = items.id AND d.serverId != :serverId) " +
            "WHERE serverId = '$LEGACY_OWNER' " +
            "AND id IN (SELECT itemId FROM downloads WHERE serverId != :serverId)"

    /**
     * …and the series, season, album and artist rows that item opens through — unless a download of the
     * session's own server needs the same parent, in which case it stays here: one row cannot serve both.
     */
    const val PARENTS_OF_FOREIGN_DOWNLOADS =
        "UPDATE OR IGNORE items SET serverId = (" +
            "SELECT c.serverId FROM items AS c " +
            "WHERE c.serverId NOT IN ('$LEGACY_OWNER', :serverId) AND c.source = 'DOWNLOAD' " +
            "AND items.id IN (c.parentId, c.seriesId, c.seasonId, c.albumId, c.albumArtistId) LIMIT 1) " +
            "WHERE serverId = '$LEGACY_OWNER' AND source = 'DOWNLOAD' " +
            "AND EXISTS (" +
            "SELECT 1 FROM items AS c " +
            "WHERE c.serverId NOT IN ('$LEGACY_OWNER', :serverId) AND c.source = 'DOWNLOAD' " +
            "AND items.id IN (c.parentId, c.seriesId, c.seasonId, c.albumId, c.albumArtistId)) " +
            "AND NOT EXISTS (" +
            "SELECT 1 FROM items AS c " +
            "WHERE c.serverId = '$LEGACY_OWNER' AND c.source = 'DOWNLOAD' " +
            "AND c.id IN (SELECT itemId FROM downloads WHERE serverId = :serverId) " +
            "AND items.id IN (c.parentId, c.seriesId, c.seasonId, c.albumId, c.albumArtistId))"

    /** Where that server already holds the item, its row stands and the unclaimed one is spent. */
    const val ITEMS_OF_FOREIGN_DOWNLOADS_ALREADY_HELD =
        "DELETE FROM items WHERE serverId = '$LEGACY_OWNER' " +
            "AND id IN (SELECT itemId FROM downloads WHERE serverId != :serverId)"

    /**
     * The two ways a session that ran beside unclaimed rows can hold the same id. An unclaimed
     * **download** row carries the rich blob and must not lose to a browse-cache row written since;
     * in every other pairing the session's row is the newer copy of the same thing.
     */
    const val ITEMS_SHADOWING_LEGACY_DOWNLOADS =
        "DELETE FROM items WHERE serverId = :serverId AND source = 'BROWSE_CACHE' " +
            "AND id IN (SELECT id FROM items WHERE serverId = '$LEGACY_OWNER' AND source = 'DOWNLOAD')"

    const val ITEMS_SHADOWED_BY_SESSION =
        "DELETE FROM items WHERE serverId = '$LEGACY_OWNER' " +
            "AND id IN (SELECT id FROM items WHERE serverId = :serverId)"

    const val ITEMS_REMAINING =
        "UPDATE items SET serverId = :serverId WHERE serverId = '$LEGACY_OWNER'"

    const val LIBRARY_VIEWS_SHADOWED_BY_SESSION =
        "DELETE FROM library_views WHERE serverId = '$LEGACY_OWNER' " +
            "AND id IN (SELECT id FROM library_views WHERE serverId = :serverId AND userId = :userId)"

    const val LIBRARY_VIEWS_REMAINING =
        "UPDATE library_views SET serverId = :serverId, userId = :userId WHERE serverId = '$LEGACY_OWNER'"
}

/**
 * Gives the rows written before schema v14 — when nothing recorded a server — the owner they always had.
 *
 * It cannot be a migration step: which server the device is signed in to is not in this database (the
 * credential store holds it), and that is the answer for every row no `users` row can place.
 */
@Dao
interface ServerScopeDao {
    /**
     * Runs on each session establishment and costs an index miss once a run has gone through. It also has
     * to converge after a run that **failed**: the session came up regardless and may have written rows
     * under its own id beside the unclaimed ones, so each re-homing statement is preceded by one that
     * settles which of two rows for the same key stands.
     *
     * What a `users` row can place goes to that user's server, whoever is signed in now; that is what keeps
     * another account's pending changes and another server's downloads out of this session's hands. The
     * rest was, by construction, written under the one identity the app could hold: the current one.
     */
    @Transaction
    suspend fun claimLegacyRows(
        serverId: UUID,
        userId: UUID,
    ) {
        userDataFromUsers()
        userDataOfUser(serverId, userId)
        downloadsShadowingUsersRows()
        downloadsFromUsers()
        downloadsShadowingRemainingRows(serverId)
        downloadsRemaining(serverId)
        itemsOfForeignDownloads(serverId)
        itemsOfForeignDownloadsAlreadyHeld(serverId)
        parentsOfForeignDownloads(serverId)
        itemsShadowingLegacyDownloads(serverId)
        itemsShadowedBySession(serverId)
        itemsRemaining(serverId)
        libraryViewsShadowedBySession(serverId, userId)
        libraryViewsRemaining(serverId, userId)
    }

    @Query(LegacyClaimSql.DOWNLOADS_SHADOWING_USERS_ROWS)
    suspend fun downloadsShadowingUsersRows()

    @Query(LegacyClaimSql.DOWNLOADS_SHADOWING_REMAINING_ROWS)
    suspend fun downloadsShadowingRemainingRows(serverId: UUID)

    @Query(LegacyClaimSql.ITEMS_OF_FOREIGN_DOWNLOADS_ALREADY_HELD)
    suspend fun itemsOfForeignDownloadsAlreadyHeld(serverId: UUID)

    @Query(LegacyClaimSql.ITEMS_SHADOWING_LEGACY_DOWNLOADS)
    suspend fun itemsShadowingLegacyDownloads(serverId: UUID)

    @Query(LegacyClaimSql.ITEMS_SHADOWED_BY_SESSION)
    suspend fun itemsShadowedBySession(serverId: UUID)

    @Query(LegacyClaimSql.LIBRARY_VIEWS_SHADOWED_BY_SESSION)
    suspend fun libraryViewsShadowedBySession(
        serverId: UUID,
        userId: UUID,
    )

    @Query(LegacyClaimSql.USER_DATA_FROM_USERS)
    suspend fun userDataFromUsers()

    @Query(LegacyClaimSql.USER_DATA_OF_USER)
    suspend fun userDataOfUser(
        serverId: UUID,
        userId: UUID,
    )

    @Query(LegacyClaimSql.DOWNLOADS_FROM_USERS)
    suspend fun downloadsFromUsers()

    @Query(LegacyClaimSql.DOWNLOADS_REMAINING)
    suspend fun downloadsRemaining(serverId: UUID)

    @Query(LegacyClaimSql.ITEMS_OF_FOREIGN_DOWNLOADS)
    suspend fun itemsOfForeignDownloads(serverId: UUID)

    @Query(LegacyClaimSql.PARENTS_OF_FOREIGN_DOWNLOADS)
    suspend fun parentsOfForeignDownloads(serverId: UUID)

    @Query(LegacyClaimSql.ITEMS_REMAINING)
    suspend fun itemsRemaining(serverId: UUID)

    @Query(LegacyClaimSql.LIBRARY_VIEWS_REMAINING)
    suspend fun libraryViewsRemaining(
        serverId: UUID,
        userId: UUID,
    )
}
