package dev.jellyboost.core.database

import dev.jellyboost.core.database.DatabaseConstants.LEGACY_OWNER
import dev.jellyboost.core.database.dao.LegacyClaimSql
import dev.jellyboost.core.database.dao.ServerScopeDao
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * v13 → v14 is the first bump that is not purely additive: four primary keys gain a server id, so Room
 * rebuilds `items`, `library_views`, `downloads` and `download_files`. This runs the **generated** migration
 * and then [LegacyClaimSql] against a real SQLite holding a v13 install's rows.
 *
 * The two-server fixture: `SERVER_A` with `USER_A`, `SERVER_B` with `USER_B`. `USER_B` is the session.
 */
class ServerScopeMigrationTest {
    private lateinit var db: JdbcSqlite

    @BeforeEach
    fun createVersion13() {
        db = JdbcSqlite()
        db.createSchema(version = 13)
        db.exec(
            "INSERT INTO servers (id, name, version) VALUES (?, 'test-server', '10.11'), (?, 'second-server', '10.11')",
            SERVER_A,
            SERVER_B,
        )
        db.exec(
            "INSERT INTO users (id, serverId, name) VALUES (?, ?, 'Alice'), (?, ?, 'Bob')",
            USER_A,
            SERVER_A,
            USER_B,
            SERVER_B,
        )
    }

    @AfterEach
    fun close() = db.close()

    @Test
    fun `the migration keeps every row, and its files, through the table rebuilds`() {
        download("episode-a", USER_A)
        download("film-b", USER_B)
        item("episode-a")
        item("film-b")
        libraryView("movies")
        userData("episode-a", USER_A)

        migrate()

        db.rows("SELECT itemId FROM downloads ORDER BY itemId").flatten() shouldContainExactly
            listOf("episode-a", "film-b")
        // The parent table is dropped and recreated under its children: a cascade there would have emptied this.
        db.rows("SELECT itemId FROM download_files ORDER BY itemId").flatten() shouldContainExactly
            listOf("episode-a", "film-b")
        db.rows("SELECT id FROM items ORDER BY id").flatten() shouldContainExactly listOf("episode-a", "film-b")
        db.rows("SELECT id FROM library_views").flatten() shouldContainExactly listOf("movies")
        db.rows("SELECT itemId FROM user_data").flatten() shouldContainExactly listOf("episode-a")
        db.rows("PRAGMA foreign_key_check").shouldBeEmpty()
    }

    @Test
    fun `the migrated tables are exactly the exported v14 schema`() {
        migrate()

        JdbcSqlite.entities(version = 14).forEach { entity ->
            val table = entity.getValue("tableName").toString().trim('"')
            val exportedKey = entity.getValue("primaryKey").toString()
            db.primaryKey(table).forEach { column -> exportedKey.contains("\"$column\"") shouldBe true }
        }
        db.primaryKey("items") shouldContainExactly listOf("id", "serverId")
        db.primaryKey("downloads") shouldContainExactly listOf("itemId", "serverId")
        db.primaryKey("library_views") shouldContainExactly listOf("id", "serverId", "userId")
        db.primaryKey("user_data") shouldContainExactly listOf("itemId", "userId")
    }

    @Test
    fun `a migrated row belongs to nobody until it is claimed`() {
        download("film-b", USER_B)
        item("film-b")
        userData("film-b", USER_B)
        libraryView("movies")

        migrate()

        listOf("downloads", "download_files", "items", "user_data", "library_views").forEach { table ->
            db.rows("SELECT DISTINCT serverId FROM $table").flatten() shouldContainExactly listOf(LEGACY_OWNER)
        }
    }

    @Test
    fun `two servers can hold the same item id once migrated`() {
        item("shared-id")
        download("shared-id", USER_B)
        migrate()
        claim()

        db.exec(
            "INSERT INTO items (id, serverId, name, sortName, type, source, cachedAt, genres, dto) " +
                "VALUES ('shared-id', ?, 'n', 'n', 'MOVIE', 'DOWNLOAD', 1, '', '{}')",
            SERVER_A,
        )
        db.exec(
            "INSERT INTO downloads (itemId, serverId, userId, status, bytesDownloaded, bytesTotal, " +
                "queuePosition, directoryName, itemName, createdAt, updatedAt) " +
                "VALUES ('shared-id', ?, ?, 'QUEUED', 0, 0, 2, 'd', 'n', 1, 1)",
            SERVER_A,
            USER_A,
        )

        db.rows("SELECT serverId FROM items WHERE id = 'shared-id' ORDER BY serverId").flatten() shouldContainExactly
            listOf(SERVER_A, SERVER_B)
        db
            .rows(
                "SELECT serverId FROM downloads WHERE itemId = 'shared-id' ORDER BY serverId",
            ).flatten() shouldContainExactly
            listOf(SERVER_A, SERVER_B)
    }

