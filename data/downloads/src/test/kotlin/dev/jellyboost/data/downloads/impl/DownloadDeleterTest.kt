package dev.jellyboost.data.downloads.impl

import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.entities.ItemParentRefs
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.data.downloads.DownloadFixtures
import dev.jellyboost.data.downloads.DownloadFixtures.SERVER_A
import dev.jellyboost.data.downloads.DownloadFixtures.SERVER_B
import dev.jellyboost.data.downloads.DownloadFixtures.download
import dev.jellyboost.data.downloads.DownloadFixtures.uuid
import dev.jellyboost.data.downloads.storage.DownloadStorage
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * The delete cascade's one rule that is easy to get catastrophically wrong: deleting one episode of a
 * show must prune the metadata nothing needs any more **without** taking the series and season rows
 * its surviving siblings still open from.
 */
class DownloadDeleterTest {
    private val downloadDao = mockk<DownloadDao>(relaxUnitFun = true)
    private val itemDao = mockk<ItemDao>()
    private val storage = mockk<DownloadStorage>()

    private val kept = slot<List<UUID>>()

    @BeforeEach
    fun setUp() {
        every { storage.deleteItemDirectory(any()) } returns 0L
        coEvery { downloadDao.get(any(), any()) } returns download()
        // The cascade reads its whole batch in one statement; routing it through the per-id stub keeps
        // every test below expressing its rows one at a time.
        coEvery { downloadDao.getAll(any(), any()) } coAnswers {
            secondArg<List<UUID>>().mapNotNull { downloadDao.get(firstArg(), it) }
        }
        coEvery { downloadDao.deleteUnlessRunnable(any(), any()) } returns 1
        coEvery { downloadDao.itemIds(any()) } returns emptyList()
        coEvery { itemDao.getParentRefs(any(), any()) } returns emptyList()
        coEvery { itemDao.deleteDownloadsNotIn(SERVER_A, capture(kept), any()) } returns 0
    }

    // ---- the files ------------------------------------------------------------------------------

    @Test
    fun `the item's directory is removed and the freed bytes reported`() =
        runTest {
            every { storage.deleteItemDirectory("Arrival (2016)") } returns 2_100_000_000L

            deleter().delete(onA(uuid(1))) shouldBe 2_100_000_000L
        }

    @Test
    fun `the guarded row delete goes before the files`() =
        runTest {
            // The guard has to be the first destructive act or it guards nothing. What unlinking first
            // would protect against is `OrphanSweeper`'s job at the head of every drain.
            deleter().delete(onA(uuid(1)))

            coVerifyOrder {
                downloadDao.deleteUnlessRunnable(SERVER_A, uuid(1))
                storage.deleteItemDirectory(any())
            }
        }

    @Test
    fun `a download re-enqueued while the cascade waited keeps its row, its metadata and its files`() =
        runTest {
            // The interleaving at the seam that decides it: the user cancelled, the cascade is behind a
            // five-second `stop()`, and the re-tap wrote a fresh QUEUED row — so the guarded delete
            // matches nothing and this item is not this cascade's any more.
            coEvery { downloadDao.deleteUnlessRunnable(SERVER_A, uuid(1)) } returns 0

            deleter().delete(onA(uuid(1))) shouldBe 0L

            // Not one byte, not one row, not one metadata blob of the new download is touched.
            verify(exactly = 0) { storage.deleteItemDirectory(any()) }
            coVerify(exactly = 0) { itemDao.deleteDownloadsNotIn(any(), any(), any()) }
            coVerify(exactly = 0) { downloadDao.deleteSyncedUserData(any(), any()) }
        }

