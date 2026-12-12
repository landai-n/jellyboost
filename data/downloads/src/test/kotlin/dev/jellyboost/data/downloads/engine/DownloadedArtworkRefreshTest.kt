package dev.jellyboost.data.downloads.engine

import dev.jellyboost.core.common.model.DownloadFileType
import dev.jellyboost.core.common.model.DownloadQuality
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.entities.DownloadFileEntity
import dev.jellyboost.core.database.entities.DownloadWithFiles
import dev.jellyboost.core.datastore.AppPreferences
import dev.jellyboost.core.network.session.SessionGate
import dev.jellyboost.data.downloads.DownloadFixtures
import dev.jellyboost.data.downloads.DownloadFixtures.IDENTITY_A
import dev.jellyboost.data.downloads.DownloadFixtures.IDENTITY_B
import dev.jellyboost.data.downloads.DownloadFixtures.SERVER_A
import dev.jellyboost.data.downloads.DownloadFixtures.download
import dev.jellyboost.data.downloads.DownloadFixtures.episode
import dev.jellyboost.data.downloads.DownloadFixtures.movie
import dev.jellyboost.data.downloads.DownloadFixtures.uuid
import dev.jellyboost.data.downloads.plan.DownloadFilePlanner
import dev.jellyboost.data.downloads.plan.DownloadUrlFactory
import dev.jellyboost.data.downloads.storage.DownloadStorage
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.ImageType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * A finished download's stored images follow the tag the server names today — a stock server's new
 * artwork, or a Jellyboost server's artwork in the signed-in account's language — and a failed fetch
 * never costs the image already stored.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadedArtworkRefreshTest {
    /** The downloads root of the volume in use. */
    @TempDir
    lateinit var root: File

    /** The item's directory under [root], as `FileDownloadStorage` lays it out for the fixture's download. */
    private val directory: File by lazy { File(root, "Arrival (2016)").apply { mkdirs() } }

    private val downloadDao = mockk<DownloadDao>(relaxUnitFun = true)
    private val storage = mockk<DownloadStorage>()
    private val downloader = mockk<FileDownloader>()
    private val preferences =
        mockk<AppPreferences> { every { downloadOverWifiOnly } returns flowOf(false) }
    private var meteredNow = false
    private var activeNow = IDENTITY_A
    private val sessionGate = mockk<SessionGate> { every { currentIdentity() } answers { activeNow } }

    private val inserted = mutableListOf<DownloadFileEntity>()
    private val updated = mutableListOf<DownloadFileEntity>()
    private val requested = mutableListOf<String>()

    private fun refresh() =
        DownloadedArtworkRefresh(
            downloadDao = downloadDao,
            planner = DownloadFilePlanner(TaggedUrls),
            storage = storage,
            downloader = downloader,
            preferences = preferences,
            metered = { meteredNow },
            sessionGate = sessionGate,
            transactionRunner = DownloadFixtures.directTransactionRunner,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    private fun given(
        files: List<DownloadFileEntity>,
        itemId: UUID = uuid(1),
        status: DownloadStatus = DownloadStatus.DOWNLOADED,
    ) {
        coEvery { downloadDao.getWithFiles(SERVER_A, itemId) } returns
            DownloadWithFiles(
                download = download(itemId = itemId, status = status, quality = DownloadQuality.ORIGINAL),
                files = files,
            )
        every { storage.rootPath } answers { root.absolutePath }
        every { storage.prepareItemDirectory(any()) } returns directory
        every { storage.resolve(any(), any()) } answers { File(directory, secondArg<String>()) }
        coEvery { downloadDao.insertFile(capture(inserted)) } returns NEW_FILE_ID
        coEvery { downloadDao.updateFile(capture(updated)) } just Runs
        coEvery { downloader.download(capture(requested), any(), any(), any(), any(), any()) } coAnswers {
            secondArg<File>().writeText(NEW_BYTES)
            NEW_BYTES.length.toLong()
        }
    }

    // ---- what counts as stale ----------------------------------------------------------------------

    @Test
    fun `a poster stored under the tag the server still names is left alone`() =
        runTest {
            given(files = listOf(primaryRow(tag = "primary-tag")))

            refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "primary-tag"))) shouldBe 0

            requested.shouldBeEmpty()
        }

    @Test
    fun `a poster whose tag changed is fetched again under the new tag and its row records it`() =
        runTest {
            val stored = primaryRow(tag = "tag-en")
            given(files = listOf(stored))

            refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "tag-fr"))) shouldBe 1

            requested.single() shouldContain "tag=tag-fr"
            val row = updated.single()
            row.id shouldBe stored.id
            row.url shouldContain "tag=tag-fr"
            row.status shouldBe DownloadStatus.DOWNLOADED
            row.bytesDownloaded shouldBe NEW_BYTES.length.toLong()
            File(row.path).readText() shouldBe NEW_BYTES
        }

    @Test
    fun `the base address moving between lan and remote is not new artwork`() =
        runTest {
            given(files = listOf(primaryRow(tag = "primary-tag", origin = "http://192.168.1.10:8096")))

            refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "primary-tag"))) shouldBe 0

            requested.shouldBeEmpty()
        }

    @Test
    fun `a series poster follows the episode's series tag`() =
        runTest {
            given(
                itemId = uuid(2),
                files =
                    listOf(
                        imageRow(DownloadFileType.IMAGE_PRIMARY, uuid(2), "primary-tag", itemId = uuid(2)),
                        imageRow(DownloadFileType.IMAGE_SERIES_PRIMARY, uuid(10), "series-old", itemId = uuid(2)),
                    ),
            )

            refresh().refresh(IDENTITY_A, listOf(episode(seriesPrimaryImageTag = "series-new"))) shouldBe 1

            requested.single() shouldContain "${uuid(10)}"
            requested.single() shouldContain "tag=series-new"
            updated.single().type shouldBe DownloadFileType.IMAGE_SERIES_PRIMARY
        }

    @Test
    fun `a backdrop the download never had is fetched and inserted`() =
        runTest {
            given(files = listOf(primaryRow(tag = "primary-tag")))

            val withBackdrop = movie(primaryTag = "primary-tag", backdropTag = "backdrop-tag")

            refresh().refresh(IDENTITY_A, listOf(withBackdrop)) shouldBe 1

            inserted.single().type shouldBe DownloadFileType.IMAGE_BACKDROP
            inserted.single().status shouldBe DownloadStatus.DOWNLOADED
            inserted.single().url shouldContain "tag=backdrop-tag"
        }

    @Test
    fun `nothing but artwork is ever fetched`() =
        runTest {
            given(files = emptyList())

            refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "primary-tag")))

            requested shouldContainExactly listOf(TaggedUrls.imageUrl(uuid(1), ImageType.PRIMARY, "primary-tag", 480))
        }

    // ---- failures keep what was there --------------------------------------------------------------

    @Test
    fun `a failed fetch keeps the stored image, its row and its old tag`() =
        runTest {
            val stored = primaryRow(tag = "tag-en")
            given(files = listOf(stored))
            coEvery { downloader.download(any(), any(), any(), any(), any(), any()) } coAnswers {
                secondArg<File>().writeText("half")
                throw IOException("connection reset")
            }

            refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "tag-fr"))) shouldBe 0

            File(stored.path).readText() shouldBe OLD_BYTES
            updated.shouldBeEmpty()
            directory.listFiles().orEmpty().map { it.name } shouldContainExactly listOf("primary.webp")
        }

    @Test
    fun `a download deleted during the fetch is not written back`() =
        runTest {
            val stored = primaryRow(tag = "tag-en")
            given(files = listOf(stored))
            coEvery { downloadDao.getWithFiles(SERVER_A, uuid(1)) } returnsMany
                listOf(
                    DownloadWithFiles(download(status = DownloadStatus.DOWNLOADED), listOf(stored)),
                    null,
                )

            refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "tag-fr"))) shouldBe 0

            updated.shouldBeEmpty()
            inserted.shouldBeEmpty()
            File(stored.path).readText() shouldBe OLD_BYTES
        }

    // ---- scope ------------------------------------------------------------------------------------

    @Test
    fun `a download still in the queue is the queue's`() =
        runTest {
            given(files = listOf(primaryRow(tag = "tag-en")), status = DownloadStatus.QUEUED)

            refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "tag-fr"))) shouldBe 0

            requested.shouldBeEmpty()
        }

    @Test
    fun `a session that moved during the fetch stores nothing`() =
        runTest {
            val stored = primaryRow(tag = "tag-en")
            given(files = listOf(stored))
            coEvery { downloader.download(any(), any(), any(), any(), any(), any()) } coAnswers {
                activeNow = IDENTITY_B
                secondArg<File>().writeText(NEW_BYTES)
                NEW_BYTES.length.toLong()
            }

            refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "tag-fr"))) shouldBe 0

            updated.shouldBeEmpty()
            File(stored.path).readText() shouldBe OLD_BYTES
        }

    @Test
    fun `a Wi-Fi-only user gets no refresh over a metered connection`() =
        runTest {
            every { preferences.downloadOverWifiOnly } returns flowOf(true)
            meteredNow = true
            given(files = listOf(primaryRow(tag = "tag-en")))

            refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "tag-fr"))) shouldBe 0

            coVerify(exactly = 0) { downloader.download(any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `a download on a volume that is not mounted is skipped, never fetched onto the fallback one`(
        @TempDir fallback: File,
    ) = runTest {
        // The chosen card is out: the active root has fallen back to another volume, where the item's
        // directory does not exist and its poster is "missing".
        val stored = primaryRow(tag = "tag-en").copy(path = File(root, "card/Arrival (2016)/primary.webp").path)
        given(files = listOf(stored))
        every { storage.rootPath } returns fallback.absolutePath

        refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "tag-fr"))) shouldBe 0

        requested.shouldBeEmpty()
        updated.shouldBeEmpty()
        inserted.shouldBeEmpty()
        fallback.listFiles().orEmpty().shouldBeEmpty()
    }

    @Test
    fun `no volume at all is a pass skipped, not artwork lost`() =
        runTest {
            given(files = listOf(primaryRow(tag = "tag-en")))
            every { storage.rootPath } returns null

            refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "tag-fr"))) shouldBe 0

            requested.shouldBeEmpty()
        }

    @Test
    fun `an image stored outside the item's directory is never re-pointed there`(
        @TempDir elsewhere: File,
    ) = runTest {
        val stored =
            primaryRow(tag = "tag-en").let {
                it.copy(path = File(elsewhere, "primary.webp").apply { writeText(OLD_BYTES) }.absolutePath)
            }
        given(files = listOf(stored))

        refresh().refresh(IDENTITY_A, listOf(movie(primaryTag = "tag-fr"))) shouldBe 0

        updated.shouldBeEmpty()
        File(stored.path).readText() shouldBe OLD_BYTES
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private fun primaryRow(
        tag: String,
        origin: String = TaggedUrls.ORIGIN,
    ) = imageRow(DownloadFileType.IMAGE_PRIMARY, uuid(1), tag, origin = origin)

    private fun imageRow(
        type: DownloadFileType,
        addressedId: UUID,
        tag: String,
        itemId: UUID = uuid(1),
        origin: String = TaggedUrls.ORIGIN,
    ): DownloadFileEntity {
        val fileName =
            when (type) {
                DownloadFileType.IMAGE_BACKDROP -> "backdrop.webp"
                DownloadFileType.IMAGE_SERIES_PRIMARY -> "series-primary.webp"
                else -> "primary.webp"
            }
        val path = File(directory, fileName).apply { writeText(OLD_BYTES) }.absolutePath
        val imageType = if (type == DownloadFileType.IMAGE_BACKDROP) ImageType.BACKDROP else ImageType.PRIMARY
        return DownloadFixtures.file(
            id = type.ordinal.toLong() + 1,
            itemId = itemId,
            type = type,
            fileName = fileName,
            url = TaggedUrls.imageUrl(addressedId, imageType, tag, 480).replace(TaggedUrls.ORIGIN, origin),
            status = DownloadStatus.DOWNLOADED,
            path = path,
        )
    }

    private companion object {
        const val NEW_FILE_ID = 40L
        const val OLD_BYTES = "old artwork"
        const val NEW_BYTES = "new artwork"
    }
}

