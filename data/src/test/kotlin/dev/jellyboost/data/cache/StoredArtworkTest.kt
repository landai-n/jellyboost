package dev.jellyboost.data.cache

import dev.jellyboost.core.common.model.DownloadFileType
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.database.entities.DownloadFileEntity
import dev.jellyboost.data.cache.CacheFixtures.SERVER_A
import dev.jellyboost.data.cache.CacheFixtures.SERVER_B
import dev.jellyboost.data.cache.CacheFixtures.entity
import dev.jellyboost.data.cache.CacheFixtures.uuid
import dev.jellyboost.data.mapper.FakeImageUrlFactory
import dev.jellyboost.data.mapper.ItemMapper
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.UUID

/**
 * Another server's rows draw the artwork their downloads stored, by reference, and never a URL of the signed-in
 * server ([SERVER_A] here), which may hand out the same id for a different item. Ids: film `uuid(1)`, episode
 * `uuid(2)` of season `uuid(3)` of series `uuid(4)`, track `uuid(5)` on album `uuid(6)`.
 */
class StoredArtworkTest {
    @TempDir
    lateinit var storage: File

    private val files = mutableMapOf<UUID, List<DownloadFileEntity>>()

    private val origin =
        object : ArtworkOrigin {
            override fun isSignedIn(serverId: UUID): Boolean = serverId == SERVER_A

            override suspend fun storedFiles(serverId: UUID): List<DownloadFileEntity> = files[serverId].orEmpty()
        }

    private val mapper = ItemEntityMapper(ItemMapper(FakeImageUrlFactory()), FakeImageUrlFactory(), origin = origin)

    @Test
    fun `another server's film draws its stored poster and backdrop, and no thumb or logo`() =
        runTest {
            val poster = write("poster.webp")
            val backdrop = write("backdrop.webp")
            files[SERVER_B] =
                listOf(
                    image(uuid(1), DownloadFileType.IMAGE_PRIMARY, serverUrl(uuid(1), "Primary"), poster),
                    image(uuid(1), DownloadFileType.IMAGE_BACKDROP, serverUrl(uuid(1), "Backdrop"), backdrop),
                )

            val item =
                mapper
                    .toDomainOrNull(
                        entity(film(), serverId = SERVER_B),
                        null,
                        mapper.artworkOf(SERVER_B),
                    ).shouldNotBeNull()

            item.primaryImageUrl.shouldNotBeNull() shouldStartWith "jellyboost-artwork://$SERVER_B/${uuid(1)}/Primary"
            item.backdropImageUrl.shouldNotBeNull() shouldStartWith "jellyboost-artwork://$SERVER_B/${uuid(1)}/Backdrop"
            item.thumbImageUrl.shouldBeNull()
            item.logoImageUrl.shouldBeNull()
            mapper.storedArtworkFile(item.primaryImageUrl.shouldNotBeNull()) shouldBe poster
            mapper.storedArtworkFile(item.backdropImageUrl.shouldNotBeNull()) shouldBe backdrop
        }

    @Test
    fun `the signed-in server's row keeps its server urls`() =
        runTest {
            mapper.artworkOf(SERVER_A).shouldBeNull()

            val item = mapper.toDomainOrNull(entity(film(), serverId = SERVER_A)).shouldNotBeNull()

            item.primaryImageUrl shouldBe "https://server/Items/${uuid(1)}/Images/PRIMARY?tag=p&maxWidth=320"
            item.thumbImageUrl.shouldNotBeNull() shouldStartWith "https://server/"
        }

    @Test
    fun `another server's row mapped without its artwork draws nothing rather than a server url`() =
        runTest {
            val item = mapper.toDomainOrNull(entity(film(), serverId = SERVER_B)).shouldNotBeNull()

            item.primaryImageUrl.shouldBeNull()
            item.backdropImageUrl.shouldBeNull()
            item.thumbImageUrl.shouldBeNull()
            item.logoImageUrl.shouldBeNull()
        }

