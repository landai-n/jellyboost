package dev.jellyboost.core.database

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Guards the one property that lets every version bump stay a Room `@AutoMigration`: **each schema is purely
 * additive over the last**. Room can only derive the `ALTER TABLE` when nothing was dropped, renamed or
 * retyped and every new `NOT NULL` column brings a SQL default; get it wrong and the failure is a crash on
 * upgrade, for the population a developer's own device does not represent.
 *
 * Reads the **exported schemas** — what Room actually migrates against — not the entity classes.
 */
class SchemaMigrationTest {
    @Test
    fun `the exported schema is the version the constants declare`() {
        val schema = schema(DatabaseConstants.DATABASE_VERSION)

        schema["database"]!!.jsonObject["version"]!!.jsonPrimitive.content shouldBe
            DatabaseConstants.DATABASE_VERSION.toString()
    }

    @Test
    fun `v5 to v6 adds the projection columns and touches nothing else`() {
        val before = columns(5, "downloads")
        val after = columns(6, "downloads")

        (after.keys - before.keys) shouldContainExactly setOf("projectedBytes", "sizeIsExact")
    }

    @Test
    fun `v5 to v6 drops no column and changes no type`() {
        val before = columns(5, "downloads")
        val after = columns(6, "downloads")

        // A dropped or retyped column is what `@AutoMigration` cannot derive, and what would leave an
        // existing install unable to open its own queue.
        (before.keys - after.keys).shouldBeEmpty()
        before.forEach { (name, column) -> after.getValue(name) shouldBe column }
    }

    @Test
    fun `projectedBytes is nullable, so an older row simply has no projection`() {
        val column = columns(6, "downloads").getValue("projectedBytes")

        column.affinity shouldBe "INTEGER"
        column.notNull shouldBe false
        // Nullable needs no default: a pre-v6 row reads back as NULL, which is "the ceiling is still the
        // best answer" — what that row always meant.
        column.defaultValue shouldBe null
    }

    @Test
    fun `sizeIsExact is NOT NULL with a SQL default, which is what keeps the bump automatic`() {
        val column = columns(6, "downloads").getValue("sizeIsExact")

        column.affinity shouldBe "INTEGER"
        column.notNull shouldBe true
        // `0` = "this size is only a ceiling", the honest reading of every row written before v6.
        column.defaultValue shouldBe "0"
    }

    @Test
    fun `v6 adds no table and removes none`() {
        tables(6) shouldContainExactly tables(5)
    }

    @Test
    fun `v7 to v8 adds the baked audio column and touches nothing else`() {
        val before = columns(7, "downloads")
        val after = columns(8, "downloads")

        (after.keys - before.keys) shouldContainExactly setOf("bakedAudioStreamIndex")
    }

    @Test
    fun `v7 to v8 drops no column and changes no type`() {
        val before = columns(7, "downloads")
        val after = columns(8, "downloads")

        (before.keys - after.keys).shouldBeEmpty()
        before.forEach { (name, column) -> after.getValue(name) shouldBe column }
    }

    @Test
    fun `bakedAudioStreamIndex is nullable, so an older row simply records no pin`() {
        val column = columns(8, "downloads").getValue("bakedAudioStreamIndex")

        column.affinity shouldBe "INTEGER"
        column.notNull shouldBe false
        // `NULL` is the honest reading of every row written before v8: nothing recorded which track it got,
        // so offline playback keeps its old `defaultAudioStreamIndex` assumption for exactly those.
        column.defaultValue shouldBe null
    }

    @Test
    fun `v8 adds no table and removes none`() {
        tables(8) shouldContainExactly tables(7)
    }

    @Test
    fun `v8 to v9 changes no column at all, on any table`() {
        // v9 is an *index-only* bump, which Room can still derive — but only because nothing about the
        // columns moved.
        tables(9) shouldContainExactly tables(8)
        tables(9).forEach { table -> columns(9, table) shouldBe columns(8, table) }
    }

