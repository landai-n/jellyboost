package dev.jellyboost.data.downloads

import android.database.sqlite.SQLiteException
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.database.TransactionRunner
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.entities.ItemCacheKey
import dev.jellyboost.core.database.entities.ItemEntity
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.session.SessionGate
import dev.jellyboost.data.cache.ItemEntityMapper
import dev.jellyboost.data.downloads.DownloadFixtures.IDENTITY_A
import dev.jellyboost.data.downloads.DownloadFixtures.IDENTITY_B
import dev.jellyboost.data.downloads.DownloadFixtures.NOW
import dev.jellyboost.data.downloads.DownloadFixtures.SERVER_A
import dev.jellyboost.data.downloads.DownloadFixtures.SERVER_B
import dev.jellyboost.data.downloads.DownloadFixtures.album
import dev.jellyboost.data.downloads.DownloadFixtures.artist
import dev.jellyboost.data.downloads.DownloadFixtures.download
import dev.jellyboost.data.downloads.DownloadFixtures.episode
import dev.jellyboost.data.downloads.DownloadFixtures.movie
import dev.jellyboost.data.downloads.DownloadFixtures.season
import dev.jellyboost.data.downloads.DownloadFixtures.series
import dev.jellyboost.data.downloads.DownloadFixtures.track
import dev.jellyboost.data.downloads.DownloadFixtures.uuid
import dev.jellyboost.data.downloads.engine.DownloadedArtworkRefresh
import dev.jellyboost.data.downloads.engine.SubtitleSidecarTopUp
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.BaseItemDto
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * The class is an **ongoing** sync — a download's metadata is written once at enqueue and would
 * otherwise never track the server's copy again — and its first pass on a device that upgraded across
 * the lean-write bug also heals a table of gutted rows. Both readings want the same two things pinned:
 * that it fires at the moments nothing else would, and that what it writes is what `DownloadEnqueuer`
 * writes for a fresh download **except** `cachedAt`, which a bulk pass must leave alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass")
class DownloadedMetadataRefresherTest {
    private val state = MutableStateFlow(ConnectionState.ONLINE)
    private val connectionState =
        mockk<ConnectionStateProvider> {
            every { this@mockk.state } returns this@DownloadedMetadataRefresherTest.state
        }
    private val sessionGate = mockk<SessionGate>()
    private val session = MutableStateFlow<SessionState>(loggedIn(IDENTITY_A))
    private val sessionRepository =
        mockk<SessionRepository> {
            every { sessionState } returns this@DownloadedMetadataRefresherTest.session
        }
    private val api = mockk<DownloadApi>()
    private val downloadDao = mockk<DownloadDao>()
    private val itemDao = mockk<ItemDao>(relaxUnitFun = true)
    private val mapper = mockk<ItemEntityMapper>()
    private val sidecars = mockk<SubtitleSidecarTopUp>()
    private val artwork = mockk<DownloadedArtworkRefresh>()
    private val clock = Clock.fixed(REFRESHED_AT, ZoneOffset.UTC)

    private val upserted = slot<List<ItemEntity>>()

    @BeforeEach
    fun setUp() {
        coEvery { sessionGate.activeIdentity() } returns IDENTITY_A
        every { sessionGate.currentIdentity() } returns IDENTITY_A
        givenDownloadedIds(emptyList())
        coEvery { itemDao.getCacheKeys(any(), any()) } returns emptyList()
        coEvery { itemDao.upsert(capture(upserted)) } just Runs
        coEvery { downloadDao.backfillGrouping(any(), any(), any(), any(), any(), any(), any()) } just Runs
        coEvery { downloadDao.backfillArtist(any(), any(), any()) } just Runs
        coEvery { sidecars.topUp(any(), any()) } returns 0
        coEvery { artwork.refresh(any(), any()) } returns 0
        // `toEntity` is overloaded (items and library views), so the argument types are explicit.
        every { mapper.toEntity(any<BaseItemDto>(), any<UUID>(), any<ItemSource>(), any<Instant>()) } answers {
            entity(firstArg(), thirdArg(), arg(3), serverId = secondArg())
        }
    }

    // ---- when it fires ---------------------------------------------------------------------------

