package dev.jellyboost.core.database

import dev.jellyboost.core.database.dao.UserDataSql
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The owner join a foreign detail page reads and the pending drain's filter, against a real SQLite shaped by
 * the exported schema. `SERVER_A`/`USER_A` is signed in; `SERVER_B`/`USER_B` downloaded `ITEM`, and both
 * servers hand out that id.
 */
class DownloadOwnerUserDataSqlTest {
    private val db = JdbcSqlite()

    @BeforeEach
    fun schema() = db.createSchema(version = 17)

    @AfterEach
    fun close() = db.close()

    @Test
    fun `the owner join answers the row of the account the download row names`() {
        download(SERVER_B, USER_B)
        userData(USER_B, SERVER_B, position = 42L)

        ownersRows(SERVER_B) shouldContainExactly listOf(listOf(USER_B))
    }

    @Test
    fun `the signed-in account's row of the same id never answers for another server's download`() {
        download(SERVER_B, USER_B)
        userData(USER_A, SERVER_A, position = 7L)

        ownersRows(SERVER_B).shouldBeEmpty()
    }

    @Test
    fun `another account of the owner's server is not the owner`() {
        download(SERVER_B, USER_B)
        userData(OTHER_USER_B, SERVER_B, position = 9L)

        ownersRows(SERVER_B).shouldBeEmpty()
    }

    @Test
    fun `an item with no download row has no owner`() {
        userData(USER_B, SERVER_B, position = 42L)

        ownersRows(SERVER_B).shouldBeEmpty()
    }

    @Test
    fun `a drain of the signed-in account never reads a row written for the download's owner`() {
        userData(USER_B, SERVER_B, position = 42L, pending = true)
        userData(USER_A, SERVER_A, position = 7L, pending = true, item = OTHER_ITEM)

        pending(SERVER_A, USER_A) shouldContainExactly listOf(listOf(OTHER_ITEM))
        pending(SERVER_B, USER_B) shouldContainExactly listOf(listOf(ITEM))
    }

    @Test
    fun `removing or forgetting the owner's account keeps the row it still owes its server`() {
        userData(USER_B, SERVER_B, position = 42L, pending = true)
        userData(USER_B, SERVER_B, position = 9L, item = OTHER_ITEM)

        db.execNamed(UserDataSql.DELETE_SYNCED, mapOf("userId" to USER_B))

        pending(SERVER_B, USER_B) shouldContainExactly listOf(listOf(ITEM))
        db.rows("SELECT itemId FROM user_data") shouldContainExactly listOf(listOf(ITEM))
    }

    @Test
    fun `deleting the download, even mid-play, keeps the row it still owes its server`() {
        download(SERVER_B, USER_B)
        userData(USER_B, SERVER_B, position = 42L, pending = true)

        db.execNamed(UserDataSql.DELETE_SYNCED_OF_ITEMS, mapOf("serverId" to SERVER_B, "itemIds" to ITEM))

        pending(SERVER_B, USER_B) shouldContainExactly listOf(listOf(ITEM))
    }

    @Test
    fun `a settled row forgets which fields it changed, and a newer write keeps them`() {
        db.exec(
            "INSERT INTO user_data (itemId, userId, serverId, played, isFavorite, playbackPositionTicks, " +
                "toBeSynced, updatedAt, dirtyFields) VALUES (?, ?, ?, 0, 1, 0, 1, 5, 2), (?, ?, ?, 0, 0, 9, 1, 50, 4)",
            ITEM,
            USER_B,
            SERVER_B,
            OTHER_ITEM,
            USER_B,
            SERVER_B,
        )

        db.execNamed(UserDataSql.CLEAR_PENDING, mapOf("itemId" to ITEM, "userId" to USER_B, "syncedAt" to 5))
        db.execNamed(UserDataSql.CLEAR_PENDING, mapOf("itemId" to OTHER_ITEM, "userId" to USER_B, "syncedAt" to 5))

        db.rows("SELECT itemId, toBeSynced, dirtyFields FROM user_data ORDER BY updatedAt").map { row ->
            row.map { it.toString() }
        } shouldContainExactly listOf(listOf(ITEM, "0", "0"), listOf(OTHER_ITEM, "1", "4"))
    }

