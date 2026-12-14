package dev.jellyboost.data.userdata

import app.cash.turbine.test
import dev.jellyboost.core.database.entities.UserDataEntity
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The most-recent-wins decision matrix — what happens on reconnect to the row an airplane-mode
 * session left pending. Every branch has its own test.
 *
 * The test zone is deliberately non-UTC: the SDK's `LocalDateTime` fields serialise through
 * `ZoneId.systemDefault()`, so a comparison treating them as UTC is silently wrong by the device's
 * offset.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class UserDataSyncerTest : UserDataSyncerFixture() {
    // ---- nothing to do ---------------------------------------------------------------------

    @Test
    fun `an empty pending list is not a round trip`() =
        runTest {
            coEvery { userDataDao.getPendingSync(serverId, userId) } returns emptyList()

            syncer.sync(identity) shouldBe SyncOutcome.NOTHING_PENDING

            coVerify(exactly = 0) { userLibraryApi.getItem(any(), any()) }
        }

    // ---- local newer -----------------------------------------------------------------------

    @Test
    fun `a local change newer than the server's is pushed and stops being pending`() =
        runTest {
            pending(row(playbackPositionTicks = 30_000_000_000L, lastPlayedDate = now))
            serverUserData(lastPlayedDate = now.minusSeconds(3_600))

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { itemsApi.updateItemUserData(itemUuid, userId, any()) }
            coVerify(exactly = 1) { userDataDao.clearPendingSync(itemUuid, userId, now) }
            coVerify(exactly = 0) { userDataDao.upsert(any()) }
        }

    @Test
    fun `the push carries the whole row, position included`() =
        runTest {
            pending(
                row(
                    played = false,
                    isFavorite = true,
                    playbackPositionTicks = 30_000_000_000L,
                    lastPlayedDate = now,
                ),
            )
            serverUserData(lastPlayedDate = null)
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(any(), any(), capture(pushed)) } returns userDataResponse()

            syncer.sync(identity)

            pushed.captured.playbackPositionTicks shouldBe 30_000_000_000L
            pushed.captured.isFavorite shouldBe true
            pushed.captured.played shouldBe false
            pushed.captured.lastPlayedDate.shouldNotBeNull()
        }

    @Test
    fun `the dedicated endpoints go first, so the position is not cleared behind them`() =
        runTest {
            pending(row(played = true, isFavorite = true, lastPlayedDate = now))
            serverUserData(lastPlayedDate = null)

            syncer.sync(identity)

            // `markPlayedItem` clears the server's resume position, so `updateItemUserData` must be
            // the last word.
            coVerifyOrder {
                playStateApi.markPlayedItem(any(), any(), any())
                userLibraryApi.markFavoriteItem(any(), any())
                itemsApi.updateItemUserData(any(), any(), any())
            }
        }

    @Test
    fun `an unwatched, unfavourited row uses the negative endpoints`() =
        runTest {
            pending(row(played = false, isFavorite = false, lastPlayedDate = now))
            serverUserData(lastPlayedDate = null)

            syncer.sync(identity)

            coVerify(exactly = 1) { playStateApi.markUnplayedItem(itemUuid, userId) }
            coVerify(exactly = 1) { userLibraryApi.unmarkFavoriteItem(itemUuid, userId) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
        }

    @Test
    fun `the pushed played date resolves back to the instant that was stored`() =
        runTest {
            // The SDK stamps the device's offset onto whatever wall-clock time it is given.
            pending(row(played = true, lastPlayedDate = now))
            serverUserData(lastPlayedDate = null)
            val sent = slot<LocalDateTime>()
            coEvery { playStateApi.markPlayedItem(any(), any(), capture(sent)) } returns userDataResponse()

            syncer.sync(identity)

            sent.captured shouldBe LocalDateTime.ofInstant(now, ZoneId.of(TEST_ZONE))
            sent.captured.atZone(ZoneId.of(TEST_ZONE)).toInstant() shouldBe now
        }

    @Test
    fun `a server that has never played the item cannot outrank the local change`() =
        runTest {
            pending(row(lastPlayedDate = now))
            serverUserData(lastPlayedDate = null)

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { itemsApi.updateItemUserData(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.upsert(any()) }
        }

    @Test
    fun `an item the server reports no user data for is pushed rather than adopted`() =
        runTest {
            pending(row(lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(itemUuid, userId) } returns itemResponse(userData = null)

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { itemsApi.updateItemUserData(any(), any(), any()) }
        }

    // ---- server newer ----------------------------------------------------------------------

    @Test
    fun `a server change newer than the local one is adopted, not overwritten`() =
        runTest {
            pending(row(playbackPositionTicks = 10L, updatedAt = now.minusSeconds(3_600)))
            serverUserData(
                lastPlayedDate = now,
                playbackPositionTicks = 90_000_000_000L,
                played = true,
                isFavorite = true,
            )

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            val adopted = slot<UserDataEntity>()
            coVerify(exactly = 1) { userDataDao.upsert(capture(adopted)) }
            adopted.captured.playbackPositionTicks shouldBe 90_000_000_000L
            adopted.captured.played shouldBe true
            adopted.captured.isFavorite shouldBe true
            // The row is a copy of server state now, so it owes the server nothing.
            adopted.captured.toBeSynced shouldBe false
            adopted.captured.serverId shouldBe serverId
            adopted.captured.userId shouldBe userId
            adopted.captured.lastPlayedDate shouldBe now
            adopted.captured.updatedAt shouldBe now
            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
        }

    @Test
    fun `adopting the server's value repaints the screens through the event bus`() =
        runTest {
            pending(row(updatedAt = now.minusSeconds(3_600)))
            serverUserData(lastPlayedDate = now, playbackPositionTicks = 42L)

            eventBus.changes.test {
                syncer.sync(identity)

                val change = awaitItem()
                change.itemId shouldBe itemUuid.toString()
                change.userData.playbackPositionTicks shouldBe 42L
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a tie goes to the server, because it already holds that state`() =
        runTest {
            pending(row(updatedAt = now))
            serverUserData(lastPlayedDate = now, playbackPositionTicks = 7L)

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userDataDao.upsert(any()) }
            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
        }

    @Test
    fun `a favourite toggled offline beats a film watched last week`() =
        runTest {
            // `updatedAt`, not the local `lastPlayedDate`: a favourite toggle never touches the
            // latter, so comparing those two loses the change.
            pending(row(isFavorite = true, lastPlayedDate = now.minusSeconds(604_800), updatedAt = now))
            serverUserData(lastPlayedDate = now.minusSeconds(604_800))

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(itemUuid, userId) }
            coVerify(exactly = 0) { userDataDao.upsert(any()) }
        }

    // ---- failures ---------------------------------------------------------------------------

    @Test
    fun `a server that cannot be reached leaves the row pending and asks for a retry`() =
        runTest {
            pending(row(lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(any(), any()) } throws IOException("offline")

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.upsert(any()) }
        }

    @Test
    fun `a push that fails mid-way leaves the row pending`() =
        runTest {
            pending(row(lastPlayedDate = now))
            serverUserData(lastPlayedDate = null)
            coEvery { itemsApi.updateItemUserData(any(), any(), any()) } throws IOException("offline")

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
        }

    @Test
    fun `an item that no longer exists on the server is dropped rather than retried forever`() =
        runTest {
            pending(row(lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(any(), any()) } throws InvalidStatusException(status = 404)

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userDataDao.clearPendingSync(itemUuid, userId, now) }
        }

    @Test
    fun `a row sent before an unreachable one stays sent`() =
        runTest {
            val good = row(lastPlayedDate = now)
            val bad = row(itemId = otherItemUuid, lastPlayedDate = now)
            pending(good, bad)
            coEvery { userLibraryApi.getItem(itemUuid, userId) } returns itemResponse(serverData(null))
            coEvery { userLibraryApi.getItem(otherItemUuid, userId) } throws IOException("offline")

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            // The reachable row is done with; only the failed one comes back next time.
            coVerify(exactly = 1) { userDataDao.clearPendingSync(itemUuid, userId, now) }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(otherItemUuid, any(), any()) }
        }

    @Test
    fun `an unreachable server stops the pass before the next row's request`() =
        runTest {
            pending(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws IOException("offline")

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 0) { userLibraryApi.getItem(otherItemUuid, any()) }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
        }

    @Test
    fun `a server error stops the pass like a transport failure, the row kept`() =
        runTest {
            pending(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 503)

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 0) { userLibraryApi.getItem(otherItemUuid, any()) }
            stored.getValue(itemUuid to userId).toBeSynced shouldBe true
        }

    @Test
    fun `every pending row is visited, oldest first`() =
        runTest {
            pending(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(any(), any()) } returns itemResponse(serverData(null))

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerifyOrder {
                userLibraryApi.getItem(itemUuid, userId)
                userLibraryApi.getItem(otherItemUuid, userId)
            }
        }

    // ---- one identity per drain --------------------------------------------------------------

    @Test
    fun `with rows pending for two identities, only the drained identity's rows reach the server`() =
        runTest {
            pendingForBoth(row(lastPlayedDate = now), row(lastPlayedDate = now, owner = otherIdentity))
            serverUserData(lastPlayedDate = null)

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.getItem(itemUuid, userId) }
            coVerify(exactly = 0) { userLibraryApi.getItem(any(), otherIdentity.userId) }
            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), otherIdentity.userId, any()) }
            coVerify(exactly = 0) { userDataDao.getPendingSync(otherIdentity.serverId, otherIdentity.userId) }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), otherIdentity.userId, any()) }
        }

    @Test
    fun `another identity's row is never abandoned, whatever the current server answers`() =
        runTest {
            pendingForBoth(row(lastPlayedDate = now), row(lastPlayedDate = now, owner = otherIdentity))
            coEvery { userLibraryApi.getItem(any(), any()) } throws InvalidStatusException(status = 404)

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userDataDao.clearPendingSync(itemUuid, userId, now) }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), otherIdentity.userId, any()) }
            coVerify(exactly = 0) { userDataDao.upsert(any()) }
        }

    @Test
    fun `a drain for an identity that is no longer signed in touches nothing`() =
        runTest {
            every { sessionGate.currentIdentity() } returns otherIdentity

            syncer.sync(identity) shouldBe SyncOutcome.IDENTITY_CHANGED

            coVerify(exactly = 0) { userDataDao.getPendingSync(any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.getItem(any(), any()) }
        }

    @Test
    fun `a 404 that arrives after a switch leaves the row pending`() =
        runTest {
            pending(row(lastPlayedDate = now))
            // Drain start, before the request, after the answer.
            every { sessionGate.currentIdentity() } returnsMany listOf(identity, identity, otherIdentity)
            coEvery { userLibraryApi.getItem(any(), any()) } throws InvalidStatusException(status = 404)

            syncer.sync(identity) shouldBe SyncOutcome.IDENTITY_CHANGED

            // That 404 is the other server not knowing the item — not this one having deleted it.
            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.upsert(any()) }
            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
        }

    @Test
    fun `a newer server value that arrives after a switch is not adopted`() =
        runTest {
            pending(row(updatedAt = now.minusSeconds(3_600)))
            every { sessionGate.currentIdentity() } returnsMany listOf(identity, identity, otherIdentity)
            serverUserData(lastPlayedDate = now, playbackPositionTicks = 42L)

            syncer.sync(identity) shouldBe SyncOutcome.IDENTITY_CHANGED

            coVerify(exactly = 0) { userDataDao.upsert(any()) }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
        }

    @Test
    fun `a push answered after a switch neither clears nor abandons the row`() =
        runTest {
            pending(row(lastPlayedDate = now))
            serverUserData(lastPlayedDate = null)
            // Start; around the read; before the push; after the push.
            every { sessionGate.currentIdentity() } returnsMany
                listOf(identity, identity, identity, identity, otherIdentity)
            coEvery { itemsApi.updateItemUserData(any(), any(), any()) } throws InvalidStatusException(status = 404)

            syncer.sync(identity) shouldBe SyncOutcome.IDENTITY_CHANGED

            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
        }

    @Test
    fun `a switch between two rows stops the drain before the next request goes out`() =
        runTest {
            pending(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
            serverUserData(lastPlayedDate = null)
            // Start; the whole first row (read and push, each checked on both sides); then the switch.
            every { sessionGate.currentIdentity() } returnsMany
                listOf(identity, identity, identity, identity, identity, otherIdentity)

            syncer.sync(identity) shouldBe SyncOutcome.IDENTITY_CHANGED

            coVerify(exactly = 1) { userDataDao.clearPendingSync(itemUuid, userId, now) }
            coVerify(exactly = 0) { userLibraryApi.getItem(otherItemUuid, any()) }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(otherItemUuid, any(), any()) }
        }
}