    @Test
    fun `an app start while online refreshes the downloaded items`() =
        runTest {
            givenDownloads(uuid(1))

            refresher().start()
            runCurrent()

            // The state flow replays its current value, so the first collection *is* the app-start
            // check.
            coVerify(exactly = 1) { api.getFullItems(listOf(uuid(1))) }
        }

    @Test
    fun `coming back online refreshes the downloaded items`() =
        runTest {
            givenDownloads(uuid(1))
            state.value = ConnectionState.OFFLINE_NO_NETWORK

            refresher().start()
            runCurrent()
            state.value = ConnectionState.ONLINE
            runCurrent()

            coVerify(exactly = 1) { api.getFullItems(listOf(uuid(1))) }
        }

    @Test
    fun `starting offline touches the server not at all`() =
        runTest {
            givenDownloads(uuid(1))
            state.value = ConnectionState.OFFLINE_SERVER_UNREACHABLE

            refresher().start()
            runCurrent()

            coVerify(exactly = 0) { api.getFullItems(any()) }
        }

    @Test
    fun `swapping between two offline reasons refreshes nothing`() =
        runTest {
            givenDownloads(uuid(1))
            state.value = ConnectionState.OFFLINE_NO_NETWORK

            refresher().start()
            runCurrent()
            state.value = ConnectionState.OFFLINE_FORCED
            runCurrent()

            coVerify(exactly = 0) { api.getFullItems(any()) }
        }

    @Test
    fun `one online stretch is refreshed once, however many times it is asked`() =
        runTest {
            givenDownloads(uuid(1))
            val refresher = refresher()

            refresher.start()
            runCurrent()
            refresher.refresh()
            refresher.refresh()

            coVerify(exactly = 1) { api.getFullItems(any()) }
        }

    @Test
    fun `losing the connection re-arms the refresh for the next online stretch`() =
        runTest {
            givenDownloads(uuid(1))
            val refresher = refresher()

            refresher.start()
            runCurrent()
            state.value = ConnectionState.OFFLINE_NO_NETWORK
            runCurrent()
            state.value = ConnectionState.ONLINE
            runCurrent()

            // The only way a pass that failed while the server was half-reachable gets a second chance.
            coVerify(exactly = 2) { api.getFullItems(listOf(uuid(1))) }
        }

    @Test
    fun `nothing downloaded means nothing is asked of the server`() =
        runTest {
            refresher().start()
            runCurrent()

            coVerify(exactly = 0) { api.getFullItems(any()) }
            coVerify(exactly = 0) { itemDao.upsert(any()) }
            // Not even a session restore: an empty downloads table has nothing to sync.
            coVerify(exactly = 0) { sessionGate.activeIdentity() }
        }

    @Test
    fun `switching account while online refreshes the new server's downloads without waiting for a reconnect`() =
        runTest {
            givenDownloads(uuid(1))
            val refresher = refresher()

            refresher.start()
            runCurrent()
            coEvery { sessionGate.activeIdentity() } returns IDENTITY_B
            every { sessionGate.currentIdentity() } returns IDENTITY_B
            coEvery { downloadDao.itemIds(SERVER_B) } returns listOf(uuid(1))
            session.value = loggedIn(IDENTITY_B)
            runCurrent()

            coVerify(exactly = 2) { api.getFullItems(listOf(uuid(1))) }
        }

    @Test
    fun `the first account of the run is not a switch and costs no second pass`() =
        runTest {
            givenDownloads(uuid(1))
            session.value = SessionState.Unknown

            refresher().start()
            runCurrent()
            session.value = loggedIn(IDENTITY_A)
            runCurrent()

            coVerify(exactly = 1) { api.getFullItems(any()) }
        }

    @Test
    fun `a switch made offline waits for the connection`() =
        runTest {
            givenDownloads(uuid(1))
            state.value = ConnectionState.OFFLINE_NO_NETWORK

            refresher().start()
            runCurrent()
            session.value = loggedIn(IDENTITY_B)
            runCurrent()

            coVerify(exactly = 0) { api.getFullItems(any()) }
        }

    // ---- what it writes --------------------------------------------------------------------------

    @Test
    fun `the refreshed items are written as downloads, never as browse cache`() =
        runTest {
            givenDownloads(uuid(1))

            refresher().refresh()

            // A BROWSE_CACHE row is evictable, and evicting it would orphan the files on disk.
            upserted.captured.map { it.source }.distinct() shouldContainExactlyInAnyOrder
                listOf(ItemSource.DOWNLOAD)
        }