    @Test
    fun `v9 replaces the items indices the query plans never used`() {
        val before = indices(8, "items")
        val after = indices(9, "items")

        (after - before.keys) shouldBe
            mapOf(
                "index_items_source_type" to listOf("source", "type"),
                "index_items_source_cachedAt" to listOf("source", "cachedAt"),
            )
        // Three single-column indices out: `sortName` was BINARY where both consumers sort `COLLATE NOCASE`
        // (never chosen at all), and `source`/`cachedAt` are subsumed by the composites — EXPLAIN QUERY PLAN
        // is byte-identical without them.
        (before.keys - after.keys) shouldContainExactly
            setOf("index_items_source", "index_items_cachedAt", "index_items_sortName")
    }

    @Test
    fun `v9 gives the sibling-size lookups the composite they filter on`() {
        val before = indices(8, "downloads")
        val after = indices(9, "downloads")

        (after - before.keys) shouldBe
            mapOf("index_downloads_seriesName_quality" to listOf("seriesName", "quality"))
        (before.keys - after.keys).shouldBeEmpty()
    }

    @Test
    fun `v10 to v11 adds the grouping columns and touches nothing else`() {
        val before = columns(10, "downloads")
        val after = columns(11, "downloads")

        (after.keys - before.keys) shouldContainExactly setOf("itemType", "albumName", "groupId")
    }

    @Test
    fun `v10 to v11 drops no column and changes no type`() {
        val before = columns(10, "downloads")
        val after = columns(11, "downloads")

        (before.keys - after.keys).shouldBeEmpty()
        before.forEach { (name, column) -> after.getValue(name) shouldBe column }
    }

    @Test
    fun `the grouping columns are nullable with no default, which is what keeps the bump automatic`() {
        val after = columns(11, "downloads")

        // Nullable with no default: a row that predates these columns reads back as NULL, which is what
        // sends the read path to the cached item for its kind and heading.
        listOf("itemType", "albumName", "groupId").forEach { name ->
            val column = after.getValue(name)
            column.affinity shouldBe "TEXT"
            column.notNull shouldBe false
            column.defaultValue shouldBe null
        }
    }

    @Test
    fun `v11 adds no table and removes none`() {
        tables(11) shouldContainExactly tables(10)
    }

    @Test
    fun `v11 adds no index, since the grouping happens in Kotlin`() {
        indices(11, "downloads") shouldBe indices(10, "downloads")
    }

    @Test
    fun `v11 to v12 adds the artist column and touches nothing else`() {
        val before = columns(11, "downloads")
        val after = columns(12, "downloads")

        (after.keys - before.keys) shouldContainExactly setOf("artistName")
    }

    @Test
    fun `v11 to v12 drops no column and changes no type`() {
        val before = columns(11, "downloads")
        val after = columns(12, "downloads")

        (before.keys - after.keys).shouldBeEmpty()
        before.forEach { (name, column) -> after.getValue(name) shouldBe column }
    }

    @Test
    fun `artistName is nullable with no default, which is what keeps the bump automatic`() {
        val column = columns(12, "downloads").getValue("artistName")

        column.affinity shouldBe "TEXT"
        column.notNull shouldBe false
        // NULL on every row written before v12, which is what sends the read path to the cached item.
        column.defaultValue shouldBe null
    }

    @Test
    fun `v12 adds no table, removes none, and adds no index`() {
        tables(12) shouldContainExactly tables(11)
        indices(12, "downloads") shouldBe indices(11, "downloads")
    }

    @Test
    fun `v12 to v13 adds the revision column to items and touches nothing else`() {
        val before = columns(12, "items")
        val after = columns(13, "items")

        (after.keys - before.keys) shouldContainExactly setOf("revisedAt")
    }

