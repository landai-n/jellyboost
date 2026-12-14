package dev.jellyboost.data.userdata

import android.database.sqlite.SQLiteException
import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.database.TransactionRunner
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.data.cache.RecordingTransactionRunner
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * The write half of local-first: the Room row and the event bus, then a signal to the sender, and never a request.
 * What the sender does with the row is pinned by [UserDataSenderTest] over the same repository.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UserDataRepositoryImplTest {
    private val userDataDao = mockk<UserDataDao>()
    private val sessionRepository = mockk<SessionRepository>()
    private val sender = mockk<UserDataSyncer>(relaxUnitFun = true)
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
            sessionRepository = sessionRepository,
            eventBus = eventBus,
            transactionRunner = runner,
            downloadOwners = mockk(),
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(),
            sender = sender,
        )

    private val repository = repository()

    @BeforeEach
    fun setUp() {
        every { sessionRepository.sessionState } returns MutableStateFlow(loggedIn())

        coEvery { userDataDao.getUserData(any(), any()) } returns null
        coEvery { userDataDao.upsert(any()) } just Runs
    }

    @AfterEach
    fun tearDown() = unmockkAll()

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
            // What the sender then reads and pushes is this row: `UserDataSenderTest` pins the push.
            verify(exactly = 1) { sender.requestSync(identity) }
        }

    // ---- local-first ordering ---------------------------------------------------------------

    @Test
    fun `writes Room with the pending flag, then publishes, then signals the sender`() =
        runTest {
            val stored = slot<UserDataEntity>()
            val order = mutableListOf<String>()
            coEvery { userDataDao.upsert(capture(stored)) } answers { order += "stored" }
            every { sender.requestSync(any()) } answers { order += "signalled" }

            eventBus.changes.test {
                repository.setPlayed(itemId, played = true)

                awaitItem().userData.played shouldBe true
                order shouldBe listOf("stored", "signalled")
                cancelAndIgnoreRemainingEvents()
            }
            stored.captured.toBeSynced shouldBe true
            stored.captured.updatedAt shouldBe now
            stored.captured.itemId shouldBe itemUuid
            stored.captured.userId shouldBe userId
            stored.captured.serverId shouldBe serverId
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

    // ---- setFavorite ------------------------------------------------------------------------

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
            verify(exactly = 0) { sender.requestSync(any()) }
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
            // Nothing stored, so the sender is not even asked.
            verify(exactly = 0) { sender.requestSync(any()) }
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

    // ---- one identity's rows -------------------------------------------------------------------

    // ---- a position the server already holds ------------------------------------------------------

    @Test
    fun `a position a stop report carried is stored and published, owed nothing and sent nowhere`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns storedRow(isFavorite = true)
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            eventBus.changes.test {
                repository.setReportedPosition(itemId, positionTicks = 8L)

                awaitItem().userData.playbackPositionTicks shouldBe 8L
                cancelAndIgnoreRemainingEvents()
            }

            stored.captured.playbackPositionTicks shouldBe 8L
            stored.captured.toBeSynced shouldBe false
            stored.captured.dirtyFields shouldBe 0
            stored.captured.playStateChangedAt shouldBe now
            verify(exactly = 0) { sender.requestSync(any()) }
        }

    @Test
    fun `a reported position clears a tick still owed and keeps the other fields owed`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns
                storedRow().copy(toBeSynced = true, dirtyFields = UserDataEntity.POSITION or UserDataEntity.FAVORITE)
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setReportedPosition(itemId, positionTicks = 8L)

            stored.captured.dirtyFields shouldBe UserDataEntity.FAVORITE
            stored.captured.toBeSynced shouldBe true
        }

    @Test
    fun `a reported position on a row pending since before the mask leaves it pending whole`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns storedRow().copy(toBeSynced = true)
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setReportedPosition(itemId, positionTicks = 8L)

            stored.captured.dirtyFields shouldBe 0
            stored.captured.toBeSynced shouldBe true
        }

    @Test
    fun `a write starts the row's failure count afresh`() =
        runTest {
            coEvery { userDataDao.getUserData(any(), any()) } returns
                storedRow().copy(
                    toBeSynced = true,
                    dirtyFields = UserDataEntity.FAVORITE,
                    syncFailures = 3,
                    syncRetryAfter = now,
                    syncFailingSince = now.minusSeconds(7_200),
                )
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setFavorite(itemId, favorite = true)

            stored.captured.syncFailures shouldBe 0
            stored.captured.syncRetryAfter shouldBe null
            stored.captured.syncFailingSince shouldBe null
        }

    @Test
    fun `a write is stamped with the server of whoever is signed in`() =
        runTest {
            every { sessionRepository.sessionState } returns MutableStateFlow(loggedIn(otherIdentity))
            val stored = slot<UserDataEntity>()
            coEvery { userDataDao.upsert(capture(stored)) } just Runs

            repository.setFavorite(itemId, favorite = true)

            stored.captured.serverId shouldBe otherIdentity.serverId
            stored.captured.userId shouldBe otherIdentity.userId
            coVerify(exactly = 1) { userDataDao.getUserData(itemUuid, otherIdentity.userId) }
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
}