    @Test
    fun `a downloaded episode has its series and season refreshed too`() =
        runTest {
            givenDownloadedIds(listOf(uuid(2)))
            coEvery { api.getFullItems(listOf(uuid(2))) } returns AppResult.Success(listOf(episode()))
            coEvery { api.getFullItems(listOf(uuid(10), uuid(11))) } returns
                AppResult.Success(listOf(series(), season()))

            refresher().refresh()

            // The same bug gutted the parents, and they are what the offline walk-up-to-the-show reads.
            upserted.captured.map { it.id } shouldContainExactlyInAnyOrder listOf(uuid(2), uuid(10), uuid(11))
        }

    @Test
    fun `a download deleted during the pass gets no item row back, nor the parents only it needed`() =
        runTest {
            val movie = uuid(1)
            val episode = uuid(2)
            // The first read lists both; by the time the answers are stored, the episode has been deleted.
            every { downloadDao.observeServerCount() } returns flowOf(1)
            coEvery { downloadDao.itemIds(SERVER_A) } returnsMany listOf(listOf(movie, episode), listOf(movie))
            coEvery { api.getFullItems(listOf(movie, episode)) } returns
                AppResult.Success(listOf(movie(id = movie), episode()))
            coEvery { api.getFullItems(listOf(uuid(10), uuid(11))) } returns
                AppResult.Success(listOf(series(), season()))

            refresher().refresh()

            // Written back, the episode and its show would be `DOWNLOAD` rows with no download behind them.
            upserted.captured.map { it.id } shouldContainExactlyInAnyOrder listOf(movie)
        }

    @Test
    fun `the download rows are re-read in the same transaction as the write`() =
        runTest {
            givenDownloads(uuid(1))
            val transactions = DownloadFixtures.RecordingTransactionRunner()
            var insideAtReRead = false
            var insideAtWrite = false
            coEvery { downloadDao.itemIds(SERVER_A) } coAnswers {
                insideAtReRead = transactions.isOpen
                listOf(uuid(1))
            }
            coEvery { itemDao.upsert(any()) } coAnswers { insideAtWrite = transactions.isOpen }

            refresher(transactions).refresh()

            insideAtReRead shouldBe true
            insideAtWrite shouldBe true
            transactions.count shouldBe 1
        }

    @Test
    fun `a downloaded track has its album and artist refreshed too`() =
        runTest {
            givenDownloadedIds(listOf(uuid(30)))
            coEvery { api.getFullItems(listOf(uuid(30))) } returns AppResult.Success(listOf(track()))
            coEvery { api.getFullItems(listOf(uuid(40), uuid(50))) } returns
                AppResult.Success(listOf(album(), artist()))

            refresher().refresh()

            // An album and an artist are pure metadata with no file of their own, so nothing but this
            // pass ever brings a re-tagged album or a renamed artist up to date on the device.
            upserted.captured.map { it.id } shouldContainExactlyInAnyOrder listOf(uuid(30), uuid(40), uuid(50))
        }

    @Test
    fun `a downloaded track's featured artist is refreshed beside its album artist`() =
        runTest {
            givenDownloadedIds(listOf(uuid(30)))
            coEvery { api.getFullItems(listOf(uuid(30))) } returns
                AppResult.Success(listOf(track(artistItemIds = listOf(uuid(50), uuid(51)))))
            coEvery { api.getFullItems(listOf(uuid(40), uuid(50), uuid(51))) } returns
                AppResult.Success(listOf(album(), artist(), artist(id = uuid(51), name = "Artist B")))

            refresher().refresh()

            upserted.captured.map { it.id } shouldContainExactlyInAnyOrder
                listOf(uuid(30), uuid(40), uuid(50), uuid(51))
        }

    @Test
    fun `a parent that is itself downloaded is not fetched twice`() =
        runTest {
            givenDownloadedIds(listOf(uuid(2), uuid(11)))
            coEvery { api.getFullItems(listOf(uuid(2), uuid(11))) } returns
                AppResult.Success(listOf(episode(), season()))
            coEvery { api.getFullItems(listOf(uuid(10))) } returns AppResult.Success(listOf(series()))

            refresher().refresh()

            coVerify(exactly = 1) { api.getFullItems(listOf(uuid(10))) }
            upserted.captured.map { it.id } shouldContainExactlyInAnyOrder listOf(uuid(2), uuid(10), uuid(11))
        }

