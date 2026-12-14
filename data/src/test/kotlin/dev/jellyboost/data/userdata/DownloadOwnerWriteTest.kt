package dev.jellyboost.data.userdata

import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.database.entities.DownloadEntity
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.data.cache.CacheFixtures
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_A
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_B
import dev.jellyboost.data.cache.CacheFixtures.NOW
import dev.jellyboost.data.cache.CacheFixtures.SERVER_B
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Another server's download, written while [IDENTITY_A] is signed in: the row goes to [IDENTITY_B], the
 * account its download row names, stays pending through A's drains, and is pushed by B's own drain.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DownloadOwnerWriteTest : UserDataSenderHarness() {
    @BeforeEach
    fun ownerDownload() {
        coEvery { downloadDao.get(SERVER_B, ITEM) } returns download(IDENTITY_B)
    }

    // ---- the write -----------------------------------------------------------------------------

    @Test
    fun `a position is filed under the account the download row names, pending, and sent nowhere`() =
        runTest {
            eventBus.changes.test {
                val result = writePosition(POSITION)

                result.shouldBeInstanceOf<AppResult.Success<UserData>>().value.playbackPositionTicks shouldBe POSITION
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }

            val row = rows.row(ITEM, IDENTITY_B).shouldNotBeNull()
            row.serverId shouldBe SERVER_B
            row.toBeSynced shouldBe true
            row.playbackPositionTicks shouldBe POSITION
            rows.row(ITEM, IDENTITY_A).shouldBeNull()
            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            verify(exactly = 0) { syncScheduler.enqueue() }
        }

    @Test
    fun `watched and favourite are filed the same way`() =
        runTest {
            write(UserDataRepository.Write.Favorite(true))
            write(UserDataRepository.Write.Played(true))

            val row = rows.row(ITEM, IDENTITY_B).shouldNotBeNull()
            row.isFavorite shouldBe true
            row.played shouldBe true
            row.lastPlayedDate shouldBe NOW
            row.dirtyFields shouldBe (UserDataEntity.FAVORITE or UserDataEntity.PLAYED or UserDataEntity.POSITION)
            coVerify(exactly = 0) { userLibraryApi.markFavoriteItem(any(), any()) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
        }

    @Test
    fun `no download of the item from that server refuses the write`() =
        runTest {
            coEvery { downloadDao.get(SERVER_B, ITEM) } returns null

            val result = writePosition(POSITION)

            result.shouldBeInstanceOf<AppResult.Failure>().error.shouldBeInstanceOf<AppError.NotFound>()
            rows.all().shouldBeEmpty()
        }

    @Test
    fun `the signed-in server's download of the same id is not the owner's`() =
        runTest {
            coEvery { downloadDao.get(IDENTITY_A.serverId, ITEM) } returns download(IDENTITY_A)
            coEvery { downloadDao.get(SERVER_B, ITEM) } returns null

            writePosition(POSITION).shouldBeInstanceOf<AppResult.Failure>()

            rows.all().shouldBeEmpty()
        }

    @Test
    fun `the owner is read inside the write's transaction`() =
        runTest {
            val depths = mutableListOf<Int>()
            coEvery { downloadDao.get(SERVER_B, ITEM) } answers {
                depths += transactionRunner.depth
                download(IDENTITY_B)
            }

            writePosition(POSITION)

            depths shouldBe listOf(1)
            transactionRunner.opened shouldBe 1
        }

    @Test
    fun `a first write starts from what the owner's server last said, so a favourite is not cleared`() =
        runTest {
            coEvery { itemDao.getItem(SERVER_B, ITEM) } returns
                CacheFixtures.entity(
                    CacheFixtures.movieDto(ITEM, "Arrival").copy(userData = serverData(isFavorite = true)),
                    serverId = SERVER_B,
                )

            writePosition(POSITION)

            val row = rows.row(ITEM, IDENTITY_B).shouldNotBeNull()
            row.isFavorite shouldBe true
            row.playbackPositionTicks shouldBe POSITION
        }

    @Test
    fun `an owner row already on the device is edited, not replaced`() =
        runTest {
            rows.upsert(pendingRow(IDENTITY_B, ITEM).copy(isFavorite = true, toBeSynced = false))

            writePosition(POSITION)

            rows.row(ITEM, IDENTITY_B).shouldNotBeNull().isFavorite shouldBe true
            coVerify(exactly = 0) { itemDao.getItem(any(), any()) }
        }

    // ---- the drain -----------------------------------------------------------------------------

    @Test
    fun `a row written for another account survives this account's drains and is pushed after a switch`() =
        runTest {
            writePosition(POSITION)
            // A's own pending row, gone from A's server: the 404 abandons it and only it.
            rows.upsert(pendingRow(IDENTITY_A, OTHER_ITEM))
            coEvery { userLibraryApi.getItem(OTHER_ITEM, IDENTITY_A.userId) } throws InvalidStatusException(404)

            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            rows.row(OTHER_ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
            rows.row(ITEM, IDENTITY_B).shouldNotBeNull().toBeSynced shouldBe true
            coVerify(exactly = 0) { userLibraryApi.getItem(ITEM, any()) }
            coVerify(exactly = 0) { itemsApi.updateItemUserData(ITEM, any(), any()) }

            current = IDENTITY_B
            serverHolds(serverData(), IDENTITY_B)
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(ITEM, IDENTITY_B.userId, capture(pushed)) } returns
                userDataResponse()

            syncer.sync(IDENTITY_B) shouldBe SyncOutcome.DRAINED

            pushed.captured.playbackPositionTicks shouldBe POSITION
            rows.row(ITEM, IDENTITY_B).shouldNotBeNull().toBeSynced shouldBe false
        }

    @Test
    fun `a row written for the owner while another account was active is checked against its server after a switch`() =
        runTest {
            clock.now = NOW.plusSeconds(5)
            // A plays B's download; B's heart and watched mark were made on another client since its last sync.
            writePosition(POSITION)
            serverHolds(serverData(isFavorite = true, played = true, lastPlayed = NOW.plusSeconds(1)), IDENTITY_B)
            clock.now = NOW.plusSeconds(10)
            current = IDENTITY_B
            clock.now = NOW.plusSeconds(15)

            syncer.sync(IDENTITY_B) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.getItem(ITEM, IDENTITY_B.userId) }
            serverNow(IDENTITY_B).isFavorite shouldBe true
            serverNow(IDENTITY_B).played shouldBe true
            serverNow(IDENTITY_B).playbackPositionTicks shouldBe POSITION
            rows.row(ITEM, IDENTITY_B).shouldNotBeNull().toBeSynced shouldBe false
        }

    @Test
    fun `a write for the owner is published on its own feed, keyed by the owner's server`() =
        runTest {
            repository.downloadOwnerChanges(SERVER_B.toString()).test {
                writePosition(POSITION)

                val change = awaitItem()
                change.itemId shouldBe ITEM.toString()
                change.userData.playbackPositionTicks shouldBe POSITION
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a heart toggled after the item was watched on the web leaves it watched when the owner's drain pushes`() =
        runTest {
            // Downloaded unwatched; watched to the end elsewhere an hour before the heart is tapped here.
            coEvery { itemDao.getItem(SERVER_B, ITEM) } returns
                CacheFixtures.entity(
                    CacheFixtures.movieDto(ITEM, "Arrival").copy(userData = serverData()),
                    serverId = SERVER_B,
                )
            write(UserDataRepository.Write.Favorite(true))

            val pushed = drainAsOwner(server = serverData(played = true, lastPlayed = NOW.minusSeconds(3_600)))

            coVerify(exactly = 0) { playStateApi.markUnplayedItem(any(), any()) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_B.userId) }
            pushed.played shouldBe true
            pushed.isFavorite shouldBe true
            val settled = rows.row(ITEM, IDENTITY_B).shouldNotBeNull()
            settled.played shouldBe true
            settled.toBeSynced shouldBe false
            settled.dirtyFields shouldBe 0
        }

    @Test
    fun `a position written for the owner pushes the position and leaves played and favourite to the server`() =
        runTest {
            writePosition(POSITION)

            val pushed =
                drainAsOwner(
                    server = serverData(played = true, isFavorite = true, lastPlayed = NOW.minusSeconds(3_600)),
                )

            coVerify(exactly = 0) { playStateApi.markUnplayedItem(any(), any()) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.unmarkFavoriteItem(any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.markFavoriteItem(any(), any()) }
            pushed.playbackPositionTicks shouldBe POSITION
            pushed.played shouldBe true
            pushed.isFavorite shouldBe true
        }

    @Test
    fun `a heart tapped for the owner survives the owner playing the item elsewhere before the drain`() =
        runTest {
            write(UserDataRepository.Write.Favorite(true))

            val pushed = drainAsOwner(server = serverData(played = true, lastPlayed = NOW.plusSeconds(3_600)))

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_B.userId) }
            coVerify(exactly = 0) { playStateApi.markUnplayedItem(any(), any()) }
            pushed.isFavorite shouldBe true
            pushed.played shouldBe true
            val settled = rows.row(ITEM, IDENTITY_B).shouldNotBeNull()
            settled.isFavorite shouldBe true
            settled.played shouldBe true
            settled.toBeSynced shouldBe false
        }

    /** Switches to the owner and drains with [server] as its server's state; answers what the merge pushed. */
    private suspend fun drainAsOwner(server: UserItemDataDto): UpdateUserItemDataDto {
        current = IDENTITY_B
        serverHolds(server, IDENTITY_B)
        val pushed = slot<UpdateUserItemDataDto>()
        coEvery { itemsApi.updateItemUserData(ITEM, IDENTITY_B.userId, capture(pushed)) } returns userDataResponse()

        syncer.sync(IDENTITY_B) shouldBe SyncOutcome.DRAINED
        return pushed.captured
    }

    private suspend fun writePosition(ticks: Long) = write(UserDataRepository.Write.Position(ticks))

    private suspend fun write(change: UserDataRepository.Write) =
        repository.writeForDownloadOwner(SERVER_B.toString(), ITEM.toString(), change)

    private fun download(owner: SessionIdentity) =
        DownloadEntity(
            itemId = ITEM,
            serverId = owner.serverId,
            userId = owner.userId,
            status = DownloadStatus.DOWNLOADED,
            directoryName = "Arrival",
            itemName = "Arrival",
            createdAt = NOW,
            updatedAt = NOW,
        )

    private fun pendingRow(
        owner: SessionIdentity,
        itemId: UUID,
    ) = UserDataEntity(
        itemId = itemId,
        userId = owner.userId,
        serverId = owner.serverId,
        playbackPositionTicks = 1L,
        toBeSynced = true,
        updatedAt = NOW.minusSeconds(60),
    )
}
