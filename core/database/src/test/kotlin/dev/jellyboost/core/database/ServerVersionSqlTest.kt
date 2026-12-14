package dev.jellyboost.core.database

import dev.jellyboost.core.database.dao.ServerSql
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** `ServerDao.updateVersion`'s statement, run against a real SQLite shaped by the latest exported schema. */
class ServerVersionSqlTest {
    private val db = JdbcSqlite()

    @BeforeEach
    fun createSchema() {
        db.createSchema(version = 16)
        db.exec("INSERT INTO servers (id, name, version) VALUES (?, 'test-server', ?)", SERVER, "10.11.11")
        db.exec("INSERT INTO servers (id, name, version) VALUES (?, 'test-server', NULL)", OTHER_SERVER)
    }

    @AfterEach
    fun close() = db.close()

    @Test
    fun `a newer version replaces the stored one, on that server only`() {
        updateVersion(SERVER, "12.4.0") shouldBe 1

        db.rows("SELECT id, version FROM servers ORDER BY id") shouldContainExactly
            listOf(listOf(SERVER, "12.4.0"), listOf(OTHER_SERVER, null))
    }

    @Test
    fun `an unchanged version changes no row`() {
        updateVersion(SERVER, "10.11.11") shouldBe 0
    }

    @Test
    fun `a server with no stored version gets one`() {
        updateVersion(OTHER_SERVER, "12.4.0") shouldBe 1

        db.rows("SELECT version FROM servers WHERE id = ?", OTHER_SERVER) shouldContainExactly listOf(listOf("12.4.0"))
    }

    private fun updateVersion(
        id: String,
        version: String,
    ): Int {
        db.execNamed(ServerSql.UPDATE_VERSION, mapOf("id" to id, "version" to version))
        return (db.rows("SELECT changes()").single().single() as Number).toInt()
    }

    private companion object {
        const val SERVER = "11111111-1111-1111-1111-111111111111"
        const val OTHER_SERVER = "22222222-2222-2222-2222-222222222222"
    }
}