/** The SDK's image route shape, tag and all; every other file is out of this class's reach. */
private object TaggedUrls : DownloadUrlFactory {
    const val ORIGIN = "https://test-server"

    override fun mediaUrl(itemId: UUID) = "download://$itemId"

    override fun videoStreamUrl(
        itemId: UUID,
        mediaSourceId: String?,
    ) = "stream://$itemId"

    override fun staticAudioUrl(
        itemId: UUID,
        mediaSourceId: String?,
    ) = "audio-static://$itemId"

    override fun transcodedVideoUrl(
        itemId: UUID,
        mediaSourceId: String?,
        quality: DownloadQuality,
        audioStreamIndex: Int?,
    ) = "transcode://$itemId"

    override fun imageUrl(
        itemId: UUID,
        imageType: ImageType,
        tag: String,
        fillWidth: Int,
    ) = "$ORIGIN/Items/$itemId/Images/${imageType.name}?tag=$tag&format=Webp&fillWidth=$fillWidth"

    override fun subtitleUrl(
        itemId: UUID,
        mediaSourceId: String,
        streamIndex: Int,
        format: String,
    ) = "subtitle://$itemId/$streamIndex.$format"

    override fun trickplayTileUrl(
        itemId: UUID,
        width: Int,
        tileIndex: Int,
    ) = "trickplay://$itemId/$tileIndex"

    override fun audioStreamUrl(
        itemId: UUID,
        mediaSourceId: String?,
        streamIndex: Int,
    ) = "audio://$itemId/$streamIndex"

    override fun attachmentUrl(
        itemId: UUID,
        mediaSourceId: String,
        index: Int,
    ) = "attachment://$itemId/$index"
}
