package dev.jellyboost.data.downloads.engine

import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.entities.DownloadEntity
import dev.jellyboost.core.database.entities.DownloadWithFiles
import dev.jellyboost.core.database.entities.ItemEntity
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.network.session.SessionGate
import dev.jellyboost.data.cache.ItemEntityMapper
import dev.jellyboost.data.downloads.DownloadFixtures
import dev.jellyboost.data.downloads.DownloadFixtures.IDENTITY_A
import dev.jellyboost.data.downloads.DownloadFixtures.IDENTITY_B
import dev.jellyboost.data.downloads.DownloadFixtures.NOW
import dev.jellyboost.data.downloads.DownloadFixtures.SERVER_A
import dev.jellyboost.data.downloads.DownloadFixtures.SERVER_B
import dev.jellyboost.data.downloads.DownloadFixtures.download
import dev.jellyboost.data.downloads.DownloadFixtures.movie
import dev.jellyboost.data.downloads.DownloadFixtures.uuid
import dev.jellyboost.data.downloads.plan.DownloadFilePlanner
import dev.jellyboost.data.downloads.plan.DownloadUrlFactory
import dev.jellyboost.data.downloads.storage.DownloadStorage
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.ZoneOffset

/**
 * One drain runs under one identity. Another server's rows are held — never claimed, failed or
 * counted — because their URLs cannot be built against the signed-in server's client, and a session
 * that moves mid-drain hands the item back instead of sending one server's request to another.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadQueueServerScopeTest {
    private val downloadDao = mockk<DownloadDao>(relaxUnitFun = true)
    private val itemDao = mockk<ItemDao>()
    private val itemMapper = mockk<ItemEntityMapper>()
    private val storage = mockk<DownloadStorage>()
    private val downloader = mockk<FileDownloader>()
    private val seeder = mockk<SiblingSeeder>(relaxUnitFun = true)
    private val sweeper = mockk<OrphanSweeper>()
    private val urls = mockk<DownloadUrlFactory>(relaxed = true)
    private val sessionGate = mockk<SessionGate>()
    private val clock = Clock.fixed(NOW, ZoneOffset.UTC)
    private val listener = RecordingListener()

    private var nextFileId = 1L

    @BeforeEach
    fun setUp() {
        every { storage.prepareItemDirectory(any()) } returns File("/tmp/downloads")
        every { storage.resolve(any(), any()) } answers { File("/tmp/downloads/${secondArg<String>()}") }
        coEvery { downloadDao.insertFile(any()) } answers { nextFileId++ }
        coEvery { downloadDao.get(any(), any()) } returns download()
        coEvery { itemDao.getItem(any(), any()) } returns ITEM_ENTITY
        every { itemMapper.toDtoOrNull(any()) } returns movie()
        every { urls.mediaUrl(any()) } returns "https://server/download"
        every { urls.imageUrl(any(), any(), any(), any()) } returns "https://server/image"
        coEvery { downloader.download(any(), any(), any(), any(), any(), any()) } returns 100L
        coEvery { sessionGate.activeIdentity() } returns IDENTITY_A
        every { sessionGate.currentIdentity() } returns IDENTITY_A
        coEvery { downloadDao.markDownloadingIfRunnable(any(), any(), any()) } returns 1
        coEvery { seeder.seedFor(any(), any(), any(), any(), any(), any()) } returns null
        coEvery { sweeper.sweep() } returns 0L
    }

    @Test
    fun `a cold start restores the session before the queue needs a URL`() =
        runTest {
            // WorkManager restarts this worker the moment the process comes up, before anything in the
            // UI has restored anything.
            queueWith(download())

            queue().drain(listener)

            coVerify(exactly = 1) { sessionGate.activeIdentity() }
        }

    @Test
    fun `no session parks the queue instead of failing the item`() =
        runTest {
            // Without the park the item goes ERROR with the SDK's own "Required value baseUrl is null"
            // text, and the user has to press Retry on a download that was never broken.
            coEvery { sessionGate.activeIdentity() } returns null
            queueWith(download())

            queue().drain(listener) shouldBe DrainOutcome.NO_SESSION

            coVerify(exactly = 0) { downloadDao.setStatus(any(), any(), DownloadStatus.ERROR, any(), any()) }
            coVerify(exactly = 0) { downloadDao.nextRunnable(any()) }
            coVerify(exactly = 0) { downloader.download(any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `a parked queue still puts interrupted rows back to Waiting`() =
        runTest {
            // Otherwise a row left DOWNLOADING by the killed process would render as a transfer that no
            // process is performing until a session appears.
            coEvery { sessionGate.activeIdentity() } returns null
            queueWith(download())

            queue().drain(listener)

            coVerify(exactly = 1) { downloadDao.requeueInterrupted(NOW) }
            listener.idleCount shouldBe 1
        }

    @Test
    fun `only the signed-in server's rows are claimed and fetched`() =
        runTest {
            // Server B has a row of the same item waiting. Its URLs could not be built against A's
            // client, so it is held: never asked for, claimed, failed, counted or moved.
            queueWith(download())
            coEvery { downloadDao.nextRunnable(SERVER_B) } returns withFiles(download(serverId = SERVER_B))

            queue().drain(listener) shouldBe DrainOutcome.COMPLETED

            coVerify(exactly = 1) { downloadDao.markDownloadingIfRunnable(SERVER_A, uuid(1), NOW) }
            coVerify(exactly = 0) { downloadDao.nextRunnable(SERVER_B) }
            coVerify(exactly = 0) { downloadDao.markDownloadingIfRunnable(SERVER_B, any(), any()) }
            coVerify(exactly = 0) { downloadDao.setStatus(SERVER_B, any(), any(), any(), any()) }
            coVerify(exactly = 0) { downloadDao.requeueForRetry(SERVER_B, any(), any(), any()) }
            coVerify(exactly = 0) { downloadDao.setQueuePosition(SERVER_B, any(), any(), any()) }
            coVerify(exactly = 0) { downloadDao.updateProgress(SERVER_B, any(), any(), any(), any(), any()) }
        }

    @Test
    fun `signed in to the other server, its own row is the one that runs`() =
        runTest {
            coEvery { sessionGate.activeIdentity() } returns IDENTITY_B
            every { sessionGate.currentIdentity() } returns IDENTITY_B
            val onB = download(serverId = SERVER_B)
            coEvery { downloadDao.nextRunnable(SERVER_B) } returnsMany listOf(withFiles(onB), null)
            coEvery { downloadDao.get(SERVER_B, uuid(1)) } returns onB

            queue().drain(listener) shouldBe DrainOutcome.COMPLETED

            coVerify(exactly = 0) { downloadDao.nextRunnable(SERVER_A) }
            coVerify { itemDao.getItem(SERVER_B, uuid(1)) }
            coVerify { downloadDao.markDownloadingIfRunnable(SERVER_B, uuid(1), NOW) }
            coVerify { downloadDao.setStatus(SERVER_B, uuid(1), DownloadStatus.DOWNLOADED, NOW, null) }
        }

    @Test
    fun `a session that moves before the claim leaves the row exactly as it was`() =
        runTest {
            queueWith(download())
            every { sessionGate.currentIdentity() } returns IDENTITY_B

            queue().drain(listener) shouldBe DrainOutcome.NO_SESSION

            coVerify(exactly = 0) { downloadDao.markDownloadingIfRunnable(any(), any(), any()) }
            coVerify(exactly = 0) { downloader.download(any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `a session that moves mid-transfer stops the item and hands it back without spending an attempt`() =
        runTest {
            // The poster is fetched under A; by the time the media file's URL would be built the client
            // points at B, and B's server must never receive A's request.
            queueWith(download(attemptCount = 1))
            var current = IDENTITY_A
            every { sessionGate.currentIdentity() } answers { current }
            coEvery { downloader.download(any(), any(), any(), any(), any(), any()) } answers {
                current = IDENTITY_B
                100L
            }

            queue().drain(listener) shouldBe DrainOutcome.NO_SESSION

            coVerify(exactly = 1) { downloader.download(any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) { downloadDao.requeueIfDownloading(SERVER_A, uuid(1), NOW) }
            coVerify(exactly = 0) { downloadDao.requeueForRetry(any(), any(), any(), any()) }
            coVerify(exactly = 0) { downloadDao.setStatus(any(), any(), DownloadStatus.ERROR, any(), any()) }
            coVerify(exactly = 0) { downloadDao.setStatus(any(), any(), DownloadStatus.DOWNLOADED, any(), any()) }
        }

    @Test
    fun `a request that fails because the session moved under it parks the item rather than failing it`() =
        runTest {
            queueWith(download())
            var current = IDENTITY_A
            every { sessionGate.currentIdentity() } answers { current }
            coEvery { downloader.download(any(), any(), any(), any(), any(), any()) } answers {
                current = IDENTITY_B
                throw IOException("401")
            }

            queue().drain(listener) shouldBe DrainOutcome.NO_SESSION

            coVerify(exactly = 1) { downloadDao.requeueIfDownloading(SERVER_A, uuid(1), NOW) }
            coVerify(exactly = 0) { downloadDao.requeueForRetry(any(), any(), any(), any()) }
            coVerify(exactly = 0) { downloadDao.setStatus(any(), any(), DownloadStatus.ERROR, any(), any()) }
        }

    @Test
    fun `a parked drain takes no further row`() =
        runTest {
            val first = download(itemId = uuid(1))
            val second = download(itemId = uuid(2), queuePosition = 1)
            coEvery { downloadDao.nextRunnable(SERVER_A) } returnsMany
                listOf(withFiles(first), withFiles(second), null)
            every { sessionGate.currentIdentity() } returns IDENTITY_B

            queue().drain(listener)

            coVerify(exactly = 1) { downloadDao.nextRunnable(SERVER_A) }
        }

    private fun queue() =
        DownloadQueue(
            downloadDao = downloadDao,
            itemDao = itemDao,
            itemMapper = itemMapper,
            planner = DownloadFilePlanner(urls),
            storage = storage,
            downloader = downloader,
            extractor = mockk(relaxed = true),
            seeder = seeder,
            sweeper = sweeper,
            sessionGate = sessionGate,
            transactionRunner = DownloadFixtures.directTransactionRunner,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    private fun queueWith(vararg downloads: DownloadEntity) {
        val queued = downloads.map(::withFiles)
        coEvery { downloadDao.nextRunnable(SERVER_A) } returnsMany (queued + null)
    }

    private fun withFiles(download: DownloadEntity) = DownloadWithFiles(download = download, files = emptyList())

    private companion object {
        val ITEM_ENTITY =
            ItemEntity(
                id = uuid(1),
                serverId = SERVER_A,
                name = "Arrival",
                sortName = "Arrival",
                type = ItemType.MOVIE,
                source = ItemSource.DOWNLOAD,
                cachedAt = NOW,
                dto = "{}",
            )
    }
}