    @Test
    fun `a batch deletes the rows that are still its own and skips the one that came back`() =
        runTest {
            // Cancel-all on a season while the user re-taps Download on one episode: the other rows
            // still go, and the prune still runs once for them.
            coEvery { downloadDao.get(SERVER_A, uuid(1)) } returns download(itemId = uuid(1))
            coEvery { downloadDao.get(SERVER_A, uuid(2)) } returns
                download(itemId = uuid(2), directoryName = "Dune (2021)")
            coEvery { downloadDao.deleteUnlessRunnable(SERVER_A, uuid(2)) } returns 0
            every { storage.deleteItemDirectory("Arrival (2016)") } returns 100L

            deleter().deleteAll(listOf(uuid(1), uuid(2)).map(::onA)) shouldBe 100L

            verify(exactly = 0) { storage.deleteItemDirectory("Dune (2021)") }
            coVerify(exactly = 1) { downloadDao.deleteSyncedUserData(SERVER_A, listOf(uuid(1))) }
            coVerify(exactly = 0) { downloadDao.deleteSyncedUserData(SERVER_A, match { uuid(2) in it }) }
            coVerify(exactly = 1) { itemDao.deleteDownloadsNotIn(any(), any(), any()) }
        }

    @Test
    fun `cancelling a half-downloaded item removes its files, its rows and its metadata`() =
        runTest {
            // The whole cascade in one test, for the case the Queue tab's Cancel action produces: a row
            // still transferring, with a multi-gigabyte partial file on disk.
            coEvery { downloadDao.get(SERVER_A, uuid(1)) } returns
                download(status = DownloadStatus.DOWNLOADING, bytesDownloaded = 2_400_000_000L)
            every { storage.deleteItemDirectory("Arrival (2016)") } returns 2_400_000_000L

            deleter().delete(onA(uuid(1))) shouldBe 2_400_000_000L

            coVerifyOrder {
                // `download_files` follows through the foreign key.
                downloadDao.deleteUnlessRunnable(SERVER_A, uuid(1))
                itemDao.deleteDownloadsNotIn(any(), any(), ItemSource.DOWNLOAD)
                downloadDao.deleteSyncedUserData(SERVER_A, listOf(uuid(1)))
                storage.deleteItemDirectory("Arrival (2016)")
            }
        }

    @Test
    fun `a failing file delete still removes the rows`() =
        runTest {
            every { storage.deleteItemDirectory(any()) } throws IllegalStateException("volume ejected")

            deleter().delete(onA(uuid(1))) shouldBe 0L

            coVerify { downloadDao.deleteUnlessRunnable(SERVER_A, uuid(1)) }
        }

    @Test
    fun `deleting something that was never downloaded is a no-op`() =
        runTest {
            coEvery { downloadDao.get(SERVER_A, uuid(1)) } returns null

            deleter().delete(onA(uuid(1))) shouldBe 0L

            coVerify(exactly = 0) { downloadDao.deleteUnlessRunnable(any(), any()) }
        }

    // ---- the metadata prune ---------------------------------------------------------------------

    @Test
    fun `deleting the last download prunes every downloaded item row`() =
        runTest {
            coEvery { downloadDao.itemIds(SERVER_A) } returns emptyList()

            deleter().delete(onA(uuid(1)))

            kept.captured shouldBe emptyList()
            coVerify { itemDao.deleteDownloadsNotIn(SERVER_A, emptyList(), ItemSource.DOWNLOAD) }
        }

    @Test
    fun `a surviving episode keeps its series and season rows alive`() =
        runTest {
            // uuid(3) is another episode of the same show; its series (10) and season (11) must survive
            // the deletion of uuid(2).
            coEvery { downloadDao.itemIds(SERVER_A) } returns listOf(uuid(3))
            coEvery { itemDao.getParentRefs(SERVER_A, listOf(uuid(3))) } returns
                listOf(parentRefs(id = uuid(3), seriesId = uuid(10), seasonId = uuid(11)))

            deleter().delete(onA(uuid(2)))

            kept.captured shouldContainExactlyInAnyOrder listOf(uuid(3), uuid(10), uuid(11))
        }