    @Test
    fun `v12 to v13 drops no column and changes no type`() {
        val before = columns(12, "items")
        val after = columns(13, "items")

        (before.keys - after.keys).shouldBeEmpty()
        before.forEach { (name, column) -> after.getValue(name) shouldBe column }
    }

    @Test
    fun `revisedAt is NOT NULL with a SQL default, which is what keeps the bump automatic`() {
        val column = columns(13, "items").getValue("revisedAt")

        column.affinity shouldBe "INTEGER"
        column.notNull shouldBe true
        // The epoch: "this row's blob was last replaced at some unrecorded time", which is the honest
        // reading of every row written before v13 and earlier than any real write can be — so the
        // first rewrite after the upgrade invalidates whatever memo was holding it.
        column.defaultValue shouldBe "0"
    }

    @Test
    fun `v13 adds no table, removes none, and adds no index`() {
        tables(13) shouldContainExactly tables(12)
        // Read only through `WHERE id IN (…)`, which the primary key already answers.
        indices(13, "items") shouldBe indices(12, "items")
    }

    @Test
    fun `v13 to v14 drops no column and changes no type, on any table`() {
        // The first bump that is not purely additive: Room rebuilds four tables to widen their keys, and it
        // can still derive that only while every old column survives unchanged.
        tables(14) shouldContainExactly tables(13)
        tables(13).forEach { table ->
            val before = columns(13, table)
            val after = columns(14, table)
            (before.keys - after.keys).shouldBeEmpty()
            before.forEach { (name, column) -> after.getValue(name) shouldBe column }
        }
    }

    @Test
    fun `v14 adds only owner columns, each NOT NULL with the legacy default`() {
        val added =
            tables(14)
                .associateWith { table ->
                    columns(14, table).keys - columns(13, table).keys
                }.filterValues { it.isNotEmpty() }

        added shouldBe
            mapOf(
                "items" to setOf("serverId"),
                "downloads" to setOf("serverId"),
                "download_files" to setOf("serverId"),
                "user_data" to setOf("serverId"),
                "library_views" to setOf("serverId", "userId"),
            )
        added.forEach { (table, names) ->
            names.forEach { name ->
                val column = columns(14, table).getValue(name)
                column.affinity shouldBe "TEXT"
                column.notNull shouldBe true
                // A row written before v14 belongs to nobody until `ServerScopeDao.claimLegacyRows` places it.
                column.defaultValue shouldBe "'${DatabaseConstants.LEGACY_OWNER}'"
            }
        }
    }

    @Test
    fun `v14 leads the items list indices with the server`() {
        val before = indices(13, "items")
        val after = indices(14, "items")

        (after - before.keys) shouldBe
            mapOf(
                "index_items_serverId_source_type" to listOf("serverId", "source", "type"),
                "index_items_serverId_source_cachedAt" to listOf("serverId", "source", "cachedAt"),
            )
        (before.keys - after.keys) shouldContainExactly setOf("index_items_source_type", "index_items_source_cachedAt")
    }

    @Test
    fun `v14 to v15 adds the artist credits column to items and touches nothing else`() {
        tables(15) shouldContainExactly tables(14)
        tables(14).forEach { table ->
            val before = columns(14, table)
            val after = columns(15, table)
            (after.keys - before.keys) shouldBe if (table == "items") setOf("artistIds") else emptySet()
            (before.keys - after.keys).shouldBeEmpty()
            before.forEach { (name, column) -> after.getValue(name) shouldBe column }
        }
    }

    @Test
    fun `artistIds is NOT NULL with an empty default, which is what keeps the bump automatic`() {
        val column = columns(15, "items").getValue("artistIds")

        column.affinity shouldBe "TEXT"
        column.notNull shouldBe true
        // Empty = "no credits recorded yet": the album-artist column still answers for such a row.
        column.defaultValue shouldBe "''"
    }

    @Test
    fun `v15 adds no index`() {
        indices(15, "items") shouldBe indices(14, "items")
    }