    @Test
    fun `a pending change is claimed for its own user's server, not the session's`() {
        userData("episode-a", USER_A)
        userData("film-b", USER_B)
        migrate()

        claim()

        db.rows("SELECT userId, serverId FROM user_data ORDER BY itemId") shouldContainExactly
            listOf(listOf(USER_A, SERVER_A), listOf(USER_B, SERVER_B))
    }

    @Test
    fun `a pending change whose user row is gone stays unclaimed rather than joining the session`() {
        userData("orphan", UNKNOWN_USER)
        migrate()

        claim()

        db.rows("SELECT serverId FROM user_data").flatten() shouldContainExactly listOf(LEGACY_OWNER)
    }

    @Test
    fun `a download is claimed for the server of the account that enqueued it, and its files follow`() {
        download("episode-a", USER_A)
        download("film-b", USER_B)
        download("orphan", UNKNOWN_USER)
        migrate()
        db.exec("PRAGMA foreign_keys = ON")

        claim()

        val expected = listOf(listOf("episode-a", SERVER_A), listOf("film-b", SERVER_B), listOf("orphan", SERVER_B))
        db.rows("SELECT itemId, serverId FROM downloads ORDER BY itemId") shouldContainExactly expected
        db.rows("SELECT itemId, serverId FROM download_files ORDER BY itemId") shouldContainExactly expected
        db.rows("PRAGMA foreign_key_check").shouldBeEmpty()
    }

    @Test
    fun `another server's download takes its item and the parents it opens through`() {
        download("episode-a", USER_A)
        item("episode-a", type = "EPISODE", seriesId = "series-a", seasonId = "season-a")
        item("series-a", type = "SERIES")
        item("season-a", type = "SEASON", seriesId = "series-a")
        download("episode-b", USER_B)
        item("episode-b", type = "EPISODE", seriesId = "series-b")
        item("series-b", type = "SERIES")
        item("browsed", source = "BROWSE_CACHE")
        migrate()

        claim()

        db.rows("SELECT id FROM items WHERE serverId = ? ORDER BY id", SERVER_A).flatten() shouldContainExactly
            listOf("episode-a", "season-a", "series-a")
        db.rows("SELECT id FROM items WHERE serverId = ? ORDER BY id", SERVER_B).flatten() shouldContainExactly
            listOf("browsed", "episode-b", "series-b")
    }

    @Test
    fun `a parent the session's own download also needs stays with the session`() {
        download("episode-a", USER_A)
        item("episode-a", type = "EPISODE", seriesId = "shared-series")
        download("episode-b", USER_B)
        item("episode-b", type = "EPISODE", seriesId = "shared-series")
        item("shared-series", type = "SERIES")
        migrate()

        claim()

        db.rows("SELECT serverId FROM items WHERE id = 'shared-series'").flatten() shouldContainExactly listOf(SERVER_B)
    }

    @Test
    fun `the library list is claimed for the session's account`() {
        libraryView("movies")
        migrate()

        claim()

        db.rows("SELECT serverId, userId FROM library_views") shouldContainExactly listOf(listOf(SERVER_B, USER_B))
    }

