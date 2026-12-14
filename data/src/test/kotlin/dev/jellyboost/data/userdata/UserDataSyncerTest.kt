package dev.jellyboost.data.userdata

import app.cash.turbine.test
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.session.SessionGate
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.Response
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.api.operations.ItemsApi
import org.jellyfin.sdk.api.operations.PlayStateApi
import org.jellyfin.sdk.api.operations.UserLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import java.util.UUID

/**
 * The most-recent-wins decision matrix — what happens on reconnect to the row an airplane-mode
 * session left pending. Every branch has its own test.
 *
 * The test zone is deliberately non-UTC: the SDK's `LocalDateTime` fields serialise through
 * `ZoneId.systemDefault()`, so a comparison treating them as UTC is silently wrong by the device's
 * offset.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UserDataSyncerTest {
    private val userDataDao = mockk<UserDataDao>()
    private val apiClient = mockk<ApiClient>()
    private val playStateApi = mockk<PlayStateApi>()
    private val userLibraryApi = mockk<UserLibraryApi>()
    private val itemsApi = mockk<ItemsApi>()
    private val eventBus = UserDataEventBus()
    private val sessionGate = mockk<SessionGate>()

    private val userId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val serverId = UUID.fromString("44444444-4444-4444-4444-444444444444")
    private val identity = SessionIdentity(serverId = serverId, userId = userId)

    /** Another account on another server, holding a pending row for the **same** item id. */
    private val otherIdentity =
        SessionIdentity(
            serverId = UUID.fromString("55555555-5555-5555-5555-555555555555"),
            userId = UUID.fromString("66666666-6666-6666-6666-666666666666"),
        )
    private val itemUuid = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val otherItemUuid = UUID.fromString("33333333-3333-3333-3333-333333333333")

    private val now: Instant = Instant.parse("2026-07-29T10:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    private val syncer =
        UserDataSyncer(
            userDataDao = userDataDao,
            apiClient = apiClient,
            sessionGate = sessionGate,
            eventBus = eventBus,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    private val originalTimeZone: TimeZone = TimeZone.getDefault()

    @BeforeEach
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone(TEST_ZONE))
        mockkStatic("org.jellyfin.sdk.api.client.extensions.ApiClientExtensionsKt")
        every { apiClient.playStateApi } returns playStateApi
        every { apiClient.userLibraryApi } returns userLibraryApi
        every { apiClient.itemsApi } returns itemsApi
        every { sessionGate.currentIdentity() } returns identity

        coEvery { userDataDao.upsert(any()) } just Runs
        coEvery { userDataDao.clearPendingSync(any(), any(), any()) } returns 1
        coEvery { playStateApi.markPlayedItem(any(), any(), any()) } returns userDataResponse()
        coEvery { playStateApi.markUnplayedItem(any(), any()) } returns userDataResponse()
        coEvery { userLibraryApi.markFavoriteItem(any(), any()) } returns userDataResponse()
        coEvery { userLibraryApi.unmarkFavoriteItem(any(), any()) } returns userDataResponse()
        coEvery { itemsApi.updateItemUserData(any(), any(), any()) } returns userDataResponse()
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
        TimeZone.setDefault(originalTimeZone)
    }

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
    fun `one unreachable row does not hold back the others`() =
        runTest {
            val good = row(lastPlayedDate = now)
            val bad = row(itemId = otherItemUuid, lastPlayedDate = now)
            coEvery { userDataDao.getPendingSync(serverId, userId) } returns listOf(good, bad)
            coEvery { userLibraryApi.getItem(itemUuid, userId) } returns itemResponse(serverData(null))
            coEvery { userLibraryApi.getItem(otherItemUuid, userId) } throws IOException("offline")

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            // The reachable row is done with; only the failed one comes back next time.
            coVerify(exactly = 1) { userDataDao.clearPendingSync(itemUuid, userId, now) }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(otherItemUuid, any(), any()) }
        }

    @Test
    fun `every pending row is visited, oldest first`() =
        runTest {
            coEvery { userDataDao.getPendingSync(serverId, userId) } returns
                listOf(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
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

    // ---- helpers ----------------------------------------------------------------------------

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
                userDataDao.clearPendingSync(itemUuid, userId, now)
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
                userDataDao.clearPendingSync(itemUuid, userId, earlier)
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

    private fun pending(vararg rows: UserDataEntity) {
        coEvery { userDataDao.getPendingSync(serverId, userId) } returns rows.toList()
    }

    /** Answers each identity with its own rows only, as the `serverId`/`userId` predicate does. */
    private fun pendingForBoth(vararg rows: UserDataEntity) {
        coEvery { userDataDao.getPendingSync(any(), any()) } answers {
            rows.filter { it.serverId == firstArg<UUID>() && it.userId == secondArg<UUID>() }
        }
    }

    private fun serverUserData(
        lastPlayedDate: Instant?,
        playbackPositionTicks: Long = 0L,
        played: Boolean = false,
        isFavorite: Boolean = false,
    ) {
        coEvery { userLibraryApi.getItem(any(), any()) } returns
            itemResponse(
                serverData(
                    lastPlayedDate = lastPlayedDate,
                    playbackPositionTicks = playbackPositionTicks,
                    played = played,
                    isFavorite = isFavorite,
                ),
            )
    }

    private fun serverData(
        lastPlayedDate: Instant?,
        playbackPositionTicks: Long = 0L,
        played: Boolean = false,
        isFavorite: Boolean = false,
    ) = UserItemDataDto(
        playbackPositionTicks = playbackPositionTicks,
        playCount = 0,
        isFavorite = isFavorite,
        played = played,
        key = "key",
        itemId = itemUuid,
        // Written the way the SDK's zone-aware serializer would have deserialised it.
        lastPlayedDate = lastPlayedDate?.let { LocalDateTime.ofInstant(it, ZoneId.of(TEST_ZONE)) },
    )

    @Suppress("LongParameterList")
    private fun row(
        itemId: UUID = itemUuid,
        played: Boolean = false,
        isFavorite: Boolean = false,
        playbackPositionTicks: Long = 0L,
        lastPlayedDate: Instant? = null,
        updatedAt: Instant = now,
        owner: SessionIdentity = identity,
    ) = UserDataEntity(
        itemId = itemId,
        userId = owner.userId,
        serverId = owner.serverId,
        played = played,
        isFavorite = isFavorite,
        playbackPositionTicks = playbackPositionTicks,
        lastPlayedDate = lastPlayedDate,
        toBeSynced = true,
        updatedAt = updatedAt,
    )

    private fun itemResponse(userData: UserItemDataDto?) =
        Response(
            content = BaseItemDto(id = itemUuid, type = BaseItemKind.MOVIE, userData = userData),
            status = 200,
            headers = emptyMap(),
        )

    private fun userDataResponse() =
        Response(
            content = serverData(lastPlayedDate = null),
            status = 200,
            headers = emptyMap(),
        )

    private companion object {
        /** A fixed non-UTC zone with a non-zero offset all year round. */
        const val TEST_ZONE = "Europe/Paris"
    }
}
