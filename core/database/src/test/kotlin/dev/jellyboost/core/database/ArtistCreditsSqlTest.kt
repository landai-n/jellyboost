package dev.jellyboost.core.database

import dev.jellyboost.core.database.dao.ItemArtistSql
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

/**
 * The generated 14 → 15 migration and the offline artist-albums query, run against a real SQLite shaped
 * by the exported schemas. The two-server fixture: `SERVER_A` holds the music, `SERVER_B` a twin id.
 */
class ArtistCreditsSqlTest {
    private val db = JdbcSqlite()

    @AfterEach
    fun close() = db.close()

    @Test
    fun `the migration keeps every item and gives it an empty credit list`() {
        db.createSchema(version = 14)
        db.exec(
            "INSERT INTO items (id, serverId, name, sortName, type, source, cachedAt, genres, dto, albumArtistId) " +
                "VALUES ('album', ?, 'n', 'n', 'MUSIC_ALBUM', 'DOWNLOAD', 1, '', '{}', ?)",
            SERVER_A,
            ARTIST_A,
        )

        db.exec("BEGIN")
        JellyfinDatabase_AutoMigration_14_15_Impl().migrate(db.connection)
        db.exec("COMMIT")

        db.rows("SELECT id, albumArtistId, artistIds FROM items") shouldContainExactly
            listOf(listOf("album", ARTIST_A, ""))
        db.primaryKey("items") shouldContainExactly listOf("id", "serverId")
    }

    @Test
    fun `an album artist finds their album`() {
        album("album", albumArtist = ARTIST_A)

        albumsOf(ARTIST_A) shouldContainExactly listOf("album")
    }

    @Test
    fun `an artist named in the album's own credits finds it`() {
        album("album", albumArtist = ARTIST_A, credits = listOf(ARTIST_A, ARTIST_B))

        albumsOf(ARTIST_B) shouldContainExactly listOf("album")
    }

    @Test
    fun `an artist credited only on one downloaded track finds that track's album`() {
        album("album", albumArtist = ARTIST_A, credits = listOf(ARTIST_A))
        track("duet", album = "album", albumArtist = ARTIST_A, credits = listOf(ARTIST_A, ARTIST_C))

        albumsOf(ARTIST_C) shouldContainExactly listOf("album")
    }

    @Test
    fun `an artist nobody credits finds nothing`() {
        album("album", albumArtist = ARTIST_A, credits = listOf(ARTIST_A, ARTIST_B))
        track("duet", album = "album", albumArtist = ARTIST_A, credits = listOf(ARTIST_A, ARTIST_C))

        albumsOf(ARTIST_D).shouldBeEmpty()
    }

    @Test
    fun `another server's track never pulls this server's album in`() {
        album("album", albumArtist = ARTIST_A)
        track("duet", album = "album", albumArtist = ARTIST_A, credits = listOf(ARTIST_C), server = SERVER_B)

        albumsOf(ARTIST_C).shouldBeEmpty()
    }

    @Test
    fun `a browsed album is not a downloaded one`() {
        album("album", albumArtist = ARTIST_A, source = "BROWSE_CACHE")

        albumsOf(ARTIST_A).shouldBeEmpty()
    }

    private fun albumsOf(artist: String): List<Any?> =
        db
            .rowsNamed(
                "SELECT id FROM (${ItemArtistSql.ALBUMS_OF_ARTIST})",
                mapOf(
                    "serverId" to SERVER_A,
                    "source" to "DOWNLOAD",
                    "albumType" to "MUSIC_ALBUM",
                    "audioType" to "AUDIO",
                    "artistId" to artist,
                ),
            ).flatten()

    private fun album(
        id: String,
        albumArtist: String,
        credits: List<String> = emptyList(),
        source: String = "DOWNLOAD",
    ) = insert(id, "MUSIC_ALBUM", source, SERVER_A, albumId = null, albumArtist, credits)

    private fun track(
        id: String,
        album: String,
        albumArtist: String,
        credits: List<String>,
        server: String = SERVER_A,
    ) = insert(id, "AUDIO", "DOWNLOAD", server, album, albumArtist, credits)

    @Suppress("LongParameterList")
    private fun insert(
        id: String,
        type: String,
        source: String,
        server: String,
        albumId: String?,
        albumArtist: String,
        credits: List<String>,
    ) {
        if (db.rows("SELECT name FROM sqlite_master WHERE name = 'items'").isEmpty()) db.createSchema(version = 15)
        db.exec(
            "INSERT INTO items (id, serverId, name, sortName, type, source, cachedAt, genres, dto, " +
                "albumId, albumArtistId, artistIds) VALUES (?, ?, 'n', 'n', ?, ?, 1, '', '{}', ?, ?, ?)",
            id,
            server,
            type,
            source,
            albumId,
            albumArtist,
            credits.joinToString("\n"),
        )
    }

    private companion object {
        const val SERVER_A = "11111111-1111-1111-1111-111111111111"
        const val SERVER_B = "22222222-2222-2222-2222-222222222222"
        const val ARTIST_A = "aaaaaaaa-0000-0000-0000-00000000000a"
        const val ARTIST_B = "bbbbbbbb-0000-0000-0000-00000000000b"
        const val ARTIST_C = "cccccccc-0000-0000-0000-00000000000c"
        const val ARTIST_D = "dddddddd-0000-0000-0000-00000000000d"
    }
}
