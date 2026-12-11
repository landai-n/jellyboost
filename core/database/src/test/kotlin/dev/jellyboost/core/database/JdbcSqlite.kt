package dev.jellyboost.core.database

import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLITE_DATA_TEXT
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

/**
 * A real SQLite, on the JVM, shaped by the **exported** schemas — the only way a unit test here can execute
 * the SQL Room will run on a device. DAO tests elsewhere use in-memory fakes, which prove the callers and
 * nothing about a statement.
 */
internal class JdbcSqlite : AutoCloseable {
    val jdbc: Connection = DriverManager.getConnection("jdbc:sqlite::memory:")

    /** The same view of the database the generated `Migration` classes are written against. */
    val connection: SQLiteConnection = JdbcConnection(jdbc)

    fun createSchema(version: Int) {
        entities(version).forEach { entity ->
            val table = entity["tableName"]!!.jsonPrimitive.content
            exec(entity["createSql"]!!.jsonPrimitive.content.replace(TABLE_PLACEHOLDER, table))
            entity["indices"]?.jsonArray.orEmpty().forEach { index ->
                exec(
                    index.jsonObject["createSql"]!!
                        .jsonPrimitive.content
                        .replace(TABLE_PLACEHOLDER, table),
                )
            }
        }
    }

    fun exec(
        sql: String,
        vararg args: Any?,
    ) {
        jdbc.prepareStatement(sql).use { statement ->
            args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.execute()
        }
    }

    /**
     * Runs a statement written with Room's `:name` parameters. SQLite numbers named parameters by first
     * appearance, which is the order they are bound in here.
     */
    fun execNamed(
        sql: String,
        args: Map<String, Any?>,
    ) {
        val names =
            NAMED_PARAMETER
                .findAll(sql)
                .map { it.groupValues[1] }
                .distinct()
                .toList()
        exec(sql, *names.map { args.getValue(it) }.toTypedArray())
    }

    /** [rows] for a statement written with Room's `:name` parameters, bound as [execNamed] binds them. */
    fun rowsNamed(
        sql: String,
        args: Map<String, Any?>,
    ): List<List<Any?>> {
        val names =
            NAMED_PARAMETER
                .findAll(sql)
                .map { it.groupValues[1] }
                .distinct()
                .toList()
        return rows(sql, *names.map { args.getValue(it) }.toTypedArray())
    }

    fun rows(
        sql: String,
        vararg args: Any?,
    ): List<List<Any?>> =
        jdbc.prepareStatement(sql).use { statement ->
            args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.executeQuery().use { result ->
                buildList {
                    while (result.next()) add((1..result.metaData.columnCount).map { result.getObject(it) })
                }
            }
        }

    /** table → primary-key columns, in key order. */
    fun primaryKey(table: String): List<String> =
        rows("PRAGMA table_info(`$table`)")
            .filter { (it[PK_ORDINAL] as Number).toInt() > 0 }
            .sortedBy { (it[PK_ORDINAL] as Number).toInt() }
            .map { it[1] as String }

    override fun close() = jdbc.close()

    companion object {
        private const val SCHEMA_DIR = "schemas/dev.jellyboost.core.database.JellyfinDatabase"
        private const val TABLE_PLACEHOLDER = "\${TABLE_NAME}"
        private const val PK_ORDINAL = 5
        private val NAMED_PARAMETER = Regex(":([A-Za-z]+)")

        fun entities(version: Int) =
            Json
                .parseToJsonElement(File(SCHEMA_DIR, "$version.json").readText())
                .jsonObject["database"]!!
                .jsonObject["entities"]!!
                .jsonArray
                .map { it.jsonObject }
    }
}

private class JdbcConnection(
    private val jdbc: Connection,
) : SQLiteConnection {
    override fun prepare(sql: String): SQLiteStatement = JdbcStatement(jdbc.prepareStatement(sql))

    override fun close() = Unit
}

private class JdbcStatement(
    private val statement: PreparedStatement,
) : SQLiteStatement {
    private var result: ResultSet? = null
    private var stepped = false

    override fun bindBlob(
        index: Int,
        value: ByteArray,
    ) = statement.setBytes(index, value)

    override fun bindDouble(
        index: Int,
        value: Double,
    ) = statement.setDouble(index, value)

    override fun bindLong(
        index: Int,
        value: Long,
    ) = statement.setLong(index, value)

    override fun bindText(
        index: Int,
        value: String,
    ) = statement.setString(index, value)

    override fun bindNull(index: Int) = statement.setNull(index, Types.NULL)

    override fun getBlob(index: Int): ByteArray = current().getBytes(index + 1)

    override fun getDouble(index: Int): Double = current().getDouble(index + 1)

    override fun getLong(index: Int): Long = current().getLong(index + 1)

    override fun getText(index: Int): String = current().getString(index + 1)

    override fun isNull(index: Int): Boolean = current().getObject(index + 1) == null

    override fun getColumnCount(): Int = statement.metaData?.columnCount ?: 0

    override fun getColumnName(index: Int): String = statement.metaData.getColumnName(index + 1)

    override fun getColumnType(index: Int): Int =
        when (current().getObject(index + 1)) {
            null -> SQLITE_DATA_NULL
            is ByteArray -> SQLITE_DATA_BLOB
            is Double, is Float -> SQLITE_DATA_FLOAT
            is Number -> SQLITE_DATA_INTEGER
            else -> SQLITE_DATA_TEXT
        }

    override fun step(): Boolean {
        if (!stepped) {
            stepped = true
            result = if (statement.execute()) statement.resultSet else null
        }
        return result?.next() ?: false
    }

    override fun reset() {
        result?.close()
        result = null
        stepped = false
    }

    override fun clearBindings() = statement.clearParameters()

    override fun close() {
        result?.close()
        statement.close()
    }

    private fun current(): ResultSet = checkNotNull(result) { "step() has not returned a row" }
}