    @Test
    fun `an existing row keeps the timestamp it was downloaded at`() =
        runTest {
            givenDownloads(uuid(1))
            coEvery { itemDao.getCacheKeys(SERVER_A, listOf(uuid(1))) } returns
                listOf(ItemCacheKey(uuid(1), ItemSource.DOWNLOAD, DOWNLOADED_AT))

            refresher().refresh()

            // `cachedAt` orders the offline "recently downloaded" rows, so stamping `now` onto every
            // download at once would reshuffle the offline home into refresh order.
            upserted.captured.single().cachedAt shouldBe DOWNLOADED_AT
        }

    @Test
    fun `an existing row still records that this pass replaced its blob`() =
        runTest {
            givenDownloads(uuid(1))
            coEvery { itemDao.getCacheKeys(SERVER_A, listOf(uuid(1))) } returns
                listOf(ItemCacheKey(uuid(1), ItemSource.DOWNLOAD, DOWNLOADED_AT))

            refresher().refresh()

            // The other half of the case above: the preserved `cachedAt` is exactly why a memo cannot
            // key on it, and `revisedAt` is what tells an open Downloads screen the blob it decoded
            // is gone. Both must hold at once, on the same row.
            upserted.captured.single().revisedAt shouldBe REFRESHED_AT
        }

    @Test
    fun `a row this pass creates is stamped with the current time`() =
        runTest {
            givenDownloadedIds(listOf(uuid(2)))
            coEvery { api.getFullItems(listOf(uuid(2))) } returns AppResult.Success(listOf(episode()))
            coEvery { api.getFullItems(listOf(uuid(10), uuid(11))) } returns
                AppResult.Success(listOf(series(), season()))
            coEvery { itemDao.getCacheKeys(any(), any()) } returns
                listOf(ItemCacheKey(uuid(2), ItemSource.DOWNLOAD, DOWNLOADED_AT))

            refresher().refresh()

            // The episode was already cached; its series and season had never been written at all.
            upserted.captured.associate { it.id to it.cachedAt } shouldBe
                mapOf(uuid(2) to DOWNLOADED_AT, uuid(10) to REFRESHED_AT, uuid(11) to REFRESHED_AT)
        }

    @Test
    fun `more items than one request can carry are fetched in batches`() =
        runTest {
            val ids = (1..120).map { uuid(it) }
            givenDownloadedIds(ids)
            coEvery { api.getFullItems(any()) } answers {
                AppResult.Success(firstArg<List<UUID>>().map { movie(id = it) })
            }

            refresher().refresh()

            coVerify(exactly = 1) { api.getFullItems(ids.subList(0, 50)) }
            coVerify(exactly = 1) { api.getFullItems(ids.subList(50, 100)) }
            coVerify(exactly = 1) { api.getFullItems(ids.subList(100, 120)) }
            upserted.captured.size shouldBe 120
        }

    // ---- the grouping backfill -------------------------------------------------------------------

    @Test
    fun `a legacy track row has its album moved out of the series column`() =
        runTest {
            givenDownloadedIds(listOf(uuid(30)))
            coEvery { api.getFullItems(listOf(uuid(30))) } returns AppResult.Success(listOf(track()))
            coEvery { api.getFullItems(listOf(uuid(40), uuid(50))) } returns
                AppResult.Success(listOf(album(), artist()))

            refresher().refresh()

            // Without this write the row stays a downloaded album that reads as a downloaded show.
            coVerify {
                downloadDao.backfillGrouping(
                    SERVER_A,
                    uuid(30),
                    ItemType.AUDIO,
                    null,
                    "Rumours",
                    "Fleetwood Mac",
                    uuid(40),
                )
            }
        }

    @Test
    fun `a track stamped before the artist column existed still gets its artist`() =
        runTest {
            givenDownloadedIds(listOf(uuid(30)))
            coEvery { api.getFullItems(listOf(uuid(30))) } returns AppResult.Success(listOf(track()))
            coEvery { api.getFullItems(listOf(uuid(40), uuid(50))) } returns
                AppResult.Success(listOf(album(), artist()))

            refresher().refresh()

            // Such a row has an `itemType`, so the grouping statement's own guard skips it entirely and
            // only the `artistName IS NULL` one can reach it.
            coVerify { downloadDao.backfillArtist(SERVER_A, uuid(30), "Fleetwood Mac") }
        }