    private data class Column(
        val affinity: String,
        val notNull: Boolean,
        val defaultValue: String?,
    )

    @Test
    fun `v15 to v16 adds the last-used column to users and touches nothing else`() {
        val before = columns(15, "users")
        val after = columns(16, "users")

        (after.keys - before.keys) shouldContainExactly setOf("lastUsedAt")
        (before.keys - after.keys).shouldBeEmpty()
        before.forEach { (name, column) -> after.getValue(name) shouldBe column }
    }

    @Test
    fun `lastUsedAt is nullable, so an account saved before v16 simply has no last use`() {
        val column = columns(16, "users").getValue("lastUsedAt")

        column.affinity shouldBe "INTEGER"
        column.notNull shouldBe false
        column.defaultValue shouldBe null
    }

    @Test
    fun `v16 adds no table, removes none and changes no other table's columns`() {
        tables(16) shouldContainExactly tables(15)
        (tables(15) - "users").forEach { table -> columns(16, table) shouldBe columns(15, table) }
    }

    @Test
    fun `v16 to v17 adds the changed-fields column to user_data and touches nothing else`() {
        val before = columns(16, "user_data")
        val after = columns(17, "user_data")

        (after.keys - before.keys) shouldContainExactly setOf("dirtyFields")
        (before.keys - after.keys).shouldBeEmpty()
        before.forEach { (name, column) -> after.getValue(name) shouldBe column }
    }

    @Test
    fun `dirtyFields is NOT NULL with a zero default, the legacy every-field reading of a pending row`() {
        val column = columns(17, "user_data").getValue("dirtyFields")

        column.affinity shouldBe "INTEGER"
        column.notNull shouldBe true
        column.defaultValue shouldBe "0"
    }

    @Test
    fun `v17 adds no table, removes none and changes no other table's columns`() {
        tables(17) shouldContainExactly tables(16)
        (tables(16) - "user_data").forEach { table -> columns(17, table) shouldBe columns(16, table) }
    }

    @Test
    fun `v17 to v18 adds the play-state stamp to user_data and touches nothing else`() {
        val before = columns(17, "user_data")
        val after = columns(18, "user_data")

        (after.keys - before.keys) shouldContainExactly setOf("playStateChangedAt")
        (before.keys - after.keys).shouldBeEmpty()
        before.forEach { (name, column) -> after.getValue(name) shouldBe column }
    }

    @Test
    fun `playStateChangedAt is a nullable integer, null on every row written before it`() {
        val column = columns(18, "user_data").getValue("playStateChangedAt")

        column.affinity shouldBe "INTEGER"
        column.notNull shouldBe false
        column.defaultValue shouldBe null
    }

    @Test
    fun `v18 adds no table, removes none and changes no other table's columns`() {
        tables(18) shouldContainExactly tables(17)
        (tables(17) - "user_data").forEach { table -> columns(18, table) shouldBe columns(17, table) }
    }

    @Test
    fun `v18 to v19 adds the played and favourite stamps to user_data and touches nothing else`() {
        val before = columns(18, "user_data")
        val after = columns(19, "user_data")

        (after.keys - before.keys) shouldContainExactly setOf("playedChangedAt", "favoriteChangedAt")
        (before.keys - after.keys).shouldBeEmpty()
        before.forEach { (name, column) -> after.getValue(name) shouldBe column }
    }

    @Test
    fun `the played and favourite stamps are nullable integers, null on every row written before them`() {
        listOf("playedChangedAt", "favoriteChangedAt").forEach { name ->
            val column = columns(19, "user_data").getValue(name)

            column.affinity shouldBe "INTEGER"
            column.notNull shouldBe false
            column.defaultValue shouldBe null
        }
    }

    @Test
    fun `v19 adds no table, removes none and changes no other table's columns`() {
        tables(19) shouldContainExactly tables(18)
        (tables(18) - "user_data").forEach { table -> columns(19, table) shouldBe columns(18, table) }
    }