    @Test
    fun `an episode without a stored backdrop draws its still, and its season the series poster`() =
        runTest {
            val still = write("still.webp")
            val seriesPoster = write("series.webp")
            files[SERVER_B] =
                listOf(
                    image(uuid(2), DownloadFileType.IMAGE_PRIMARY, serverUrl(uuid(2), "Primary"), still),
                    // A dash-less id in the stored URL still names the series.
                    image(
                        uuid(2),
                        DownloadFileType.IMAGE_SERIES_PRIMARY,
                        serverUrl(uuid(4), "Primary", dashless = true),
                        seriesPoster,
                    ),
                )
            val artwork = mapper.artworkOf(SERVER_B)

            val episode = mapper.toDomainOrNull(entity(episode(), serverId = SERVER_B), null, artwork).shouldNotBeNull()
            val season = mapper.toDomainOrNull(entity(season(), serverId = SERVER_B), null, artwork).shouldNotBeNull()
            val seriesCard =
                mapper
                    .toSeriesCardOrNull(
                        entity(episode(), serverId = SERVER_B),
                        artwork,
                    ).shouldNotBeNull()

            episode.backdropImageUrl.shouldBeNull()
            mapper.storedArtworkFile(episode.primaryImageUrl.shouldNotBeNull()) shouldBe still
            mapper.storedArtworkFile(season.primaryImageUrl.shouldNotBeNull()) shouldBe seriesPoster
            mapper.storedArtworkFile(seriesCard.primaryImageUrl.shouldNotBeNull()) shouldBe seriesPoster
        }

    @Test
    fun `an episode's own still is never its series poster`() =
        runTest {
            files[SERVER_B] =
                listOf(
                    image(
                        uuid(2),
                        DownloadFileType.IMAGE_SERIES_PRIMARY,
                        serverUrl(uuid(4), "Primary"),
                        write("s.webp"),
                    ),
                )

            val episode =
                mapper
                    .toDomainOrNull(entity(episode(), serverId = SERVER_B), null, mapper.artworkOf(SERVER_B))
                    .shouldNotBeNull()

            // Own tag first, then the series': the still is not stored, so the series poster is what it draws.
            episode.primaryImageUrl.shouldNotBeNull() shouldStartWith
                "jellyboost-artwork://$SERVER_B/${uuid(4)}/Primary"
        }

    @Test
    fun `an album card built from another server's track draws the cover stored beside the track`() =
        runTest {
            val cover = write("cover.webp")
            files[SERVER_B] =
                listOf(image(uuid(5), DownloadFileType.IMAGE_PRIMARY, serverUrl(uuid(6), "Primary"), cover))

            val album = mapper.toAlbumCardOrNull(entity(track(), serverId = SERVER_B), mapper.artworkOf(SERVER_B))

            mapper.storedArtworkFile(album.shouldNotBeNull().primaryImageUrl.shouldNotBeNull()) shouldBe cover
        }

    @Test
    fun `a reference is answered from its own server's files only`() =
        runTest {
            val ours = write("b.webp")
            files[SERVER_A] =
                listOf(image(uuid(1), DownloadFileType.IMAGE_PRIMARY, serverUrl(uuid(1), "Primary"), write("a.webp")))
            files[SERVER_B] =
                listOf(image(uuid(1), DownloadFileType.IMAGE_PRIMARY, serverUrl(uuid(1), "Primary"), ours))
            val reference =
                mapper
                    .toDomainOrNull(entity(film(), serverId = SERVER_B), null, mapper.artworkOf(SERVER_B))
                    .shouldNotBeNull()
                    .primaryImageUrl
                    .shouldNotBeNull()

            mapper.storedArtworkFile(reference) shouldBe ours

            files[SERVER_B] = emptyList()
            mapper.storedArtworkFile(reference).shouldBeNull()
        }

