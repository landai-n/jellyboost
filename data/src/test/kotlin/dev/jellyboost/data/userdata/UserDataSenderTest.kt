package dev.jellyboost.data.userdata

import app.cash.turbine.test
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.database.TransactionRunner
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.data.cache.CacheFixtures
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_A
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_B
import dev.jellyboost.data.cache.CacheFixtures.NOW
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/**
 * What a write leads to on the server, now that one sender sends it: the online write is pushed at once, the
 * offline one is not attempted, a failure is a scheduled retry and never a failed operation, and only the session
 * the row was written under settles it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class UserDataSenderTest : UserDataSenderHarness() {
    private val originalTimeZone: TimeZone = TimeZone.getDefault()

    @BeforeEach
    fun nonUtcZone() {
        // The SDK serialises dates as `value.atZone(systemDefault())`, so only a non-UTC default zone makes a
        // wrong conversion visible.
        TimeZone.setDefault(TimeZone.getTimeZone(TEST_ZONE))
    }

    @AfterEach
    fun restoreZone() = TimeZone.setDefault(originalTimeZone)

    // ---- online: sent at once ------------------------------------------------------------------

    @Test
    fun `a mark-watched committed just before a position tick is not reverted by it, here or on the server`() =
        runTest {
            rows.upsert(
                UserDataEntity(
                    itemId = ITEM,
                    userId = IDENTITY_A.userId,
                    serverId = IDENTITY_A.serverId,
                    updatedAt = NOW,
                ),
            )
            val markWatchedFirst =
                object : TransactionRunner {
                    override suspend fun <T> inTransaction(block: suspend () -> T): T {
                        rows.upsert(rows.row(ITEM, IDENTITY_A).shouldNotBeNull().copy(played = true, toBeSynced = true))
                        return block()
                    }
                }

            val result = repositoryWith(markWatchedFirst).setPosition(ITEM.toString(), positionTicks = 5L)

            result.shouldBeInstanceOf<AppResult.Success<UserData>>().value.played shouldBe true
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().played shouldBe true
            serverNow().played shouldBe true
            serverNow().playbackPositionTicks shouldBe 5L
        }

    @Test
    fun `clears the pending flag once the server accepts the write`() =
        runTest {
            repository.setPlayed(ITEM.toString(), played = true)

            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.toBeSynced shouldBe false
            settled.dirtyFields shouldBe 0
            serverNow().played shouldBe true
            verify(exactly = 0) { syncScheduler.enqueue() }
        }

    @Test
    fun `marking unwatched keeps the resume position and calls the unplayed endpoint`() =
        runTest {
            rows.upsert(syncedRow(played = true, playbackPositionTicks = 12_000_000_000L))
            serverHolds(serverData(played = true, position = 12_000_000_000L, lastPlayed = NOW.minusSeconds(3_600)))

            repository.setPlayed(ITEM.toString(), played = false)

            val stored = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            stored.played shouldBe false
            stored.playbackPositionTicks shouldBe 12_000_000_000L
            coVerify(exactly = 1) { playStateApi.markUnplayedItem(ITEM, IDENTITY_A.userId) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
        }

    /**
     * `datePlayed` as UTC wall-clock time would let the SDK stamp the *device's* offset onto it — 10:00Z goes out
     * as `10:00+02:00` and is stored two hours early.
     */
    @Test
    fun `sends the played date so the server receives the correct instant`() =
        runTest {
            val sent = slot<LocalDateTime>()
            coEvery { playStateApi.markPlayedItem(any(), any(), capture(sent)) } returns userDataResponse()

            repository.setPlayed(ITEM.toString(), played = true)

            sent.captured shouldBe LocalDateTime.ofInstant(NOW, ZoneId.of(TEST_ZONE))
            // What the SDK will actually put on the wire resolves back to the instant stored.
            sent.captured.atZone(ZoneId.of(TEST_ZONE)).toInstant() shouldBe NOW
        }

    @Test
    fun `sends the position write's last-played date as the same instant`() =
        runTest {
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(any(), any(), capture(pushed)) } returns userDataResponse()

            repository.setPosition(ITEM.toString(), positionTicks = 5L)

            pushed.captured.lastPlayedDate
                ?.atZone(ZoneId.of(TEST_ZONE))
                ?.toInstant() shouldBe NOW
        }

    @Test
    fun `favouriting an item writes locally and marks it on the server`() =
        runTest {
            val result = repository.setFavorite(ITEM.toString(), favorite = true)

            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().isFavorite shouldBe true
            (result as AppResult.Success).value.isFavorite shouldBe true
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) }
        }

    @Test
    fun `unfavouriting an item calls the unmark endpoint`() =
        runTest {
            rows.upsert(syncedRow(isFavorite = true))
            serverHolds(serverData(isFavorite = true))

            repository.setFavorite(ITEM.toString(), favorite = false)

            coVerify(exactly = 1) { userLibraryApi.unmarkFavoriteItem(ITEM, IDENTITY_A.userId) }
        }

    @Test
    fun `recording a position pushes the full desired state, not just the position`() =
        runTest {
            rows.upsert(syncedRow(isFavorite = true))
            serverHolds(serverData(isFavorite = true))
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(any(), any(), capture(pushed)) } returns userDataResponse()

            repository.setPosition(ITEM.toString(), positionTicks = 9_000_000_000L)

            pushed.captured.playbackPositionTicks shouldBe 9_000_000_000L
            pushed.captured.isFavorite shouldBe true
            pushed.captured.played shouldBe false
            pushed.captured.lastPlayedDate.shouldNotBeNull()
        }

    @Test
    fun `a write while online still pushes`() =
        runTest {
            repository.setPosition(ITEM.toString(), positionTicks = 5L)

            coVerify(exactly = 1) { itemsApi.updateItemUserData(ITEM, IDENTITY_A.userId, any()) }
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.toBeSynced shouldBe false
            settled.dirtyFields shouldBe 0
        }

    @Test
    fun `an online heart on a row still owing an offline watch sends the watch with it, once each`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPlayed(ITEM.toString(), played = true)
            connection.value = ConnectionState.ONLINE

            repository.setFavorite(ITEM.toString(), favorite = true)

            coVerify(exactly = 1) { playStateApi.markPlayedItem(ITEM, IDENTITY_A.userId, any()) }
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) }
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.toBeSynced shouldBe false
            settled.played shouldBe true
            settled.isFavorite shouldBe true
            verify(exactly = 0) { syncScheduler.enqueue() }
        }

    @Test
    fun `an online write on a row pending since before the mask is sent whole`() =
        runTest {
            rows.upsert(syncedRow().copy(toBeSynced = true))

            repository.setFavorite(ITEM.toString(), favorite = true)

            coVerify(exactly = 1) { playStateApi.markUnplayedItem(ITEM, IDENTITY_A.userId) }
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) }
            coVerify(exactly = 1) { itemsApi.updateItemUserData(ITEM, IDENTITY_A.userId, any()) }
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
        }

    // ---- failures ------------------------------------------------------------------------------

    @Test
    fun `publishes the change on the event bus even when the server push fails`() =
        runTest {
            coEvery { playStateApi.markPlayedItem(any(), any(), any()) } throws IOException("offline")

            eventBus.changes.test {
                val result = repository.setPlayed(ITEM.toString(), played = true)

                val change = awaitItem()
                change.itemId shouldBe ITEM.toString()
                change.userData.played shouldBe true
                // Local-first: the operation succeeded because the change is durable and on screen.
                result.shouldBeInstanceOf<AppResult.Success<*>>()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `keeps the pending flag and enqueues the sync worker when the push fails`() =
        runTest {
            coEvery { playStateApi.markPlayedItem(any(), any(), any()) } throws IOException("offline")

            repository.setPlayed(ITEM.toString(), played = true)

            val owed = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            owed.toBeSynced shouldBe true
            owed.dirtyFields shouldBe (UserDataEntity.PLAYED or UserDataEntity.POSITION)
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    @Test
    fun `a server rejection is still only a scheduled retry, never a failed operation`() =
        runTest {
            coEvery { playStateApi.markPlayedItem(any(), any(), any()) } throws IOException("offline")

            val result = repository.setPlayed(ITEM.toString(), played = true)

            (result as AppResult.Success).value.played shouldBe true
        }

    // ---- offline: the push is not even attempted -----------------------------------------------

    /**
     * Without the guard an offline session fires one doomed request and one warning stack per five-second
     * `setPosition` tick, buying nothing the trigger's next drain would not.
     */
    @Test
    fun `an offline write never touches the network`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK

            repository.setPosition(ITEM.toString(), positionTicks = 5L)

            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.getItem(any(), any()) }
        }

    @Test
    fun `an offline write does not schedule the sync worker per tick`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK

            repository.setPosition(ITEM.toString(), positionTicks = 5L)

            // Redundant: the trigger drains on the OFFLINE -> ONLINE edge and at app start.
            verify(exactly = 0) { syncScheduler.enqueue() }
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe true
        }

    @Test
    fun `an offline write still stores the pending row and publishes it`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_FORCED

            eventBus.changes.test {
                repository.setPosition(ITEM.toString(), positionTicks = 5L)

                val change = awaitItem()
                change.itemId shouldBe ITEM.toString()
                change.userData.playbackPositionTicks shouldBe 5L
                cancelAndIgnoreRemainingEvents()
            }

            val stored = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            stored.toBeSynced shouldBe true
            stored.playbackPositionTicks shouldBe 5L
        }

    @Test
    fun `a skipped offline push is still a successful operation`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_SERVER_UNREACHABLE

            val result = repository.setPosition(ITEM.toString(), positionTicks = 5L)

            // Skipping the push must not invent a failure mode the failing push never had.
            (result as AppResult.Success).value.playbackPositionTicks shouldBe 5L
        }

    // ---- the session the row was written under -------------------------------------------------

    @Test
    fun `a row whose session was left before its push stays pending and is not pushed`() =
        runTest {
            every { sessionGate.currentIdentity() } returns IDENTITY_B

            val result = repository.setPlayed(ITEM.toString(), played = true)

            result.shouldBeInstanceOf<AppResult.Success<UserData>>()
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe true
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    @Test
    fun `a client not yet carrying the session holds the push and schedules the drain`() =
        runTest {
            every { sessionGate.currentIdentity() } returns null

            repository.setPlayed(ITEM.toString(), played = true)

            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    @Test
    fun `a push answered after the session moved does not clear the pending flag`() =
        runTest {
            coEvery { playStateApi.markPlayedItem(any(), any(), any()) } answers {
                current = IDENTITY_B
                userDataResponse()
            }

            repository.setPlayed(ITEM.toString(), played = true)

            coVerify(exactly = 1) { playStateApi.markPlayedItem(any(), any(), any()) }
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe true
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    @Test
    fun `a push answered after a switch away and back does not clear the pending flag`() =
        runTest {
            // A → B → A: the same account again, but not the session the push went out under.
            current = IDENTITY_A.copy(generation = 1)
            coEvery { playStateApi.markPlayedItem(any(), any(), any()) } answers {
                current = IDENTITY_A.copy(generation = 2)
                userDataResponse()
            }

            repository.setPlayed(ITEM.toString(), played = true)

            coVerify(exactly = 1) { playStateApi.markPlayedItem(any(), any(), any()) }
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe true
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    // ---- helpers -------------------------------------------------------------------------------

    private fun repositoryWith(runner: TransactionRunner) =
        UserDataRepositoryImpl(
            userDataDao = rows,
            sessionRepository = sessionRepository,
            eventBus = eventBus,
            transactionRunner = runner,
            downloadOwners = DownloadOwners(downloadDao, itemDao, CacheFixtures.mapper),
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(),
            sender = syncer,
        )

    private fun syncedRow(
        played: Boolean = false,
        isFavorite: Boolean = false,
        playbackPositionTicks: Long = 0L,
    ) = UserDataEntity(
        itemId = ITEM,
        userId = IDENTITY_A.userId,
        serverId = IDENTITY_A.serverId,
        played = played,
        isFavorite = isFavorite,
        playbackPositionTicks = playbackPositionTicks,
        updatedAt = NOW.minusSeconds(60),
    )

    private companion object {
        /** A fixed non-UTC zone with a non-zero offset all year round. */
        const val TEST_ZONE = "Europe/Paris"
    }
}