    @Test
    fun `v19 to v20 adds the failure count and retry time to user_data and touches nothing else`() {
        val before = columns(19, "user_data")
        val after = columns(20, "user_data")

        (after.keys - before.keys) shouldContainExactly setOf("syncFailures", "syncRetryAfter")
        (before.keys - after.keys).shouldBeEmpty()
        before.forEach { (name, column) -> after.getValue(name) shouldBe column }
    }

    @Test
    fun `the failure count starts at zero on every row and the retry time is null`() {
        val count = columns(20, "user_data").getValue("syncFailures")
        count.affinity shouldBe "INTEGER"
        count.notNull shouldBe true
        count.defaultValue shouldBe "0"

        val retryAfter = columns(20, "user_data").getValue("syncRetryAfter")
        retryAfter.affinity shouldBe "INTEGER"
        retryAfter.notNull shouldBe false
        retryAfter.defaultValue shouldBe null
    }

    @Test
    fun `v20 adds no table, removes none and changes no other table's columns`() {
        tables(20) shouldContainExactly tables(19)
        (tables(19) - "user_data").forEach { table -> columns(20, table) shouldBe columns(19, table) }
    }

    @Test
    fun `v20 to v21 adds when a row started failing to user_data and touches nothing else`() {
        val before = columns(20, "user_data")
        val after = columns(21, "user_data")

        (after.keys - before.keys) shouldContainExactly setOf("syncFailingSince")
        (before.keys - after.keys).shouldBeEmpty()
        before.forEach { (name, column) -> after.getValue(name) shouldBe column }
        val since = after.getValue("syncFailingSince")
        since.affinity shouldBe "INTEGER"
        since.notNull shouldBe false
        since.defaultValue shouldBe null
    }

    @Test
    fun `v21 adds no table, removes none and changes no other table's columns`() {
        tables(21) shouldContainExactly tables(20)
        (tables(20) - "user_data").forEach { table -> columns(21, table) shouldBe columns(20, table) }
    }

    private fun schema(version: Int): JsonObject {
        val file = File(SCHEMA_DIR, "$version.json")
        check(file.exists()) { "No exported schema at ${file.absolutePath}; run a build first." }
        return Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun tables(version: Int): Set<String> =
        schema(version)["database"]!!
            .jsonObject["entities"]!!
            .jsonArray
            .map { it.jsonObject["tableName"]!!.jsonPrimitive.content }
            .toSet()

    private fun columns(
        version: Int,
        table: String,
    ): Map<String, Column> =
        schema(version)["database"]!!
            .jsonObject["entities"]!!
            .jsonArray
            .first { it.jsonObject["tableName"]!!.jsonPrimitive.content == table }
            .jsonObject["fields"]!!
            .jsonArray
            .associate { element ->
                val field = element.jsonObject
                field["columnName"]!!.jsonPrimitive.content to
                    Column(
                        affinity = field["affinity"]!!.jsonPrimitive.content,
                        notNull = field["notNull"]?.jsonPrimitive?.content == "true",
                        defaultValue = field["defaultValue"]?.jsonPrimitive?.content,
                    )
            }

    /** name → the columns, in index order. */
    private fun indices(
        version: Int,
        table: String,
    ): Map<String, List<String>> =
        schema(version)["database"]!!
            .jsonObject["entities"]!!
            .jsonArray
            .first { it.jsonObject["tableName"]!!.jsonPrimitive.content == table }
            .jsonObject["indices"]
            ?.jsonArray
            .orEmpty()
            .associate { element ->
                val index = element.jsonObject
                index["name"]!!.jsonPrimitive.content to
                    index["columnNames"]!!.jsonArray.map { it.jsonPrimitive.content }
            }

    private companion object {
        /** Where the Room convention plugin exports them. */
        const val SCHEMA_DIR = "schemas/dev.jellyboost.core.database.JellyfinDatabase"
    }
}
