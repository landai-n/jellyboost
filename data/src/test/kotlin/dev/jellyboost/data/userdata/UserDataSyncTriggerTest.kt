package dev.jellyboost.data.userdata

import android.database.sqlite.SQLiteException
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_A
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_B
import io.kotest.assertions.throwables.shouldThrow
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The moments nothing else can enqueue the drain: a cold start with rows pending, connectivity
 * coming back — airplane-mode positions reach the server only via the second — and a switch to an
 * account whose rows are still pending.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UserDataSyncTriggerTest {
    private val connectionState = mockk<ConnectionStateProvider>()
    private val state = MutableStateFlow(ConnectionState.ONLINE)
    private val userDataDao = mockk<UserDataDao>()
    private val scheduler = mockk<UserDataSyncScheduler>(relaxUnitFun = true)
    private val sessionRepository = mockk<SessionRepository>()
    private val session = MutableStateFlow<SessionState>(loggedIn(IDENTITY_A))

    @BeforeEach
    fun setUp() {
        every { connectionState.state } returns state
        every { sessionRepository.sessionState } returns session
        coEvery { userDataDao.countPendingSync(any(), any()) } returns 0
    }

    @Test
    fun `an app start with pending rows schedules a drain`() =
        runTest {
            coEvery { userDataDao.countPendingSync(A_SERVER, A_USER) } returns 3

            trigger().start()
            runCurrent()

            // The state flow replays its current value, so the first collection *is* the app-start
            // check.
            coVerify(exactly = 1) { scheduler.enqueueReplacingParked() }
        }

    @Test
    fun `an app start with nothing pending schedules nothing`() =
        runTest {
            trigger().start()
            runCurrent()

            coVerify(exactly = 0) { scheduler.enqueueReplacingParked() }
        }

    @Test
    fun `coming back online with pending rows schedules a drain`() =
        runTest {
            state.value = ConnectionState.OFFLINE_NO_NETWORK
            trigger().start()
            runCurrent()
            coEvery { userDataDao.countPendingSync(A_SERVER, A_USER) } returns 1

            state.value = ConnectionState.ONLINE
            runCurrent()

            coVerify(exactly = 1) { scheduler.enqueueReplacingParked() }
            // KEEP would leave a worker parked in an earlier outage's backoff in charge of these rows.
            verify(exactly = 0) { scheduler.enqueue() }
        }

    @Test
    fun `going offline schedules nothing`() =
        runTest {
            coEvery { userDataDao.countPendingSync(A_SERVER, A_USER) } returns 1
            trigger().start()
            runCurrent()

            state.value = ConnectionState.OFFLINE_FORCED
            runCurrent()

            coVerify(exactly = 1) { scheduler.enqueueReplacingParked() }
        }

    @Test
    fun `swapping between two offline reasons does not re-trigger`() =
        runTest {
            coEvery { userDataDao.countPendingSync(A_SERVER, A_USER) } returns 1
            state.value = ConnectionState.OFFLINE_NO_NETWORK
            trigger().start()
            runCurrent()

            state.value = ConnectionState.OFFLINE_SERVER_UNREACHABLE
            runCurrent()

            coVerify(exactly = 0) { scheduler.enqueueReplacingParked() }
        }

    @Test
    fun `starting twice does not double the watch`() =
        runTest {
            coEvery { userDataDao.countPendingSync(A_SERVER, A_USER) } returns 1
            val trigger = trigger()

            trigger.start()
            trigger.start()
            runCurrent()

            coVerify(exactly = 1) { scheduler.enqueueReplacingParked() }
        }

    @Test
    fun `a failing count is not allowed to bring the app down at startup`() =
        runTest {
            coEvery { userDataDao.countPendingSync(A_SERVER, A_USER) } throws SQLiteException("disk")

            trigger().start()
            runCurrent()

            coVerify(exactly = 0) { scheduler.enqueueReplacingParked() }
        }

    /**
     * A cancelled application scope arrives here as a `CancellationException`; treating it as "could
     * not count" logs a warning for an ordinary shutdown and runs on inside a cancelled coroutine.
     */
    @Test
    fun `a cancelled count propagates rather than being logged as a failure`() =
        runTest {
            coEvery { userDataDao.countPendingSync(A_SERVER, A_USER) } throws CancellationException("scope cancelled")

            shouldThrow<CancellationException> { trigger().enqueueIfPending(IDENTITY_A) }

            coVerify(exactly = 0) { scheduler.enqueueReplacingParked() }
        }

    // ---- one identity's rows ------------------------------------------------------------------

    @Test
    fun `only the signed-in identity's pending rows schedule a drain`() =
        runTest {
            coEvery { userDataDao.countPendingSync(IDENTITY_B.serverId, IDENTITY_B.userId) } returns 5

            trigger().start()
            runCurrent()

            coVerify(exactly = 0) { scheduler.enqueueReplacingParked() }
            coVerify(exactly = 0) { userDataDao.countPendingSync(IDENTITY_B.serverId, IDENTITY_B.userId) }
        }

    @Test
    fun `switching to an account with pending rows while online schedules its drain`() =
        runTest {
            coEvery { userDataDao.countPendingSync(IDENTITY_B.serverId, IDENTITY_B.userId) } returns 2
            trigger().start()
            runCurrent()

            session.value = loggedIn(IDENTITY_B)
            runCurrent()

            coVerify(exactly = 1) { scheduler.enqueueReplacingParked() }
        }

    @Test
    fun `a switch made offline waits for the network`() =
        runTest {
            coEvery { userDataDao.countPendingSync(IDENTITY_B.serverId, IDENTITY_B.userId) } returns 2
            state.value = ConnectionState.OFFLINE_NO_NETWORK
            trigger().start()
            runCurrent()

            session.value = loggedIn(IDENTITY_B)
            runCurrent()
            coVerify(exactly = 0) { scheduler.enqueueReplacingParked() }

            state.value = ConnectionState.ONLINE
            runCurrent()
            coVerify(exactly = 1) { scheduler.enqueueReplacingParked() }
        }

    @Test
    fun `a session restored after the app came up online is checked then`() =
        runTest {
            session.value = SessionState.Unknown
            coEvery { userDataDao.countPendingSync(A_SERVER, A_USER) } returns 1
            trigger().start()
            runCurrent()
            coVerify(exactly = 0) { userDataDao.countPendingSync(any(), any()) }

            session.value = loggedIn(IDENTITY_A)
            runCurrent()

            coVerify(exactly = 1) { scheduler.enqueueReplacingParked() }
        }

    @Test
    fun `nobody signed in schedules nothing and counts nothing`() =
        runTest {
            session.value = SessionState.LoggedOut

            trigger().start()
            runCurrent()

            coVerify(exactly = 0) { userDataDao.countPendingSync(any(), any()) }
            coVerify(exactly = 0) { scheduler.enqueueReplacingParked() }
        }

    @Test
    fun `a session update that keeps the same identity does not re-trigger`() =
        runTest {
            coEvery { userDataDao.countPendingSync(A_SERVER, A_USER) } returns 1
            trigger().start()
            runCurrent()

            session.value = loggedIn(IDENTITY_A).copy(serverVersion = "10.11.12")
            runCurrent()

            coVerify(exactly = 1) { userDataDao.countPendingSync(any(), any()) }
            coVerify(exactly = 1) { scheduler.enqueueReplacingParked() }
        }

    /**
     * The trigger collects a never-completing `StateFlow`, so it gets [TestScope.backgroundScope] —
     * cancelled when the test ends instead of keeping the test coroutine alive forever.
     */
    private fun TestScope.trigger() =
        UserDataSyncTrigger(
            connectionState = connectionState,
            userDataDao = userDataDao,
            sessionRepository = sessionRepository,
            scheduler = scheduler,
            scope = backgroundScope,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

    private fun loggedIn(identity: SessionIdentity) =
        SessionState.LoggedIn(
            serverId = identity.serverId,
            userId = identity.userId,
            userName = "casey",
            serverName = "test-server",
            serverVersion = "10.11.11",
        )

    private companion object {
        val A_SERVER = IDENTITY_A.serverId
        val A_USER = IDENTITY_A.userId
    }
}
