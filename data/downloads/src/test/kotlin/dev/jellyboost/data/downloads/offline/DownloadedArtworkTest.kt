package dev.jellyboost.data.downloads.offline

import dev.jellyboost.core.common.model.DownloadFileType
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.entities.DownloadFileEntity
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.data.cache.ItemEntityMapper
import dev.jellyboost.data.downloads.DownloadFixtures
import dev.jellyboost.data.downloads.DownloadFixtures.SERVER_A
import dev.jellyboost.data.downloads.DownloadFixtures.SERVER_B
import dev.jellyboost.data.downloads.DownloadFixtures.uuid
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.UUID

/**
 * A downloaded item's stored artwork standing in for its server URL. The ids: track `uuid(30)` on album
 * `uuid(40)`, episode `uuid(2)` of series `uuid(10)`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadedArtworkTest {
    private val downloadDao = mockk<DownloadDao>()
    private val session = MutableStateFlow<SessionState>(signedIn(SERVER_A))
    private val sessionRepository = mockk<SessionRepository> { every { sessionState } returns session }
    private val itemMapper = mockk<ItemEntityMapper>()

    private val provider =
        DownloadedMediaProvider(
            downloadDao = downloadDao,
            itemDao = mockk(),
            itemMapper = itemMapper,
            seekIndex = mockk(relaxed = true),
            sessionRepository = sessionRepository,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    @TempDir
    lateinit var storage: File

    @Test
    fun `a downloaded track's cover is served from its stored file`() =
        runTest {
            val cover = write("track-primary.webp")
            givenFiles(image(itemId = uuid(30), url = imageUrl(uuid(40)), path = cover.path))

            provider.artworkFile(imageUrl(uuid(30))) shouldBe cover
            coVerify {
                downloadDao.artworkFiles(
                    SERVER_A,
                    uuid(30),
                    DownloadFileType.IMAGE_PRIMARY,
                    listOf(DownloadFileType.IMAGE_PRIMARY, DownloadFileType.IMAGE_SERIES_PRIMARY),
                    "/Items/${uuid(30)}/Images/Primary",
                )
            }
        }

    @Test
    fun `an album's cover is served from the copy stored beside one of its tracks`() =
        runTest {
            val cover = write("album-primary.webp")
            givenFiles(image(itemId = uuid(30), url = imageUrl(uuid(40)), path = cover.path))

            provider.artworkFile(imageUrl(uuid(40), tag = "newer", width = 1200)) shouldBe cover
        }

    @Test
    fun `a series poster is served from the copy stored beside an episode`() =
        runTest {
            val poster = write("series-primary.webp")
            givenFiles(
                image(
                    itemId = uuid(2),
                    type = DownloadFileType.IMAGE_SERIES_PRIMARY,
                    url = imageUrl(uuid(10)),
                    path = poster.path,
                ),
            )

            provider.artworkFile(imageUrl(uuid(10))) shouldBe poster
        }

    @Test
    fun `an episode's own still is never answered with its series poster`() =
        runTest {
            val poster = write("series-primary.webp")
            givenFiles(
                image(
                    itemId = uuid(2),
                    type = DownloadFileType.IMAGE_SERIES_PRIMARY,
                    url = imageUrl(uuid(10)),
                    path = poster.path,
                ),
            )

            provider.artworkFile(imageUrl(uuid(2))).shouldBeNull()
        }

    @Test
    fun `the item's own file wins over another download's copy of the same address`() =
        runTest {
            val own = write("own.webp")
            val sibling = write("sibling.webp")
            givenFiles(
                image(id = 1, itemId = uuid(31), url = imageUrl(uuid(30)), path = sibling.path),
                image(id = 2, itemId = uuid(30), url = imageUrl(uuid(40)), path = own.path),
            )

            provider.artworkFile(imageUrl(uuid(30))) shouldBe own
        }

    @Test
    fun `a stored file that left the disk is not served`() =
        runTest {
            givenFiles(image(itemId = uuid(30), url = imageUrl(uuid(40)), path = File(storage, "gone.webp").path))

            provider.artworkFile(imageUrl(uuid(30))).shouldBeNull()
        }

    @Test
    fun `a stored file still being written is not served`() =
        runTest {
            val partial = write("partial.webp")
            givenFiles(
                image(itemId = uuid(30), url = imageUrl(uuid(40)), path = partial.path)
                    .copy(status = DownloadStatus.DOWNLOADING),
            )

            provider.artworkFile(imageUrl(uuid(30))).shouldBeNull()
        }

    @Test
    fun `a backdrop is served only from a stored backdrop`() =
        runTest {
            val backdrop = write("backdrop.webp")
            givenFiles(
                image(
                    itemId = uuid(1),
                    type = DownloadFileType.IMAGE_BACKDROP,
                    url = imageUrl(uuid(1), kind = "Backdrop"),
                    path = backdrop.path,
                ),
            )

            provider.artworkFile(imageUrl(uuid(1), kind = "Backdrop/0")) shouldBe backdrop
        }

    @Test
    fun `an address that only starts the same is not the same image`() =
        runTest {
            val cover = write("cover.webp")
            givenFiles(image(itemId = uuid(31), url = imageUrl(uuid(40), kind = "PrimaryAlt"), path = cover.path))

            provider.artworkFile(imageUrl(uuid(40))).shouldBeNull()
        }

    @Test
    fun `a url that names no item image is not looked up`() =
        runTest {
            provider.artworkFile("https://test-server/Users/${uuid(99)}/Images/Primary").shouldBeNull()
            provider.artworkFile("https://test-server/Items/not-an-id/Images/Primary").shouldBeNull()

            coVerify(exactly = 0) { downloadDao.artworkFiles(any(), any(), any(), any(), any()) }
        }

    @Test
    fun `a dash-less id in the url still names the item`() =
        runTest {
            val cover = write("cover.webp")
            givenFiles(image(itemId = uuid(30), url = imageUrl(uuid(40)), path = cover.path))
            val dashless = uuid(30).toString().replace("-", "")

            provider.artworkFile("https://test-server/Items/$dashless/Images/Primary?tag=t") shouldBe cover
            coVerify { downloadDao.artworkFiles(SERVER_A, uuid(30), any(), any(), any()) }
        }

    @Test
    fun `artwork answers for the active server only, and for nobody when signed out`() =
        runTest {
            val cover = write("cover.webp")
            givenFiles(image(itemId = uuid(30), url = imageUrl(uuid(40)), path = cover.path))
            session.value = signedIn(SERVER_B)
            coEvery { downloadDao.artworkFiles(SERVER_B, any(), any(), any(), any()) } returns emptyList()

            provider.artworkFile(imageUrl(uuid(30))).shouldBeNull()

            session.value = SessionState.LoggedOut
            provider.artworkFile(imageUrl(uuid(30))).shouldBeNull()
        }

    @Test
    fun `another server's stored reference is answered from that server's files, signed in or not`() =
        runTest {
            val cover = write("foreign.webp")
            val reference = "jellyboost-artwork://$SERVER_B/${uuid(30)}/Primary?tag=t"
            coEvery { itemMapper.storedArtworkFile(reference) } returns cover

            provider.artworkFile(reference) shouldBe cover
            session.value = SessionState.LoggedOut
            provider.artworkFile(reference) shouldBe cover

            coVerify(exactly = 0) { downloadDao.artworkFiles(any(), any(), any(), any(), any()) }
        }

    private fun givenFiles(vararg files: DownloadFileEntity) {
        coEvery { downloadDao.artworkFiles(SERVER_A, any(), any(), any(), any()) } returns files.toList()
    }

    private fun image(
        id: Long = 1,
        itemId: UUID,
        url: String,
        path: String,
        type: DownloadFileType = DownloadFileType.IMAGE_PRIMARY,
    ) = DownloadFixtures.file(
        id = id,
        itemId = itemId,
        type = type,
        fileName = File(path).name,
        url = url,
        status = DownloadStatus.DOWNLOADED,
        path = path,
    )

    private fun write(name: String): File = File(storage, name).apply { writeText("bytes") }

    private companion object {
        fun imageUrl(
            itemId: UUID,
            kind: String = "Primary",
            tag: String = "tag",
            width: Int = 480,
        ) = "https://test-server/Items/$itemId/Images/$kind?tag=$tag&fillWidth=$width"

        fun signedIn(serverId: UUID): SessionState =
            SessionState.LoggedIn(
                serverId = serverId,
                userId = uuid(99),
                userName = "casey",
                serverName = "test-server",
                serverVersion = "10.11.0",
            )
    }
}