    @Test
    fun `a claim that follows a failed one converges over the rows the session wrote meanwhile`() {
        download("film-b", USER_B)
        item("film-b")
        item("browsed", source = "BROWSE_CACHE")
        libraryView("movies")
        userData("film-b", USER_B)
        migrate()
        db.exec("PRAGMA foreign_keys = ON")
        // The first claim failed and the session came up anyway: a home load and a re-tapped Download
        // wrote the same ids under the session's own server.
        sessionItem("film-b", source = "BROWSE_CACHE")
        sessionItem("browsed", source = "BROWSE_CACHE")
        db.exec(
            "INSERT INTO library_views (id, serverId, userId, name, collectionType, sortIndex, cachedAt) " +
                "VALUES ('movies', ?, ?, 'Films', 'MOVIES', 0, 2)",
            SERVER_B,
            USER_B,
        )
        db.exec(
            "INSERT INTO downloads (itemId, serverId, userId, status, bytesDownloaded, bytesTotal, " +
                "queuePosition, directoryName, itemName, createdAt, updatedAt) " +
                "VALUES ('film-b', ?, ?, 'QUEUED', 0, 0, 2, 'film-b (2)', 'n', 2, 2)",
            SERVER_B,
            USER_B,
        )

        claim()

        listOf("items", "downloads", "download_files", "user_data", "library_views").forEach { table ->
            db.rows("SELECT COUNT(*) FROM $table WHERE serverId = ?", LEGACY_OWNER).flatten() shouldContainExactly
                listOf(0)
        }
        // The complete download and its rich item row stand; the cache row and the re-queued twin are gone.
        db.rows("SELECT status, directoryName FROM downloads") shouldContainExactly
            listOf(listOf("DOWNLOADED", "film-b"))
        db.rows("SELECT itemId FROM download_files").flatten() shouldContainExactly listOf("film-b")
        db.rows("SELECT id, source, name FROM items ORDER BY id") shouldContainExactly
            listOf(listOf("browsed", "BROWSE_CACHE", "written-since"), listOf("film-b", "DOWNLOAD", "n"))
        db.rows("SELECT name FROM library_views").flatten() shouldContainExactly listOf("Films")
        db.rows("SELECT serverId FROM user_data").flatten() shouldContainExactly listOf(SERVER_B)
        db.rows("PRAGMA foreign_key_check").shouldBeEmpty()
    }

    @Test
    fun `claiming twice changes nothing the second time`() {
        download("episode-a", USER_A)
        item("episode-a")
        download("film-b", USER_B)
        item("film-b")
        userData("film-b", USER_B)
        migrate()
        claim()
        val once = snapshot()

        // The second session is the *other* account: nothing already placed may move to it.
        claim(serverId = SERVER_A, userId = USER_A)

        snapshot() shouldContainExactlyInAnyOrder once
    }

    private fun snapshot(): List<List<Any?>> =
        db.rows("SELECT 'items', id, serverId FROM items") +
            db.rows("SELECT 'downloads', itemId, serverId FROM downloads") +
            db.rows("SELECT 'files', itemId, serverId FROM download_files") +
            db.rows("SELECT 'user_data', itemId, serverId FROM user_data")

    private fun migrate() {
        db.exec("BEGIN")
        JellyfinDatabase_AutoMigration_13_14_Impl().migrate(db.connection)
        db.exec("COMMIT")
    }

    /** The real `claimLegacyRows`, so the order of its statements is the one under test. */
    private fun claim(
        serverId: String = SERVER_B,
        userId: String = USER_B,
    ) = runTest {
        db.exec("BEGIN")
        JdbcServerScopeDao(db).claimLegacyRows(UUID.fromString(serverId), UUID.fromString(userId))
        db.exec("COMMIT")
    }

    private fun sessionItem(
        id: String,
        source: String,
    ) = db.exec(
        "INSERT INTO items (id, serverId, name, sortName, type, source, cachedAt, genres, dto) " +
            "VALUES (?, ?, 'written-since', 'n', 'MOVIE', ?, 2, '', '{}')",
        id,
        SERVER_B,
        source,
    )

    private fun item(
        id: String,
        type: String = "MOVIE",
        source: String = "DOWNLOAD",
        seriesId: String? = null,
        seasonId: String? = null,
    ) = db.exec(
        "INSERT INTO items (id, name, sortName, type, source, cachedAt, genres, dto, seriesId, seasonId) " +
            "VALUES (?, 'n', 'n', ?, ?, 1, '', '{}', ?, ?)",
        id,
        type,
        source,
        seriesId,
        seasonId,
    )

