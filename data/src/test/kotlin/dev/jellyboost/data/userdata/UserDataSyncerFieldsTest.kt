package dev.jellyboost.data.userdata

import app.cash.turbine.test
import dev.jellyboost.core.database.entities.UserDataEntity
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.junit.jupiter.api.Test

/**
 * Most-recent-wins per field: what a row changed is what it pushes, a favourite always, the played state and the
 * position only when this device wrote them after the server's last play; and the drain's passes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class UserDataSyncerFieldsTest : UserDataSyncerFixture() {
    // ---- what the row changed ---------------------------------------------------------------

    @Test
    fun `a position-only offline row pushes the position and leaves played and favourite to the server`() =
        runTest {
            val stale = row(playbackPositionTicks = 30_000_000_000L, lastPlayedDate = now)
            pending(stale.copy(dirtyFields = UserDataEntity.POSITION))
            serverUserData(lastPlayedDate = now.minusSeconds(3_600), played = true, isFavorite = true)
            coEvery { userDataDao.adoptUnchangedFields(any(), any(), any(), any(), any(), any(), any()) } returns 1
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(itemUuid, userId, capture(pushed)) } returns userDataResponse()

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 0) { playStateApi.markUnplayedItem(any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.markFavoriteItem(any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.unmarkFavoriteItem(any(), any()) }
            pushed.captured.playbackPositionTicks shouldBe 30_000_000_000L
            pushed.captured.played shouldBe true
            pushed.captured.isFavorite shouldBe true
            coVerifyOrder {
                userDataDao.adoptUnchangedFields(itemUuid, userId, now, true, true, 30_000_000_000L, now)
                userDataDao.settlePushedFields(itemUuid, userId, UserDataEntity.POSITION, true, true, 30_000_000_000L)
            }
        }

    @Test
    fun `a favourite-only row goes through the favourite endpoint alone`() =
        runTest {
            pending(row(isFavorite = true).copy(dirtyFields = UserDataEntity.FAVORITE))
            serverUserData(lastPlayedDate = now.minusSeconds(3_600), played = true)
            coEvery { userDataDao.adoptUnchangedFields(any(), any(), any(), any(), any(), any(), any()) } returns 1

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(itemUuid, userId) }
            coVerify(exactly = 0) { playStateApi.markUnplayedItem(any(), any()) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
        }

    @Test
    fun `a row written before the mask existed is still pushed whole`() =
        runTest {
            pending(row(playbackPositionTicks = 5L, lastPlayedDate = now))
            serverUserData(lastPlayedDate = now.minusSeconds(3_600), played = true, isFavorite = true)

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { playStateApi.markUnplayedItem(itemUuid, userId) }
            coVerify(exactly = 1) { userLibraryApi.unmarkFavoriteItem(itemUuid, userId) }
            coVerify(exactly = 0) { userDataDao.adoptUnchangedFields(any(), any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `the server's values written back over a pushed row repaint the screens`() =
        runTest {
            pending(row(playbackPositionTicks = 30L, lastPlayedDate = now).copy(dirtyFields = UserDataEntity.POSITION))
            serverUserData(lastPlayedDate = now.minusSeconds(3_600), played = true, isFavorite = true)
            coEvery { userDataDao.adoptUnchangedFields(any(), any(), any(), any(), any(), any(), any()) } returns 1

            eventBus.changes.test {
                syncer.sync(identity)

                val change = awaitItem()
                change.itemId shouldBe itemUuid.toString()
                change.userData.played shouldBe true
                change.userData.isFavorite shouldBe true
                change.userData.playbackPositionTicks shouldBe 30L
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a write-back a newer local write superseded announces nothing`() =
        runTest {
            pending(row(playbackPositionTicks = 30L, lastPlayedDate = now).copy(dirtyFields = UserDataEntity.POSITION))
            serverUserData(lastPlayedDate = now.minusSeconds(3_600), played = true, isFavorite = true)
            coEvery { userDataDao.adoptUnchangedFields(any(), any(), any(), any(), any(), any(), any()) } returns 0

            eventBus.changes.test {
                syncer.sync(identity) shouldBe SyncOutcome.DRAINED

                expectNoEvents()
            }
        }

    // ---- most-recent-wins, per field ------------------------------------------------------------

    @Test
    fun `a favourite changed offline is pushed though the server played the item since, which wins the rest`() =
        runTest {
            val earlier = now.minusSeconds(3_600)
            pending(
                row(isFavorite = true, playbackPositionTicks = 5L, lastPlayedDate = earlier, updatedAt = earlier)
                    .copy(dirtyFields = UserDataEntity.FAVORITE),
            )
            serverUserData(lastPlayedDate = now, played = true)
            coEvery { userDataDao.adoptUnchangedFields(any(), any(), any(), any(), any(), any(), any()) } returns 1
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(itemUuid, userId, capture(pushed)) } returns userDataResponse()

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(itemUuid, userId) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 0) { playStateApi.markUnplayedItem(any(), any()) }
            coVerify(exactly = 0) { userDataDao.upsert(any()) }
            pushed.captured.isFavorite shouldBe true
            pushed.captured.played shouldBe true
            pushed.captured.playbackPositionTicks shouldBe 0L
            coVerifyOrder {
                userDataDao.adoptUnchangedFields(itemUuid, userId, earlier, true, true, 0L, now)
                userDataDao.settlePushedFields(itemUuid, userId, UserDataEntity.FAVORITE, true, true, 0L)
            }
        }

    @Test
    fun `a newer server takes the played state and position of a row that also changed its favourite`() =
        runTest {
            val earlier = now.minusSeconds(3_600)
            pending(
                row(played = true, isFavorite = true, lastPlayedDate = earlier, updatedAt = earlier)
                    .copy(dirtyFields = UserDataEntity.PLAYED or UserDataEntity.POSITION or UserDataEntity.FAVORITE),
            )
            serverUserData(lastPlayedDate = now, playbackPositionTicks = 42L)
            coEvery { userDataDao.adoptUnchangedFields(any(), any(), any(), any(), any(), any(), any()) } returns 1
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(itemUuid, userId, capture(pushed)) } returns userDataResponse()

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(itemUuid, userId) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 0) { playStateApi.markUnplayedItem(any(), any()) }
            pushed.captured.played shouldBe false
            pushed.captured.playbackPositionTicks shouldBe 42L
        }

    @Test
    fun `a heart tapped after the server's newer play pushes the heart, never this device's older position`() =
        runTest {
            val watchedHere = now.minusSeconds(7_200)
            val watchedOnTheWeb = now.minusSeconds(3_600)
            pending(
                row(isFavorite = true, playbackPositionTicks = 18_000_000_000L, lastPlayedDate = watchedHere)
                    .copy(
                        dirtyFields = UserDataEntity.POSITION or UserDataEntity.FAVORITE,
                        playStateChangedAt = watchedHere,
                    ),
            )
            serverUserData(lastPlayedDate = watchedOnTheWeb, playbackPositionTicks = 54_000_000_000L)
            coEvery { userDataDao.adoptUnchangedFields(any(), any(), any(), any(), any(), any(), any()) } returns 1
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(itemUuid, userId, capture(pushed)) } returns userDataResponse()

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(itemUuid, userId) }
            pushed.captured.playbackPositionTicks shouldBe 54_000_000_000L
            pushed.captured.isFavorite shouldBe true
        }

    @Test
    fun `a play this device wrote at the very instant of the server's goes to the server, the heart still pushed`() =
        runTest {
            val earlier = now.minusSeconds(3_600)
            pending(
                row(isFavorite = true, playbackPositionTicks = 5L, lastPlayedDate = earlier)
                    .copy(
                        dirtyFields = UserDataEntity.POSITION or UserDataEntity.FAVORITE,
                        playStateChangedAt = earlier,
                    ),
            )
            serverUserData(lastPlayedDate = earlier, playbackPositionTicks = 42L)
            coEvery { userDataDao.adoptUnchangedFields(any(), any(), any(), any(), any(), any(), any()) } returns 1
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(itemUuid, userId, capture(pushed)) } returns userDataResponse()

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(itemUuid, userId) }
            pushed.captured.playbackPositionTicks shouldBe 42L
        }

    @Test
    fun `a play this device wrote after the server's is pushed though a heart moved the row since`() =
        runTest {
            val playedHere = now.minusSeconds(600)
            pending(
                row(playbackPositionTicks = 5L, lastPlayedDate = playedHere)
                    .copy(dirtyFields = UserDataEntity.POSITION, playStateChangedAt = playedHere),
            )
            serverUserData(lastPlayedDate = now.minusSeconds(3_600), playbackPositionTicks = 42L)
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(itemUuid, userId, capture(pushed)) } returns userDataResponse()
            coEvery { userDataDao.adoptUnchangedFields(any(), any(), any(), any(), any(), any(), any()) } returns 1

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            pushed.captured.playbackPositionTicks shouldBe 5L
        }

    @Test
    fun `a row the drain finds already settled when it takes the lock is left alone`() =
        runTest {
            pending(row(isFavorite = true).copy(dirtyFields = UserDataEntity.FAVORITE))
            coEvery { userDataDao.getUserData(any(), any()) } returns
                row(isFavorite = true).copy(toBeSynced = false)

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 0) { userLibraryApi.getItem(any(), any()) }
            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
        }

    @Test
    fun `a row that became pending while the drain ran is drained in the same run`() =
        runTest {
            val late = row(itemId = otherItemUuid, isFavorite = true).copy(dirtyFields = UserDataEntity.FAVORITE)
            val first = row(playbackPositionTicks = 5L)
            coEvery { userDataDao.getPendingSync(serverId, userId) } returnsMany
                listOf(listOf(first), listOf(first, late))
            readsBack(listOf(first, late))
            serverUserData(lastPlayedDate = null)

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(otherItemUuid, userId) }
            coVerify(exactly = 1) { userDataDao.settlePushedFields(otherItemUuid, userId, any(), any(), any(), any()) }
        }

    @Test
    fun `a position the server has since overtaken is adopted, with nothing pushed`() =
        runTest {
            val earlier = now.minusSeconds(3_600)
            pending(
                row(playbackPositionTicks = 5L, lastPlayedDate = earlier, updatedAt = earlier)
                    .copy(dirtyFields = UserDataEntity.POSITION),
            )
            serverUserData(lastPlayedDate = now, playbackPositionTicks = 42L)

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userDataDao.upsert(match { it.playbackPositionTicks == 42L && !it.toBeSynced }) }
            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.markFavoriteItem(any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.unmarkFavoriteItem(any(), any()) }
        }
}