    @Test
    fun `a drain writes the server's values back over the row it pushed, never over a newer write`() {
        db.exec(
            "INSERT INTO user_data (itemId, userId, serverId, played, isFavorite, playbackPositionTicks, " +
                "toBeSynced, updatedAt, dirtyFields) VALUES (?, ?, ?, 0, 1, 0, 1, 5, 2), (?, ?, ?, 0, 0, 9, 1, 50, 4)",
            ITEM,
            USER_B,
            SERVER_B,
            OTHER_ITEM,
            USER_B,
            SERVER_B,
        )

        listOf(ITEM, OTHER_ITEM).forEach { item ->
            db.execNamed(
                UserDataSql.ADOPT_UNCHANGED_FIELDS,
                mapOf(
                    "played" to 1,
                    "isFavorite" to 1,
                    "positionTicks" to 77L,
                    "lastPlayedDate" to 3L,
                    "itemId" to item,
                    "userId" to USER_B,
                    "syncedAt" to 5,
                ),
            )
        }

        settled() shouldContainExactly
            listOf(
                listOf(ITEM, "1", "1", "77", "3", "1", "2"),
                listOf(OTHER_ITEM, "0", "0", "9", "null", "1", "4"),
            )
    }

    @Test
    fun `a single-field push narrows the row to what it left unsent, never a newer write's mask`() {
        db.exec(
            "INSERT INTO user_data (itemId, userId, serverId, played, isFavorite, playbackPositionTicks, " +
                "toBeSynced, updatedAt, dirtyFields) VALUES (?, ?, ?, 1, 1, 0, 1, 5, 7), (?, ?, ?, 1, 1, 0, 1, 50, 7)",
            ITEM,
            USER_B,
            SERVER_B,
            OTHER_ITEM,
            USER_B,
            SERVER_B,
        )

        listOf(ITEM, OTHER_ITEM).forEach { item ->
            db.execNamed(
                UserDataSql.KEEP_PENDING_FIELDS,
                mapOf("fields" to 5, "itemId" to item, "userId" to USER_B, "syncedAt" to 5),
            )
        }

        settled().map { listOf(it[0], it[5], it[6]) } shouldContainExactly
            listOf(listOf(ITEM, "1", "5"), listOf(OTHER_ITEM, "1", "7"))
    }

    private fun settled(): List<List<String>> =
        db
            .rows(
                "SELECT itemId, played, isFavorite, playbackPositionTicks, lastPlayedDate, toBeSynced, dirtyFields " +
                    "FROM user_data ORDER BY updatedAt",
            ).map { row -> row.map { it.toString() } }

    private fun ownersRows(serverId: String): List<List<Any?>> =
        db
            .rowsNamed(
                "SELECT userId FROM (${UserDataSql.DOWNLOAD_OWNERS_ROWS})",
                mapOf("serverId" to serverId, "itemIds" to ITEM),
            )

    private fun pending(
        serverId: String,
        userId: String,
    ): List<List<Any?>> =
        db.rowsNamed(
            "SELECT itemId FROM (${UserDataSql.PENDING_SYNC})",
            mapOf("serverId" to serverId, "userId" to userId),
        )

    private fun download(
        serverId: String,
        userId: String,
    ) = db.exec(
        "INSERT INTO downloads (itemId, serverId, userId, status, bytesDownloaded, bytesTotal, queuePosition, " +
            "directoryName, itemName, createdAt, updatedAt) VALUES (?, ?, ?, 'DOWNLOADED', 0, 0, 0, 'd', 'n', 1, 1)",
        ITEM,
        serverId,
        userId,
    )

    @Suppress("LongParameterList")
    private fun userData(
        userId: String,
        serverId: String,
        position: Long,
        pending: Boolean = false,
        item: String = ITEM,
    ) = db.exec(
        "INSERT INTO user_data (itemId, userId, serverId, played, isFavorite, playbackPositionTicks, " +
            "toBeSynced, updatedAt) VALUES (?, ?, ?, 0, 0, ?, ?, 1)",
        item,
        userId,
        serverId,
        position,
        if (pending) 1 else 0,
    )

    private companion object {
        const val SERVER_A = "11111111-1111-1111-1111-111111111111"
        const val SERVER_B = "22222222-2222-2222-2222-222222222222"
        const val USER_A = "aaaaaaaa-0000-0000-0000-00000000000a"
        const val USER_B = "bbbbbbbb-0000-0000-0000-00000000000b"
        const val OTHER_USER_B = "cccccccc-0000-0000-0000-00000000000c"
        const val ITEM = "dddddddd-0000-0000-0000-00000000000d"
        const val OTHER_ITEM = "eeeeeeee-0000-0000-0000-00000000000e"
    }
}