    @Test
    fun `a track that names no artist at all writes no artist rather than a blank one`() =
        runTest {
            givenDownloadedIds(listOf(uuid(30)))
            coEvery { api.getFullItems(listOf(uuid(30))) } returns
                AppResult.Success(listOf(track(albumArtist = "   ", albumArtistId = null)))
            coEvery { api.getFullItems(listOf(uuid(40))) } returns AppResult.Success(listOf(album()))

            refresher().refresh()

            coVerify { downloadDao.backfillArtist(SERVER_A, uuid(30), null) }
        }

    @Test
    fun `a blank album artist falls through to the artists here too, or the credit never lands`() =
        runTest {
            // The sibling of `DownloadEnqueuer.toDownloadRow`'s own per-operand test: writing null
            // here is permanent, since `backfillArtist`'s `artistName IS NULL` guard re-derives the
            // same null on every later pass.
            givenDownloadedIds(listOf(uuid(30)))
            coEvery { api.getFullItems(listOf(uuid(30))) } returns
                AppResult.Success(
                    listOf(track(albumArtist = "   ", albumArtistId = null, artists = listOf("Fleetwood Mac"))),
                )
            coEvery { api.getFullItems(listOf(uuid(40))) } returns AppResult.Success(listOf(album()))

            refresher().refresh()

            coVerify { downloadDao.backfillArtist(SERVER_A, uuid(30), "Fleetwood Mac") }
        }

    @Test
    fun `a legacy episode row is stamped with its kind and its show's id`() =
        runTest {
            givenDownloadedIds(listOf(uuid(2)))
            coEvery { api.getFullItems(listOf(uuid(2))) } returns AppResult.Success(listOf(episode()))
            coEvery { api.getFullItems(listOf(uuid(10), uuid(11))) } returns
                AppResult.Success(listOf(series(), season()))

            refresher().refresh()

            coVerify {
                downloadDao.backfillGrouping(SERVER_A, uuid(2), ItemType.EPISODE, "Westworld", null, null, uuid(10))
            }
        }

