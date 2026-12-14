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
    fun schema() = db.createSchema(version = 21)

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

    // ---- the sender's settle: SETTLE_SENT ------------------------------------------------------------

    @Test
    fun `a pass clears every field it owed that nothing has written since`() {
        pendingRow(ITEM, dirty = 7, playedAt = 3, playStateAt = 3, favoriteAt = 5)

        settle(ITEM, owed = 7, read = Stamps(3, 3, 5))

        owed() shouldContainExactly listOf(listOf(ITEM, "0", "0"))
    }

    @Test
    fun `a field written during the round trip stays owed with its newer value, and only that one`() {
        // Position and watched were read at 5; a tick has since moved the position (and its stamp) on.
        pendingRow(ITEM, dirty = 5, position = 9, playedAt = 5, playStateAt = 50, updatedAt = 50)

        // The server won the position: its 77 must not land over the tick's 9.
        settle(ITEM, owed = 5, read = Stamps(5, 5, null), taken = 4, server = Server(position = 77))

        settled() shouldContainExactly listOf(listOf(ITEM, "0", "0", "9", "null", "1", "4"))
    }

    @Test
    fun `a field first written during the round trip stays owed`() {
        // Watched was read and sent at 5; the heart landed at 50, after the read.
        pendingRow(ITEM, dirty = 7, playedAt = 5, playStateAt = 5, favoriteAt = 50, updatedAt = 50)

        settle(ITEM, owed = 5, read = Stamps(5, 5, null))

        owed() shouldContainExactly listOf(listOf(ITEM, "1", "2"))
    }

    @Test
    fun `a heart, an unheart and a heart again keep the favourite owed though it is back to the value sent`() {
        // The heart pushed was read at 5; unheart at 20 and heart at 30 landed while it was out.
        pendingRow(ITEM, dirty = 2, favourite = 1, favoriteAt = 30, updatedAt = 30)

        settle(ITEM, owed = 2, read = Stamps(null, null, 5))

        owed() shouldContainExactly listOf(listOf(ITEM, "1", "2"))
    }

    @Test
    fun `watched, unwatched and watched again keep the played state owed though it is back to the value sent`() {
        pendingRow(ITEM, dirty = 5, played = 1, playedAt = 30, playStateAt = 30, updatedAt = 30)

        settle(ITEM, owed = 5, read = Stamps(5, 5, null))

        owed() shouldContainExactly listOf(listOf(ITEM, "1", "5"))
    }

    @Test
    fun `the server's values land on the fields it won, never on one written since`() {
        pendingRow(ITEM, dirty = 4, position = 9, playStateAt = 5)
        pendingRow(OTHER_ITEM, dirty = 4, position = 9, playStateAt = 50, updatedAt = 50)
        val won = Server(played = 1, favourite = 1, position = 77, lastPlayed = 3)

        listOf(ITEM, OTHER_ITEM).forEach { item ->
            settle(item, owed = 4, read = Stamps(null, 5, null), taken = 7, server = won, takeLastPlayed = true)
        }

        settled() shouldContainExactly
            listOf(
                listOf(ITEM, "1", "1", "77", "3", "0", "0"),
                // The position was written since: it, and the date that travels with it, stay this device's.
                listOf(OTHER_ITEM, "1", "1", "9", "null", "1", "4"),
            )
    }

    @Test
    fun `a pushed field keeps this device's value whatever the server held`() {
        pendingRow(ITEM, dirty = 2, favourite = 1, favoriteAt = 5)

        settle(ITEM, owed = 2, read = Stamps(null, null, 5), taken = 5, server = Server(played = 1, position = 77))

        settled() shouldContainExactly listOf(listOf(ITEM, "1", "1", "77", "null", "0", "0"))
    }

    @Test
    fun `a row from before the stamps settles on its missing stamps`() {
        pendingRow(ITEM, dirty = 2, favourite = 1)

        settle(ITEM, owed = 2, read = Stamps(null, null, null))

        owed() shouldContainExactly listOf(listOf(ITEM, "0", "0"))
    }

    @Test
    fun `a row written before the mask existed is left whole`() {
        pendingRow(ITEM, dirty = 0, playedAt = 5, playStateAt = 5)

        settle(ITEM, owed = 1, read = Stamps(5, 5, null), taken = 6, server = Server(favourite = 1))

        settled() shouldContainExactly listOf(listOf(ITEM, "0", "0", "0", "null", "1", "0"))
    }

    // ---- a row the server keeps refusing: RECORD_SYNC_FAILURE ----------------------------------------

    @Test
    fun `refused runs spanning the window count against the row and set when it is tried again`() {
        pendingRow(ITEM, dirty = 2, favourite = 1, favoriteAt = 5)

        listOf(10L, 25L, 40L).forEach { at -> failed(ITEM, readAt = 5, at = at) }

        failures() shouldContainExactly listOf(listOf(ITEM, "3", "10", "99", "1"))
    }

    @Test
    fun `refused runs crowded inside the window set no retry time, however many`() {
        pendingRow(ITEM, dirty = 2, favourite = 1, favoriteAt = 5)

        (10L..21L).forEach { at -> failed(ITEM, readAt = 5, at = at) }

        failures() shouldContainExactly listOf(listOf(ITEM, "12", "10", "null", "1"))
    }

    @Test
    fun `below the limit a refused run sets no retry time`() {
        pendingRow(ITEM, dirty = 2, favourite = 1, favoriteAt = 5)

        listOf(10L, 60L).forEach { at -> failed(ITEM, readAt = 5, at = at) }

        failures() shouldContainExactly listOf(listOf(ITEM, "2", "10", "null", "1"))
    }

    @Test
    fun `a refusal is not counted against a row written since it was read`() {
        pendingRow(ITEM, dirty = 2, favourite = 1, favoriteAt = 50, updatedAt = 50)

        failed(ITEM, readAt = 5, at = 60)

        failures() shouldContainExactly listOf(listOf(ITEM, "0", "null", "null", "1"))
    }

    @Test
    fun `a settle starts the count again`() {
        pendingRow(ITEM, dirty = 2, favourite = 1, favoriteAt = 5)
        listOf(10L, 25L, 40L).forEach { at -> failed(ITEM, readAt = 5, at = at) }

        settle(ITEM, owed = 2, read = Stamps(null, null, 5))

        failures() shouldContainExactly listOf(listOf(ITEM, "0", "null", "null", "0"))
    }

    @Test
    fun `clearing a row starts the count again`() {
        pendingRow(ITEM, dirty = 0, favourite = 1)
        listOf(10L, 25L, 40L).forEach { at -> failed(ITEM, readAt = 5, at = at) }

        db.execNamed(UserDataSql.CLEAR_PENDING, mapOf("itemId" to ITEM, "userId" to USER_B, "syncedAt" to 5))

        failures() shouldContainExactly listOf(listOf(ITEM, "0", "null", "null", "0"))
    }

    /** One refused run at [at], with a window of 30 and a retry time of 99. */
    private fun failed(
        item: String,
        readAt: Long,
        at: Long,
    ) = db.execNamed(
        UserDataSql.RECORD_SYNC_FAILURE,
        mapOf(
            "itemId" to item,
            "userId" to USER_B,
            "readAt" to readAt,
            "now" to at,
            "limit" to 3,
            "spanStartedBy" to at - 30,
            "retryAfter" to 99,
        ),
    )

    /** Item, `syncFailures`, `syncFailingSince`, `syncRetryAfter`, `toBeSynced`. */
    private fun failures(): List<List<String>> =
        db
            .rows(
                "SELECT itemId, syncFailures, syncFailingSince, syncRetryAfter, toBeSynced FROM user_data " +
                    "ORDER BY updatedAt",
            ).map { row -> row.map { it.toString() } }

    @Suppress("LongParameterList")
    private fun pendingRow(
        item: String,
        dirty: Int,
        played: Int = 0,
        favourite: Int = 0,
        position: Long = 0,
        playedAt: Long? = null,
        playStateAt: Long? = null,
        favoriteAt: Long? = null,
        updatedAt: Long = 5,
    ) = db.exec(
        "INSERT INTO user_data (itemId, userId, serverId, played, isFavorite, playbackPositionTicks, toBeSynced, " +
            "updatedAt, dirtyFields, playedChangedAt, playStateChangedAt, favoriteChangedAt) " +
            "VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?, ?)",
        item,
        USER_B,
        SERVER_B,
        played,
        favourite,
        position,
        updatedAt,
        dirty,
        playedAt,
        playStateAt,
        favoriteAt,
    )

    /** The stamps the sender read the row with. */
    private data class Stamps(
        val playedAt: Long?,
        val playStateAt: Long?,
        val favoriteAt: Long?,
    )

    /** The server's state the sender fetched. */
    private data class Server(
        val played: Int = 0,
        val favourite: Int = 0,
        val position: Long = 0,
        val lastPlayed: Long? = null,
    )

    @Suppress("LongParameterList")
    private fun settle(
        item: String,
        owed: Int,
        read: Stamps,
        taken: Int = 0,
        server: Server = Server(),
        takeLastPlayed: Boolean = false,
    ) = db.execNamed(
        UserDataSql.SETTLE_SENT,
        mapOf(
            "itemId" to item,
            "userId" to USER_B,
            "owed" to owed,
            "taken" to taken,
            "playedAt" to read.playedAt,
            "playStateAt" to read.playStateAt,
            "favoriteAt" to read.favoriteAt,
            "played" to server.played,
            "isFavorite" to server.favourite,
            "positionTicks" to server.position,
            "lastPlayedDate" to server.lastPlayed,
            "takeLastPlayed" to if (takeLastPlayed) 1 else 0,
        ),
    )

    /** Item, `toBeSynced`, `dirtyFields`. */
    private fun owed(): List<List<String>> = settled().map { listOf(it[0], it[5], it[6]) }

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