    @Test
    fun `the deleted item is not in the surviving set`() =
        runTest {
            coEvery { downloadDao.itemIds(SERVER_A) } returns listOf(uuid(3))
            coEvery { itemDao.getParentRefs(any(), any()) } returns listOf(parentRefs(id = uuid(3)))

            deleter().delete(onA(uuid(2)))

            kept.captured shouldNotContain uuid(2)
        }

    @Test
    fun `a movie's own row is kept while its download exists`() =
        runTest {
            coEvery { downloadDao.itemIds(SERVER_A) } returns listOf(uuid(5))
            coEvery { itemDao.getParentRefs(SERVER_A, listOf(uuid(5))) } returns
                listOf(parentRefs(id = uuid(5), seriesId = null, seasonId = null))

            deleter().delete(onA(uuid(1)))

            kept.captured shouldContainExactlyInAnyOrder listOf(uuid(5))
        }

    // ---- the metadata prune, for music -----------------------------------------------------------

    @Test
    fun `a surviving track keeps its album and artist rows alive`() =
        runTest {
            // uuid(31) is another track of the same album; its album (40) and artist (50) are what the
            // offline artist and album pages read, and deleting a sibling must not take them.
            coEvery { downloadDao.itemIds(SERVER_A) } returns listOf(uuid(31))
            coEvery { itemDao.getParentRefs(SERVER_A, listOf(uuid(31))) } returns
                listOf(trackRefs(id = uuid(31), albumId = uuid(40), albumArtistId = uuid(50)))

            deleter().delete(onA(uuid(30)))

            kept.captured shouldContainExactlyInAnyOrder listOf(uuid(31), uuid(40), uuid(50))
        }

    @Test
    fun `deleting a whole album prunes the album and the artist with it`() =
        runTest {
            // Every track of the album in one batch. Nothing is left pointing at either parent.
            coEvery { downloadDao.get(SERVER_A, uuid(30)) } returns download(itemId = uuid(30), directoryName = "t30")
            coEvery { downloadDao.get(SERVER_A, uuid(31)) } returns download(itemId = uuid(31), directoryName = "t31")
            coEvery { downloadDao.itemIds(SERVER_A) } returns emptyList()

            deleter().deleteAll(listOf(uuid(30), uuid(31)).map(::onA))

            kept.captured shouldBe emptyList()
            coVerify(exactly = 1) { itemDao.deleteDownloadsNotIn(SERVER_A, emptyList(), ItemSource.DOWNLOAD) }
        }

    @Test
    fun `deleting one album of an artist keeps the artist for the album that remains`() =
        runTest {
            // The surviving track belongs to a *different* album of the same artist: the artist row has
            // to stay or the offline artist page loses the album that is still on disk.
            coEvery { downloadDao.itemIds(SERVER_A) } returns listOf(uuid(32))
            coEvery { itemDao.getParentRefs(SERVER_A, listOf(uuid(32))) } returns
                listOf(trackRefs(id = uuid(32), albumId = uuid(41), albumArtistId = uuid(50)))

            deleter().deleteAll(listOf(uuid(30), uuid(31)).map(::onA))

            kept.captured shouldContainExactlyInAnyOrder listOf(uuid(32), uuid(41), uuid(50))
            kept.captured shouldNotContain uuid(40)
        }

    @Test
    fun `a featured artist stays while any surviving track still credits them`() =
        runTest {
            // uuid(51) is featured on the surviving track 31 only; deleting track 30 must not take the
            // artist page the album byline links to.
            coEvery { downloadDao.itemIds(SERVER_A) } returns listOf(uuid(31))
            coEvery { itemDao.getParentRefs(SERVER_A, listOf(uuid(31))) } returns
                listOf(
                    trackRefs(id = uuid(31), albumId = uuid(40), albumArtistId = uuid(50))
                        .copy(artistIds = listOf(uuid(50).toString(), uuid(51).toString())),
                )

            deleter().delete(onA(uuid(30)))

            kept.captured shouldContainExactlyInAnyOrder listOf(uuid(31), uuid(40), uuid(50), uuid(51))
        }