    @Test
    fun `a parent with no download row of its own is not stamped`() =
        runTest {
            givenDownloadedIds(listOf(uuid(2)))
            coEvery { api.getFullItems(listOf(uuid(2))) } returns AppResult.Success(listOf(episode()))
            coEvery { api.getFullItems(listOf(uuid(10), uuid(11))) } returns
                AppResult.Success(listOf(series(), season()))

            refresher().refresh()

            coVerify(
                exactly = 0,
            ) { downloadDao.backfillGrouping(SERVER_A, uuid(10), any(), any(), any(), any(), any()) }
            coVerify(
                exactly = 0,
            ) { downloadDao.backfillGrouping(SERVER_A, uuid(11), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { downloadDao.backfillArtist(SERVER_A, uuid(10), any()) }
            coVerify(exactly = 0) { downloadDao.backfillArtist(SERVER_A, uuid(11), any()) }
        }

    @Test
    fun `the row is never read before it is stamped`() =
        runTest {
            givenDownloads(uuid(1))

            refresher().refresh()

            // The `itemType IS NULL` test belongs to the statement: this pass runs while the queue is
            // writing, and a read-then-write across the suspension point would overwrite whatever landed
            // in between with a decision made from a stale row.
            coVerify(exactly = 0) { downloadDao.get(any(), any()) }
            coVerify(exactly = 0) { downloadDao.getAll(any(), any()) }
        }

    @Test
    fun `a row an enqueue already stamped keeps every column it was written with`() =
        runTest {
            // The guard is applied here the way the statement applies it — the module has no Room
            // instance to run the real SQL against.
            val row =
                download(
                    itemId = uuid(30),
                    itemType = ItemType.AUDIO,
                    albumName = "Rumours",
                    artistName = "Fleetwood Mac",
                    groupId = uuid(40),
                )
            var stored = row
            coEvery { downloadDao.backfillGrouping(any(), any(), any(), any(), any(), any(), any()) } answers {
                if (stored.itemType == null) {
                    stored =
                        stored.copy(
                            itemType = thirdArg(),
                            seriesName = arg(3),
                            albumName = arg(4),
                            artistName = arg(5),
                            groupId = arg(6),
                        )
                }
            }
            coEvery { downloadDao.backfillArtist(any(), any(), any()) } answers {
                if (stored.artistName == null) stored = stored.copy(artistName = thirdArg())
            }
            givenDownloadedIds(listOf(uuid(30)))
            coEvery { api.getFullItems(listOf(uuid(30))) } returns
                AppResult.Success(listOf(track(album = "Rumours (Remastered)", albumArtist = "Various Artists")))
            coEvery { api.getFullItems(listOf(uuid(40), uuid(50))) } returns
                AppResult.Success(listOf(album(), artist()))

            refresher().refresh()

            stored shouldBe row
        }

    // ---- the file top-up -------------------------------------------------------------------------

    @Test
    fun `each pass offers its fresh DTOs to the sidecar top-up`() =
        runTest {
            givenDownloads(uuid(1))

            refresher().refresh()

            // The DTOs, not the ids: the top-up plans from them, and a stale cached blob is exactly
            // what would plan the wrong stream set.
            coVerify(exactly = 1) {
                sidecars.topUp(
                    IDENTITY_A,
                    match { items ->
                        items.map { it.id } == listOf(uuid(1))
                    },
                )
            }
        }

    @Test
    fun `parents are not offered to the top-up, having no files of their own`() =
        runTest {
            givenDownloadedIds(listOf(uuid(2)))
            coEvery { api.getFullItems(listOf(uuid(2))) } returns AppResult.Success(listOf(episode()))
            coEvery { api.getFullItems(listOf(uuid(10), uuid(11))) } returns
                AppResult.Success(listOf(series(), season()))

            refresher().refresh()

            coVerify { sidecars.topUp(IDENTITY_A, match { items -> items.map { it.id } == listOf(uuid(2)) }) }
        }

    @Test
    fun `each pass offers its fresh downloads, not their parents, to the artwork refresh`() =
        runTest {
            givenDownloadedIds(listOf(uuid(2)))
            coEvery { api.getFullItems(listOf(uuid(2))) } returns AppResult.Success(listOf(episode()))
            coEvery { api.getFullItems(listOf(uuid(10), uuid(11))) } returns
                AppResult.Success(listOf(series(), season()))

            refresher().refresh()

            // The episode's DTO carries the series poster's tag too; the parents have no files to refresh.
            coVerify(exactly = 1) {
                artwork.refresh(IDENTITY_A, match { items -> items.map { it.id } == listOf(uuid(2)) })
            }
        }

    @Test
    fun `a failing artwork refresh costs neither the metadata write nor the sidecars`() =
        runTest {
            givenDownloads(uuid(1))
            coEvery { artwork.refresh(any(), any()) } throws IOException("no storage volume")

            refresher().refresh()

            coVerify(exactly = 1) { itemDao.upsert(any()) }
            coVerify(exactly = 1) { sidecars.topUp(IDENTITY_A, any()) }
        }

    @Test
    fun `a failing fetch tops up nothing either`() =
        runTest {
            givenDownloads(uuid(1))
            coEvery { api.getFullItems(any()) } returns AppResult.Failure(AppError.Network())

            refresher().refresh()

            coVerify(exactly = 0) { sidecars.topUp(any(), any()) }
        }

    @Test
    fun `a failing top-up does not cost the metadata pass its write`() =
        runTest {
            givenDownloads(uuid(1))
            coEvery { sidecars.topUp(any(), any()) } throws IOException("no storage volume")

            refresher().refresh()

            // The write already happened; a small optional file failing must not undo it, and the next
            // connectivity edge tries the top-up again anyway.
            coVerify(exactly = 1) { itemDao.upsert(any()) }
        }

    // ---- what it survives ------------------------------------------------------------------------

    @Test
    fun `a failing fetch writes nothing and does not throw`() =
        runTest {
            givenDownloads(uuid(1))
            coEvery { api.getFullItems(any()) } returns AppResult.Failure(AppError.Network())

            refresher().refresh()

            coVerify(exactly = 0) { itemDao.upsert(any()) }
        }

    @Test
    fun `one failing batch does not cost the others their update`() =
        runTest {
            val ids = (1..60).map { uuid(it) }
            givenDownloadedIds(ids)
            coEvery { api.getFullItems(ids.subList(0, 50)) } returns
                AppResult.Success(ids.subList(0, 50).map { movie(id = it) })
            coEvery { api.getFullItems(ids.subList(50, 60)) } returns AppResult.Failure(AppError.Network())

            refresher().refresh()

            upserted.captured.size shouldBe 50
        }

    @Test
    fun `an item the server no longer knows about leaves its local row alone`() =
        runTest {
            givenDownloadedIds(listOf(uuid(1), uuid(2)))
            // `getItems(ids = …)` omits ids it does not recognise, so a remotely deleted item is absent
            // rather than an error — and deleting the download is not this class's call.
            coEvery { api.getFullItems(listOf(uuid(1), uuid(2))) } returns AppResult.Success(listOf(movie()))

            refresher().refresh()

            upserted.captured.map { it.id } shouldContainExactlyInAnyOrder listOf(uuid(1))
        }

    @Test
    fun `a failing parent fetch still refreshes the items themselves`() =
        runTest {
            givenDownloadedIds(listOf(uuid(2)))
            coEvery { api.getFullItems(listOf(uuid(2))) } returns AppResult.Success(listOf(episode()))
            coEvery { api.getFullItems(listOf(uuid(10), uuid(11))) } returns AppResult.Failure(AppError.Network())

            refresher().refresh()

            upserted.captured.map { it.id } shouldContainExactlyInAnyOrder listOf(uuid(2))
        }

    @Test
    fun `a session that cannot be restored parks the refresh`() =
        runTest {
            givenDownloads(uuid(1))
            coEvery { sessionGate.activeIdentity() } returns null

            refresher().refresh()

            coVerify(exactly = 0) { api.getFullItems(any()) }
        }

    @Test
    fun `an unreadable downloads table is not allowed to bring the app down at startup`() =
        runTest {
            every { downloadDao.observeServerCount() } returns flow { throw SQLiteException("disk") }

            refresher().start()
            runCurrent()

            coVerify(exactly = 0) { api.getFullItems(any()) }
        }

    @Test
    fun `a failing write is swallowed`() =
        runTest {
            givenDownloads(uuid(1))
            coEvery { itemDao.upsert(any()) } throws SQLiteException("disk full")

            refresher().refresh()

            coVerify(exactly = 1) { itemDao.upsert(any()) }
        }

    /**
     * The two guards above tolerate everything a disk or a server can do, but not a cancellation, which
     * is the scope shutting the refresher down rather than a failure to work around.
     */
    @Test
    fun `a cancelled table read propagates instead of degrading to an empty list`() =
        runTest {
            givenDownloadedIds(listOf(uuid(1)))
            coEvery { downloadDao.itemIds(SERVER_A) } throws CancellationException("scope cancelled")

            shouldThrow<CancellationException> { refresher().refresh() }

            coVerify(exactly = 0) { api.getFullItems(any()) }
        }

    @Test
    fun `a cancelled write propagates instead of being swallowed`() =
        runTest {
            givenDownloads(uuid(1))
            coEvery { itemDao.upsert(any()) } throws CancellationException("scope cancelled")

            shouldThrow<CancellationException> { refresher().refresh() }
        }

    @Test
    fun `an unreadable list of this server's downloads refreshes nothing and does not throw`() =
        runTest {
            givenDownloadedIds(listOf(uuid(1)))
            coEvery { downloadDao.itemIds(SERVER_A) } throws SQLiteException("disk")

            refresher().refresh()

            coVerify(exactly = 0) { api.getFullItems(any()) }
        }

    // ---- two servers -----------------------------------------------------------------------------

    @Test
    fun `only the signed-in server's downloads are refreshed`() =
        runTest {
            // The client can only ask the server it is pointed at; the other server's rows wait for it.
            givenDownloads(uuid(1))
            every { downloadDao.observeServerCount() } returns flowOf(2)
            coEvery { downloadDao.itemIds(SERVER_B) } returns listOf(uuid(2))

            refresher().refresh()

            coVerify(exactly = 0) { downloadDao.itemIds(SERVER_B) }
            coVerify(exactly = 1) { api.getFullItems(listOf(uuid(1))) }
            coVerify(exactly = 0) { api.getFullItems(match { uuid(2) in it }) }
            upserted.captured.map { it.serverId to it.id } shouldContainExactlyInAnyOrder listOf(SERVER_A to uuid(1))
        }

    @Test
    fun `the refreshed metadata is stored under the server it was fetched from`() =
        runTest {
            coEvery { sessionGate.activeIdentity() } returns IDENTITY_B
            every { sessionGate.currentIdentity() } returns IDENTITY_B
            every { downloadDao.observeServerCount() } returns flowOf(2)
            coEvery { downloadDao.itemIds(SERVER_B) } returns listOf(uuid(30))
            coEvery { api.getFullItems(listOf(uuid(30))) } returns AppResult.Success(listOf(track()))
            coEvery { api.getFullItems(listOf(uuid(40), uuid(50))) } returns
                AppResult.Success(listOf(album(), artist()))

            refresher().refresh()

            coVerify(exactly = 0) { downloadDao.itemIds(SERVER_A) }
            upserted.captured.map { it.serverId }.distinct() shouldContainExactlyInAnyOrder listOf(SERVER_B)
            coVerify { itemDao.getCacheKeys(SERVER_B, any()) }
            coVerify { downloadDao.backfillArtist(SERVER_B, uuid(30), "Fleetwood Mac") }
            coVerify(exactly = 0) { downloadDao.backfillArtist(SERVER_A, any(), any()) }
            coVerify { sidecars.topUp(IDENTITY_B, any()) }
        }

    @Test
    fun `a session that moved while the server answered stores nothing`() =
        runTest {
            // The answers came from the server the pass started on; storing them now would file them
            // under whichever server the client moved to.
            givenDownloads(uuid(1))
            every { sessionGate.currentIdentity() } returns IDENTITY_B

            refresher().refresh()

            coVerify(exactly = 0) { itemDao.upsert(any()) }
            coVerify(exactly = 0) { downloadDao.backfillGrouping(any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { downloadDao.backfillArtist(any(), any(), any()) }
            coVerify(exactly = 0) { sidecars.topUp(any(), any()) }
        }

    // ---- helpers ---------------------------------------------------------------------------------

    private fun loggedIn(identity: SessionIdentity): SessionState =
        SessionState.LoggedIn(
            serverId = identity.serverId,
            userId = identity.userId,
            userName = "Sam",
            serverName = "test-server",
            serverVersion = null,
        )

    /** One downloaded movie per id, which the server answers for in a single batch. */
    private fun givenDownloads(vararg ids: UUID) {
        givenDownloadedIds(ids.toList())
        coEvery { api.getFullItems(ids.toList()) } returns AppResult.Success(ids.map { movie(id = it) })
    }

    /** [ids] are the active server's downloads, and the only ones on the device. */
    private fun givenDownloadedIds(ids: List<UUID>) {
        every { downloadDao.observeServerCount() } returns flowOf(if (ids.isEmpty()) 0 else 1)
        coEvery { downloadDao.itemIds(SERVER_A) } returns ids
    }

    /**
     * The refresher collects a never-completing `StateFlow`, so it is given [TestScope.backgroundScope]
     * — the application scope's stand-in, cancelled when the test ends.
     */
    private fun TestScope.refresher(transactionRunner: TransactionRunner = DownloadFixtures.directTransactionRunner) =
        DownloadedMetadataRefresher(
            connectionState = connectionState,
            sessionGate = sessionGate,
            sessionRepository = sessionRepository,
            api = api,
            downloadDao = downloadDao,
            itemDao = itemDao,
            mapper = mapper,
            sidecars = sidecars,
            artwork = artwork,
            transactionRunner = transactionRunner,
            clock = clock,
            scope = backgroundScope,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

    private fun entity(
        dto: BaseItemDto,
        source: ItemSource,
        cachedAt: Instant,
        serverId: UUID = SERVER_A,
    ) = ItemEntity(
        id = dto.id,
        serverId = serverId,
        name = dto.name.orEmpty(),
        sortName = dto.name.orEmpty(),
        type = ItemType.MOVIE,
        source = source,
        cachedAt = cachedAt,
        // Mirrors the real mapper, which stamps both from the write time it is handed: the whole
        // point of `store`'s `copy` is that it moves one of them back and leaves this one alone.
        revisedAt = cachedAt,
        dto = "{}",
    )

    private companion object {
        /** When the items were downloaded — the offline "recently downloaded" key. */
        val DOWNLOADED_AT: Instant = NOW

        /** Two days later: a refresh pass must be invisible to that ordering. */
        val REFRESHED_AT: Instant = NOW.plusSeconds(2 * 24 * 60 * 60)
    }
}
