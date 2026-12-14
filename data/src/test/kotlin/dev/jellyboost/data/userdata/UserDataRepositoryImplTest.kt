package dev.jellyboost.data.userdata

import android.database.sqlite.SQLiteException
import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.database.TransactionRunner
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.session.SessionGate
import dev.jellyboost.data.cache.RecordingTransactionRunner
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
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
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.Response
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.api.operations.ItemsApi
import org.jellyfin.sdk.api.operations.PlayStateApi
import org.jellyfin.sdk.api.operations.UserLibraryApi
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
 * The promise pinned here: the Room row and the event bus come first, the push is best effort, and a
 * failed push leaves `toBeSynced` set and schedules a retry.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UserDataRepositoryImplTest {
    private val userDataDao = mockk<UserDataDao>()
    private val apiClient = mockk<ApiClient>()
    private val playStateApi = mockk<PlayStateApi>()
    private val userLibraryApi = mockk<UserLibraryApi>()
    private val itemsApi = mockk<ItemsApi>()
    private val sessionRepository = mockk<SessionRepository>()
    private val sessionGate = mockk<SessionGate>()
    private val syncScheduler = mockk<UserDataSyncScheduler>(relaxUnitFun = true)
    private val connectionState = mockk<ConnectionStateProvider>()
    private val state = MutableStateFlow(ConnectionState.ONLINE)
    private val eventBus = UserDataEventBus()

    private val userId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val serverId = UUID.fromString("44444444-4444-4444-4444-444444444444")
    private val identity = SessionIdentity(serverId = serverId, userId = userId)
    private val otherIdentity =
        SessionIdentity(
            serverId = UUID.fromString("55555555-5555-5555-5555-555555555555"),
            userId = UUID.fromString("66666666-6666-6666-6666-666666666666"),
        )
    private val itemUuid = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val itemId = itemUuid.toString()
    private val now = Instant.parse("2026-07-28T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val transactionRunner = RecordingTransactionRunner()

    private fun repository(runner: TransactionRunner = transactionRunner) =
        UserDataRepositoryImpl(
            userDataDao = userDataDao,
            apiClient = apiClient,
            sessionRepository = sessionRepository,
            sessionGate = sessionGate,
            eventBus = eventBus,
            syncScheduler = syncScheduler,
            connectionState = connectionState,
            transactionRunner = runner,
            downloadOwners = mockk(),
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    private val repository = repository()

    private val originalTimeZone: TimeZone = TimeZone.getDefault()

    @BeforeEach
    fun setUp() {
        // The SDK serialises dates as `value.atZone(systemDefault())`, so only a non-UTC default
        // zone makes a wrong conversion visible.
        TimeZone.setDefault(TimeZone.getTimeZone(TEST_ZONE))
        mockkStatic("org.jellyfin.sdk.api.client.extensions.ApiClientExtensionsKt")
        every { apiClient.playStateApi } returns playStateApi
        every { apiClient.userLibraryApi } returns userLibraryApi
        every { apiClient.itemsApi } returns itemsApi

        every { sessionRepository.sessionState } returns MutableStateFlow(loggedIn())
        every { sessionGate.currentIdentity() } returns identity
        every { connectionState.state } returns state

        coEvery { userDataDao.getUserData(any(), any()) } returns null
        coEvery { userDataDao.getPendingRow(any(), any()) } returns null
        coEvery { userDataDao.upsert(any()) } just Runs
        coEvery { userDataDao.clearPendingSync(any(), any(), any()) } returns 1
        coEvery { userDataDao.settlePushedFields(any(), any(), any(), any(), any(), any()) } returns 1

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

    // ---- the local write is atomic -------------------------------------------------------------

    @Test
    fun `the read, the edit and the write of one operation are a single transaction`() =
        runTest {
            // `PlaybackReporter` rewrites the whole row every five seconds; without one
            // transaction a "mark watched" landing mid-tick is reverted locally *and* pushed to the
            // server as `played = false`.
            val depths = mutableListOf<Int>()
            coEvery { userDataDao.getUserData(any(), any()) } answers {
                depths += transactionRunner.depth
                null
            }
            coEvery { userDataDao.upsert(any()) } answers { depths += transactionRunner.depth }

            repository.setPosition(itemId, positionTicks = 5L)

            transactionRunner.opened shouldBe 1
            // A zero on either side is the race.
            depths shouldBe listOf(1, 1)
        }

    @Test
    fun `a mark-watched committed just before a position tick is not reverted by it`() =
        runTest {
            // The competing write commits while the tick still waits for the transaction, so the
            // tick's *read* must be the one inside the block.
            var stored = UserDataEntity(itemId = itemUuid, userId = userId, serverId = serverId, updatedAt = now)
            coEvery { userDataDao.getUserData(itemUuid, userId) } answers { stored }
            coEvery { userDataDao.upsert(any()) } answers { stored = firstArg() }

            val markWatchedFirst =
                object : TransactionRunner {
                    override suspend fun <T> inTransaction(block: suspend () -> T): T {
                        stored = stored.copy(played = true, toBeSynced = true)
                        return block()
                    }
                }

            val result = repository(markWatchedFirst).setPosition(itemId, positionTicks = 5L)

            result.shouldBeInstanceOf<AppResult.Success<UserData>>().value.played shouldBe true
            stored.played shouldBe true
            stored.playbackPositionTicks shouldBe 5L
            pushedState().played shouldBe true
        }

    private fun pushedState(): UpdateUserItemDataDto {
        val pushed = slot<UpdateUserItemDataDto>()
        coVerify { itemsApi.updateItemUserData(any(), any(), capture(pushed)) }
        return pushed.captured
    }

    // ---- local-first ordering ---------------------------------------------------------------

    @Test
    fun `writes Room with the pending flag before it touches the server`() =
        runTest {
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setPlayed(itemId, played = true)

            coVerifyOrder {
                userDataDao.upsert(any())
                playStateApi.markPlayedItem(any(), any(), any())
            }
            stored.captured.toBeSynced shouldBe true
            stored.captured.updatedAt shouldBe now
            stored.captured.itemId shouldBe itemUuid
            stored.captured.userId shouldBe userId
            stored.captured.serverId shouldBe serverId
        }

    @Test
    fun `publishes the change on the event bus even when the server push fails`() =
        runTest {
            coEvery { playStateApi.markPlayedItem(any(), any(), any()) } throws IOException("offline")

            eventBus.changes.test {
                val result = repository.setPlayed(itemId, played = true)

                val change = awaitItem()
                change.itemId shouldBe itemId
                change.userData.played shouldBe true
                // Local-first: the operation succeeded because the change is durable and on screen.
                result.shouldBeInstanceOf<AppResult.Success<*>>()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `clears the pending flag once the server accepts the write`() =
        runTest {
            repository.setPlayed(itemId, played = true)

            // The fields it sent, against the stamps it sent them at: a newer write of either stays owed.
            coVerify(exactly = 1) {
                userDataDao.settlePushedFields(
                    itemUuid,
                    userId,
                    UserDataEntity.PLAYED or UserDataEntity.POSITION,
                    now,
                    now,
                    null,
                )
            }
            verify(exactly = 0) { syncScheduler.enqueue() }
        }

    @Test
    fun `keeps the pending flag and enqueues the sync worker when the push fails`() =
        runTest {
            coEvery { playStateApi.markPlayedItem(any(), any(), any()) } throws IOException("offline")

            repository.setPlayed(itemId, played = true)

            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.settlePushedFields(any(), any(), any(), any(), any(), any()) }
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    @Test
    fun `a server rejection is still only a scheduled retry, never a failed operation`() =
        runTest {
            coEvery { playStateApi.markPlayedItem(any(), any(), any()) } throws IOException("offline")

            val result = repository.setPlayed(itemId, played = true)

            (result as AppResult.Success).value.played shouldBe true
        }

    // ---- setPlayed --------------------------------------------------------------------------

    @Test
    fun `marking watched clears the resume position and stamps the played date`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns
                storedRow(playbackPositionTicks = 12_000_000_000L)
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            val result = repository.setPlayed(itemId, played = true)

            stored.captured.played shouldBe true
            stored.captured.playbackPositionTicks shouldBe 0L
            stored.captured.lastPlayedDate shouldBe now
            (result as AppResult.Success).value.playbackPositionTicks shouldBe 0L
        }

    @Test
    fun `marking unwatched keeps the resume position and calls the unplayed endpoint`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns
                storedRow(played = true, playbackPositionTicks = 12_000_000_000L)
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setPlayed(itemId, played = false)

            stored.captured.played shouldBe false
            stored.captured.playbackPositionTicks shouldBe 12_000_000_000L
            coVerify(exactly = 1) { playStateApi.markUnplayedItem(itemUuid, userId) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
        }

    /**
     * `datePlayed` as UTC wall-clock time would let the SDK stamp the *device's* offset onto it —
     * 10:00Z goes out as `10:00+02:00` and is stored two hours early.
     */
    @Test
    fun `sends the played date so the server receives the correct instant`() =
        runTest {
            val sent = slot<LocalDateTime>()
            coEvery { playStateApi.markPlayedItem(any(), any(), capture(sent)) } returns userDataResponse()

            repository.setPlayed(itemId, played = true)

            sent.captured shouldBe LocalDateTime.ofInstant(now, ZoneId.of(TEST_ZONE))
            // What the SDK will actually put on the wire resolves back to the instant we stored.
            sent.captured.atZone(ZoneId.of(TEST_ZONE)).toInstant() shouldBe now
        }

    @Test
    fun `sends the position write's last-played date as the same instant`() =
        runTest {
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(any(), any(), capture(pushed)) } returns userDataResponse()

            repository.setPosition(itemId, positionTicks = 5L)

            pushed.captured.lastPlayedDate
                ?.atZone(ZoneId.of(TEST_ZONE))
                ?.toInstant() shouldBe now
        }

    // ---- setFavorite ------------------------------------------------------------------------

    @Test
    fun `favouriting an item writes locally and marks it on the server`() =
        runTest {
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            val result = repository.setFavorite(itemId, favorite = true)

            stored.captured.isFavorite shouldBe true
            (result as AppResult.Success).value.isFavorite shouldBe true
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(itemUuid, userId) }
        }

    @Test
    fun `unfavouriting an item calls the unmark endpoint`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns storedRow(isFavorite = true)

            repository.setFavorite(itemId, favorite = false)

            coVerify(exactly = 1) { userLibraryApi.unmarkFavoriteItem(itemUuid, userId) }
        }

    @Test
    fun `a favourite toggle leaves the watched state alone`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns
                storedRow(played = true, playbackPositionTicks = 42L)
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setFavorite(itemId, favorite = true)

            stored.captured.played shouldBe true
            stored.captured.playbackPositionTicks shouldBe 42L
        }

    // ---- setPosition ------------------------------------------------------------------------

    @Test
    fun `recording a position pushes the full desired state, not just the position`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns storedRow(isFavorite = true)
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(any(), any(), capture(pushed)) } returns userDataResponse()

            repository.setPosition(itemId, positionTicks = 9_000_000_000L)

            pushed.captured.playbackPositionTicks shouldBe 9_000_000_000L
            pushed.captured.isFavorite shouldBe true
            pushed.captured.played shouldBe false
            pushed.captured.lastPlayedDate.shouldNotBeNull()
        }

    @Test
    fun `a negative position is clamped to zero`() =
        runTest {
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setPosition(itemId, positionTicks = -1L)

            stored.captured.playbackPositionTicks shouldBe 0L
        }

    // ---- failure modes ----------------------------------------------------------------------

    @Test
    fun `refuses to write anything when no one is signed in`() =
        runTest {
            every { sessionRepository.sessionState } returns MutableStateFlow(SessionState.LoggedOut)

            val result = repository.setPlayed(itemId, played = true)

            (result as AppResult.Failure).error.shouldBeInstanceOf<AppError.Unauthorized>()
            coVerify(exactly = 0) { userDataDao.upsert(any()) }
        }

    @Test
    fun `reports a malformed item id as NotFound`() =
        runTest {
            val result = repository.setFavorite("not-a-uuid", favorite = true)

            (result as AppResult.Failure).error.shouldBeInstanceOf<AppError.NotFound>()
            coVerify(exactly = 0) { userDataDao.upsert(any()) }
        }

    @Test
    fun `a failed local write is a Storage failure and publishes nothing`() =
        runTest {
            coEvery { userDataDao.upsert(any()) } throws SQLiteException("disk full")

            eventBus.changes.test {
                val result = repository.setPlayed(itemId, played = true)

                (result as AppResult.Failure).error.shouldBeInstanceOf<AppError.Storage>()
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
        }

    /**
     * A cancelled write has written nothing, so `AppError.Storage` would claim the disk failed — and
     * swallow the cancellation the parent job is owed.
     */
    @Test
    fun `a cancelled local write propagates instead of being reported as a storage failure`() =
        runTest {
            coEvery { userDataDao.upsert(any()) } throws CancellationException("scope cancelled")

            shouldThrow<CancellationException> { repository.setPlayed(itemId, played = true) }
        }

    @Test
    fun `a cancelled pending-flag clear propagates instead of being swallowed as best effort`() =
        runTest {
            // Best effort — the row stays pending — but not to the point of eating a cancellation.
            coEvery { userDataDao.settlePushedFields(any(), any(), any(), any(), any(), any()) } throws
                CancellationException("scope cancelled")

            shouldThrow<CancellationException> { repository.setPlayed(itemId, played = true) }
        }

    @Test
    fun `edits the stored row rather than replacing it`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns
                storedRow(played = true, isFavorite = true, playbackPositionTicks = 7L)
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setPosition(itemId, positionTicks = 8L)

            stored.captured.played shouldBe true
            stored.captured.isFavorite shouldBe true
            stored.captured.playbackPositionTicks shouldBe 8L
        }

    // ---- which fields a write changed ------------------------------------------------------------

    @Test
    fun `a write on a synced row records only the fields it changed`() =
        runTest {
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setPosition(itemId, positionTicks = 5L)
            stored.captured.dirtyFields shouldBe UserDataEntity.POSITION

            repository.setFavorite(itemId, favorite = true)
            stored.captured.dirtyFields shouldBe UserDataEntity.FAVORITE

            repository.setPlayed(itemId, played = true)
            stored.captured.dirtyFields shouldBe (UserDataEntity.PLAYED or UserDataEntity.POSITION)

            repository.setPlayed(itemId, played = false)
            stored.captured.dirtyFields shouldBe UserDataEntity.PLAYED
        }

    @Test
    fun `a played or position write stamps the play state, a heart leaves the stamp as it was`() =
        runTest {
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setFavorite(itemId, favorite = true)
            stored.captured.playStateChangedAt shouldBe null
            repository.setPosition(itemId, positionTicks = 5L)
            stored.captured.playStateChangedAt shouldBe now

            val earlier = now.minusSeconds(600)
            coEvery { userDataDao.getUserData(any(), any()) } returns storedRow().copy(playStateChangedAt = earlier)
            repository.setFavorite(itemId, favorite = true)
            stored.captured.playStateChangedAt shouldBe earlier
            // Unwatched leaves `lastPlayedDate` alone; the stamp still moves.
            repository.setPlayed(itemId, played = false)
            stored.captured.playStateChangedAt shouldBe now
        }

    @Test
    fun `a write on a pending row adds its fields to the ones still owed`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns
                storedRow().copy(toBeSynced = true, dirtyFields = UserDataEntity.POSITION)
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setFavorite(itemId, favorite = true)

            stored.captured.dirtyFields shouldBe (UserDataEntity.POSITION or UserDataEntity.FAVORITE)
        }

    @Test
    fun `a pending row written before the mask existed stays a whole-row push`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns storedRow().copy(toBeSynced = true)
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setFavorite(itemId, favorite = true)

            stored.captured.dirtyFields shouldBe 0
        }

    @Test
    fun `an online heart on a row still owing an offline watch settles the heart alone`() =
        runTest {
            val owing =
                storedRow(played = true)
                    .copy(toBeSynced = true, dirtyFields = UserDataEntity.PLAYED or UserDataEntity.POSITION)
            coEvery { userDataDao.getUserData(any(), any()) } returns owing
            // Still owes the watch once the heart is settled.
            coEvery { userDataDao.getPendingRow(any(), any()) } returns owing

            repository.setFavorite(itemId, favorite = true)

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(itemUuid, userId) }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
            coVerify(exactly = 1) {
                userDataDao.settlePushedFields(itemUuid, userId, UserDataEntity.FAVORITE, null, null, now)
            }
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    @Test
    fun `an online write on a row pending since before the mask leaves it pending whole for the drain`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns storedRow().copy(toBeSynced = true)

            repository.setFavorite(itemId, favorite = true)

            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.settlePushedFields(any(), any(), any(), any(), any(), any()) }
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    // ---- offline: the push is not even attempted ----------------------------------------------

    /**
     * Without the guard an offline session fires one doomed request and one warning stack per
     * five-second `setPosition` tick, buying nothing the trigger's next drain would not.
     *
     * Every *other* test here leaves the fixture at [ConnectionState.ONLINE], which pins the online
     * branch as unchanged.
     */
    @Test
    fun `an offline write never touches the network`() =
        runTest {
            state.value = ConnectionState.OFFLINE_NO_NETWORK

            repository.setPosition(itemId, positionTicks = 5L)

            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
        }

    @Test
    fun `an offline write does not schedule the sync worker per tick`() =
        runTest {
            state.value = ConnectionState.OFFLINE_NO_NETWORK

            repository.setPosition(itemId, positionTicks = 5L)

            // Redundant: the trigger drains on the OFFLINE -> ONLINE edge and at app start.
            verify(exactly = 0) { syncScheduler.enqueue() }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.settlePushedFields(any(), any(), any(), any(), any(), any()) }
        }

    @Test
    fun `an offline write still stores the pending row and publishes it`() =
        runTest {
            state.value = ConnectionState.OFFLINE_FORCED
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            eventBus.changes.test {
                repository.setPosition(itemId, positionTicks = 5L)

                val change = awaitItem()
                change.itemId shouldBe itemId
                change.userData.playbackPositionTicks shouldBe 5L
                cancelAndIgnoreRemainingEvents()
            }

            coVerify(exactly = 1) { userDataDao.upsert(any()) }
            stored.captured.toBeSynced shouldBe true
            stored.captured.playbackPositionTicks shouldBe 5L
        }

    @Test
    fun `a skipped offline push is still a successful operation`() =
        runTest {
            state.value = ConnectionState.OFFLINE_SERVER_UNREACHABLE

            val result = repository.setPosition(itemId, positionTicks = 5L)

            // Skipping the push must not invent a failure mode the failing push never had.
            (result as AppResult.Success).value.playbackPositionTicks shouldBe 5L
        }

    @Test
    fun `a write while online still pushes`() =
        runTest {
            state.value = ConnectionState.ONLINE

            repository.setPosition(itemId, positionTicks = 5L)

            coVerify(exactly = 1) { itemsApi.updateItemUserData(itemUuid, userId, any()) }
            coVerify(exactly = 1) {
                userDataDao.settlePushedFields(itemUuid, userId, UserDataEntity.POSITION, null, now, null)
            }
        }

    // ---- one identity's rows -------------------------------------------------------------------

    @Test
    fun `a write is stamped with the server of whoever is signed in`() =
        runTest {
            every { sessionRepository.sessionState } returns MutableStateFlow(loggedIn(otherIdentity))
            every { sessionGate.currentIdentity() } returns otherIdentity
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setFavorite(itemId, favorite = true)

            stored.captured.serverId shouldBe otherIdentity.serverId
            stored.captured.userId shouldBe otherIdentity.userId
            coVerify(exactly = 1) { userDataDao.getUserData(itemUuid, otherIdentity.userId) }
        }

    @Test
    fun `a row whose session was left before its push stays pending and is not pushed`() =
        runTest {
            every { sessionGate.currentIdentity() } returns otherIdentity

            val result = repository.setPlayed(itemId, played = true)

            result.shouldBeInstanceOf<AppResult.Success<UserData>>()
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.settlePushedFields(any(), any(), any(), any(), any(), any()) }
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    @Test
    fun `a client not yet carrying the session holds the push and schedules the drain`() =
        runTest {
            every { sessionGate.currentIdentity() } returns null

            repository.setPlayed(itemId, played = true)

            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    @Test
    fun `a push answered after the session moved does not clear the pending flag`() =
        runTest {
            every { sessionGate.currentIdentity() } returnsMany listOf(identity, otherIdentity)

            repository.setPlayed(itemId, played = true)

            coVerify(exactly = 1) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.settlePushedFields(any(), any(), any(), any(), any(), any()) }
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    @Test
    fun `a push answered after a switch away and back does not clear the pending flag`() =
        runTest {
            // A → B → A: the same account again, but not the session the push went out under.
            every { sessionGate.currentIdentity() } returnsMany
                listOf(identity.copy(generation = 1), identity.copy(generation = 2))

            repository.setPlayed(itemId, played = true)

            coVerify(exactly = 1) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.clearPendingSync(any(), any(), any()) }
            coVerify(exactly = 0) { userDataDao.settlePushedFields(any(), any(), any(), any(), any(), any()) }
            verify(exactly = 1) { syncScheduler.enqueue() }
        }

    // ---- helpers ----------------------------------------------------------------------------

    private fun loggedIn(owner: SessionIdentity = identity) =
        SessionState.LoggedIn(
            serverId = owner.serverId,
            userId = owner.userId,
            userName = "casey",
            serverName = "home",
            serverVersion = "10.11.0",
        )

    private fun storedRow(
        played: Boolean = false,
        isFavorite: Boolean = false,
        playbackPositionTicks: Long = 0L,
    ) = UserDataEntity(
        itemId = itemUuid,
        userId = userId,
        serverId = serverId,
        played = played,
        isFavorite = isFavorite,
        playbackPositionTicks = playbackPositionTicks,
        updatedAt = now.minusSeconds(60),
    )

    private companion object {
        /** A fixed non-UTC zone with a non-zero offset all year round. */
        const val TEST_ZONE = "Europe/Paris"
    }

    private fun userDataResponse() =
        Response(
            content =
                UserItemDataDto(
                    playbackPositionTicks = 0L,
                    playCount = 0,
                    isFavorite = false,
                    played = false,
                    key = "key",
                    itemId = itemUuid,
                ),
            status = 200,
            headers = emptyMap(),
        )
}