    private fun download(
        itemId: String,
        userId: String,
    ) {
        db.exec(
            "INSERT INTO downloads (itemId, userId, status, bytesDownloaded, bytesTotal, queuePosition, " +
                "directoryName, itemName, createdAt, updatedAt) VALUES (?, ?, 'DOWNLOADED', 1, 1, 1, ?, 'n', 1, 1)",
            itemId,
            userId,
            itemId,
        )
        db.exec(
            "INSERT INTO download_files (itemId, type, fileName, path, url, bytesDownloaded, bytesTotal, status) " +
                "VALUES (?, 'MEDIA', 'f', 'p', 'u', 1, 1, 'DOWNLOADED')",
            itemId,
        )
    }

    private fun userData(
        itemId: String,
        userId: String,
    ) = db.exec(
        "INSERT INTO user_data (itemId, userId, played, isFavorite, playbackPositionTicks, toBeSynced, updatedAt) " +
            "VALUES (?, ?, 1, 0, 0, 1, 1)",
        itemId,
        userId,
    )

    private fun libraryView(id: String) =
        db.exec(
            "INSERT INTO library_views (id, name, collectionType, sortIndex, cachedAt) " +
                "VALUES (?, 'Movies', 'MOVIES', 0, 1)",
            id,
        )

    private companion object {
        const val SERVER_A = "11111111-1111-1111-1111-111111111111"
        const val SERVER_B = "22222222-2222-2222-2222-222222222222"
        const val USER_A = "aaaaaaaa-0000-0000-0000-000000000001"
        const val USER_B = "bbbbbbbb-0000-0000-0000-000000000002"
        const val UNKNOWN_USER = "cccccccc-0000-0000-0000-000000000003"
    }
}

/** Each statement goes to SQLite as written; only [claimLegacyRows], inherited, decides the order. */
private class JdbcServerScopeDao(
    private val db: JdbcSqlite,
) : ServerScopeDao {
    private fun run(
        sql: String,
        serverId: UUID? = null,
        userId: UUID? = null,
    ) = db.execNamed(sql, mapOf("serverId" to serverId?.toString(), "userId" to userId?.toString()))

    override suspend fun userDataFromUsers() = run(LegacyClaimSql.USER_DATA_FROM_USERS)

    override suspend fun userDataOfUser(
        serverId: UUID,
        userId: UUID,
    ) = run(LegacyClaimSql.USER_DATA_OF_USER, serverId, userId)

    override suspend fun downloadsShadowingUsersRows() = run(LegacyClaimSql.DOWNLOADS_SHADOWING_USERS_ROWS)

    override suspend fun downloadsFromUsers() = run(LegacyClaimSql.DOWNLOADS_FROM_USERS)

    override suspend fun downloadsShadowingRemainingRows(serverId: UUID) =
        run(LegacyClaimSql.DOWNLOADS_SHADOWING_REMAINING_ROWS, serverId)

    override suspend fun downloadsRemaining(serverId: UUID) = run(LegacyClaimSql.DOWNLOADS_REMAINING, serverId)

    override suspend fun itemsOfForeignDownloads(serverId: UUID) =
        run(LegacyClaimSql.ITEMS_OF_FOREIGN_DOWNLOADS, serverId)

    override suspend fun itemsOfForeignDownloadsAlreadyHeld(serverId: UUID) =
        run(LegacyClaimSql.ITEMS_OF_FOREIGN_DOWNLOADS_ALREADY_HELD, serverId)

    override suspend fun parentsOfForeignDownloads(serverId: UUID) =
        run(LegacyClaimSql.PARENTS_OF_FOREIGN_DOWNLOADS, serverId)

    override suspend fun itemsShadowingLegacyDownloads(serverId: UUID) =
        run(LegacyClaimSql.ITEMS_SHADOWING_LEGACY_DOWNLOADS, serverId)

    override suspend fun itemsShadowedBySession(serverId: UUID) =
        run(LegacyClaimSql.ITEMS_SHADOWED_BY_SESSION, serverId)

    override suspend fun itemsRemaining(serverId: UUID) = run(LegacyClaimSql.ITEMS_REMAINING, serverId)

    override suspend fun libraryViewsShadowedBySession(
        serverId: UUID,
        userId: UUID,
    ) = run(LegacyClaimSql.LIBRARY_VIEWS_SHADOWED_BY_SESSION, serverId, userId)

    override suspend fun libraryViewsRemaining(
        serverId: UUID,
        userId: UUID,
    ) = run(LegacyClaimSql.LIBRARY_VIEWS_REMAINING, serverId, userId)
}