    @Test
    fun `a featured artist no surviving track credits is pruned`() =
        runTest {
            coEvery { downloadDao.itemIds(SERVER_A) } returns listOf(uuid(31))
            coEvery { itemDao.getParentRefs(SERVER_A, listOf(uuid(31))) } returns
                listOf(
                    trackRefs(id = uuid(31), albumId = uuid(40), albumArtistId = uuid(50))
                        .copy(artistIds = listOf(uuid(50).toString())),
                )

            deleter().delete(onA(uuid(30)))

            kept.captured shouldNotContain uuid(51)
        }

    // ---- the batch cascade ------------------------------------------------------------------------

    @Test
    fun `a bulk delete runs the metadata prune once, not once per row`() =
        runTest {
            // Cancel all on a 40-row queue would otherwise re-read every surviving download's whole
            // metadata blob once per deleted row — O(deleted × remaining) blob reads.
            coEvery { downloadDao.get(SERVER_A, uuid(1)) } returns download(itemId = uuid(1))
            coEvery { downloadDao.get(SERVER_A, uuid(2)) } returns
                download(itemId = uuid(2), directoryName = "Dune (2021)")
            every { storage.deleteItemDirectory("Arrival (2016)") } returns 100L
            every { storage.deleteItemDirectory("Dune (2021)") } returns 200L

            deleter().deleteAll(listOf(uuid(1), uuid(2)).map(::onA)) shouldBe 300L

            coVerify(exactly = 1) { itemDao.deleteDownloadsNotIn(any(), any(), any()) }
            coVerify(exactly = 1) { downloadDao.deleteUnlessRunnable(SERVER_A, uuid(1)) }
            coVerify(exactly = 1) { downloadDao.deleteUnlessRunnable(SERVER_A, uuid(2)) }
            // One statement for the whole batch, not one per removed row.
            coVerify(exactly = 1) { downloadDao.deleteSyncedUserData(SERVER_A, listOf(uuid(1), uuid(2))) }
        }

    @Test
    fun `a bulk delete with nothing to remove never runs the prune`() =
        runTest {
            coEvery { downloadDao.get(any(), any()) } returns null

            deleter().deleteAll(listOf(uuid(1), uuid(2)).map(::onA)) shouldBe 0L

            coVerify(exactly = 0) { itemDao.deleteDownloadsNotIn(any(), any(), any()) }
            coVerify(exactly = 0) { downloadDao.deleteSyncedUserData(any(), any()) }
        }

    // ---- user data ------------------------------------------------------------------------------

    @Test
    fun `the local user-data row is dropped unless it still owes the server a change`() =
        runTest {
            deleter().delete(onA(uuid(1)))

            // The DAO query itself carries the `toBeSynced = 0` guard — a pending row is the only copy
            // of a change the server has not seen.
            coVerify(exactly = 1) { downloadDao.deleteSyncedUserData(SERVER_A, listOf(uuid(1))) }
        }

    // ---- two servers ----------------------------------------------------------------------------

    @Test
    fun `deleting one server's download leaves the other server's same item untouched`() =
        runTest {
            givenTheSameItemOnBothServers()

            deleter().delete(onA(uuid(1)))

            coVerify(exactly = 1) { downloadDao.deleteUnlessRunnable(SERVER_A, uuid(1)) }
            coVerify(exactly = 0) { downloadDao.deleteUnlessRunnable(SERVER_B, any()) }
            coVerify(exactly = 0) { downloadDao.itemIds(SERVER_B) }
            coVerify(exactly = 0) { itemDao.deleteDownloadsNotIn(SERVER_B, any(), any()) }
            coVerify(exactly = 0) { downloadDao.deleteSyncedUserData(SERVER_B, any()) }
            verify(exactly = 0) { storage.deleteItemDirectory(B_DIRECTORY) }
        }