    @Test
    fun `a missing copy of a series poster falls back to another copy still on disk`() =
        runTest {
            val present = write("present.webp")
            files[SERVER_B] =
                listOf(
                    image(uuid(2), DownloadFileType.IMAGE_SERIES_PRIMARY, serverUrl(uuid(4), "Primary"), present),
                    image(
                        uuid(7),
                        DownloadFileType.IMAGE_SERIES_PRIMARY,
                        serverUrl(uuid(4), "Primary"),
                        File(storage, "unmounted.webp"),
                    ),
                )

            mapper.storedArtworkFile("jellyboost-artwork://$SERVER_B/${uuid(4)}/Primary?tag=series") shouldBe present
        }

    @Test
    fun `an item's own file that left the disk falls back to a copy stored beside another download`() =
        runTest {
            val sibling = write("sibling.webp")
            files[SERVER_B] =
                listOf(
                    image(
                        uuid(6),
                        DownloadFileType.IMAGE_PRIMARY,
                        serverUrl(uuid(6), "Primary"),
                        File(storage, "gone.webp"),
                    ),
                    image(uuid(5), DownloadFileType.IMAGE_PRIMARY, serverUrl(uuid(6), "Primary"), sibling),
                )

            mapper.storedArtworkFile("jellyboost-artwork://$SERVER_B/${uuid(6)}/Primary?tag=cover") shouldBe sibling
        }

    @Test
    fun `a stored file that left the disk is not served, and a server url is not a reference`() =
        runTest {
            val gone = File(storage, "gone.webp")
            files[SERVER_B] =
                listOf(image(uuid(1), DownloadFileType.IMAGE_PRIMARY, serverUrl(uuid(1), "Primary"), gone))

            mapper.storedArtworkFile("jellyboost-artwork://$SERVER_B/${uuid(1)}/Primary?tag=p").shouldBeNull()
            mapper.storedArtworkFile(serverUrl(uuid(1), "Primary")).shouldBeNull()
            ItemEntityMapper.isStoredArtworkReference(serverUrl(uuid(1), "Primary")) shouldBe false
            ItemEntityMapper.isStoredArtworkReference("jellyboost-artwork://$SERVER_B/${uuid(1)}/Primary") shouldBe true
        }

    private fun film() =
        BaseItemDto(
            id = uuid(1),
            type = BaseItemKind.MOVIE,
            name = "Arrival",
            imageTags = mapOf(ImageType.PRIMARY to "p", ImageType.THUMB to "t", ImageType.LOGO to "l"),
            backdropImageTags = listOf("b"),
        )

    private fun episode() =
        BaseItemDto(
            id = uuid(2),
            type = BaseItemKind.EPISODE,
            name = "The Original",
            seriesId = uuid(4),
            seriesName = "Westworld",
            seasonId = uuid(3),
            imageTags = mapOf(ImageType.PRIMARY to "still"),
            seriesPrimaryImageTag = "series",
            parentBackdropItemId = uuid(4),
            parentBackdropImageTags = listOf("series-backdrop"),
        )

    private fun season() =
        BaseItemDto(
            id = uuid(3),
            type = BaseItemKind.SEASON,
            name = "Season 1",
            seriesId = uuid(4),
            imageTags = mapOf(ImageType.PRIMARY to "season"),
            seriesPrimaryImageTag = "series",
        )

    private fun track() =
        BaseItemDto(
            id = uuid(5),
            type = BaseItemKind.AUDIO,
            name = "Track",
            albumId = uuid(6),
            album = "Album",
            albumPrimaryImageTag = "cover",
        )

    private fun image(
        itemId: UUID,
        type: DownloadFileType,
        url: String,
        file: File,
    ) = DownloadFileEntity(
        itemId = itemId,
        serverId = SERVER_B,
        type = type,
        fileName = file.name,
        path = file.path,
        url = url,
        status = DownloadStatus.DOWNLOADED,
    )

    private fun write(name: String): File = File(storage, name).apply { writeText("bytes") }

    private companion object {
        fun serverUrl(
            itemId: UUID,
            kind: String,
            dashless: Boolean = false,
        ): String {
            val id = if (dashless) itemId.toString().replace("-", "") else itemId.toString()
            return "https://test-server/Items/$id/Images/$kind?tag=t&fillWidth=480"
        }
    }
}