    @Test
    fun `a row of a server that is not signed in is deleted by its own server id`() =
        runTest {
            givenTheSameItemOnBothServers()
            every { storage.deleteItemDirectory(B_DIRECTORY) } returns 700L

            deleter().delete(DownloadRowId(SERVER_B, uuid(1))) shouldBe 700L

            coVerify(exactly = 1) { downloadDao.deleteUnlessRunnable(SERVER_B, uuid(1)) }
            coVerify(exactly = 1) { itemDao.deleteDownloadsNotIn(SERVER_B, any(), ItemSource.DOWNLOAD) }
            coVerify(exactly = 1) { downloadDao.deleteSyncedUserData(SERVER_B, listOf(uuid(1))) }
            coVerify(exactly = 0) { downloadDao.deleteUnlessRunnable(SERVER_A, any()) }
            coVerify(exactly = 0) { itemDao.deleteDownloadsNotIn(SERVER_A, any(), any()) }
            verify(exactly = 0) { storage.deleteItemDirectory("Arrival (2016)") }
        }

    @Test
    fun `a batch spanning two servers prunes each server against its own survivors`() =
        runTest {
            givenTheSameItemOnBothServers()
            // A's surviving episode must not keep B's metadata alive, nor the other way round.
            coEvery { downloadDao.itemIds(SERVER_A) } returns listOf(uuid(3))
            coEvery { itemDao.getParentRefs(SERVER_A, listOf(uuid(3))) } returns
                listOf(parentRefs(id = uuid(3), seriesId = null, seasonId = null))

            deleter().deleteAll(listOf(onA(uuid(1)), DownloadRowId(SERVER_B, uuid(1))))

            kept.captured shouldContainExactlyInAnyOrder listOf(uuid(3))
            keptOnB.captured shouldBe emptyList()
            coVerify(exactly = 1) { downloadDao.deleteSyncedUserData(SERVER_A, listOf(uuid(1))) }
            coVerify(exactly = 1) { downloadDao.deleteSyncedUserData(SERVER_B, listOf(uuid(1))) }
        }

    // ---- helpers --------------------------------------------------------------------------------

    private val keptOnB = slot<List<UUID>>()

    /** The same item id downloaded under both servers, each in its own directory. */
    private fun givenTheSameItemOnBothServers() {
        coEvery { downloadDao.get(SERVER_A, uuid(1)) } returns download(itemId = uuid(1))
        coEvery { downloadDao.get(SERVER_B, uuid(1)) } returns
            download(itemId = uuid(1), serverId = SERVER_B, directoryName = B_DIRECTORY)
        coEvery { itemDao.deleteDownloadsNotIn(SERVER_B, capture(keptOnB), any()) } returns 0
    }

    private fun deleter() =
        DownloadDeleter(
            downloadDao = downloadDao,
            itemDao = itemDao,
            storage = storage,
            transactionRunner = DownloadFixtures.directTransactionRunner,
        )

    private fun onA(itemId: UUID) = DownloadRowId(SERVER_A, itemId)

    private fun parentRefs(
        id: UUID,
        seriesId: UUID? = uuid(10),
        seasonId: UUID? = uuid(11),
    ) = ItemParentRefs(id = id, parentId = null, seriesId = seriesId, seasonId = seasonId)

    /** A downloaded track's links: no series or season, an album and an album artist instead. */
    private fun trackRefs(
        id: UUID,
        albumId: UUID?,
        albumArtistId: UUID?,
    ) = ItemParentRefs(
        id = id,
        parentId = albumId,
        seriesId = null,
        seasonId = null,
        albumId = albumId,
        albumArtistId = albumArtistId,
    )

    private companion object {
        const val B_DIRECTORY = "Arrival (2016) (2)"
    }
}
