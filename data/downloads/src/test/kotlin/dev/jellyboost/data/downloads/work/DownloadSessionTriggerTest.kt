package dev.jellyboost.data.downloads.work

import android.database.sqlite.SQLiteException
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.data.downloads.DownloadFixtures.IDENTITY_A
import dev.jellyboost.data.downloads.DownloadFixtures.IDENTITY_B
import dev.jellyboost.data.downloads.DownloadFixtures.SERVER_B
import dev.jellyboost.data.downloads.DownloadFixtures.download
import dev.jellyboost.data.downloads.DownloadFixtures.uuid
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The queue drains one server at a time, so a change of identity is what has to start it for the new
 * one — and the only thing that may cancel a running job is a run that would not serve that identity.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadSessionTriggerTest {
    private val session = MutableStateFlow<SessionState>(SessionState.LoggedOut)
    private val sessionRepository = mockk<SessionRepository> { every { sessionState } returns session }
    private val downloadDao = mockk<DownloadDao>()
    private val scheduler = mockk<DownloadScheduler>(relaxUnitFun = true)

    @BeforeEach
    fun setUp() {
        coEvery { downloadDao.pending() } returns emptyList()
        coEvery { scheduler.ensureRunning() } returns Unit
        coEvery { scheduler.restart() } returns Unit
        coEvery { scheduler.stop() } returns Unit
    }

    // ---- which identities fire ------------------------------------------------------------------

    @Test
    fun `every move to a new identity fires once, and signing out fires nothing`() =
        runTest(UnconfinedTestDispatcher()) {
            val fired = mutableListOf<SessionIdentity>()
            backgroundScope.launch { trigger().identities().collect { fired += it } }

            session.value = signedIn(IDENTITY_A)
            // A profile refresh re-emits the same identity: no second kick.
            session.value = signedIn(IDENTITY_A, userName = "casey (renamed)")
            session.value = SessionState.LoggedOut
            session.value = signedIn(IDENTITY_A)
            session.value = signedIn(IDENTITY_B)

            fired shouldContainExactly listOf(IDENTITY_A, IDENTITY_A, IDENTITY_B)
        }

    @Test
    fun `starting it kicks the queue when the session lands`() =
        runTest(UnconfinedTestDispatcher()) {
            coEvery { downloadDao.pending() } returns listOf(download(status = DownloadStatus.QUEUED))
            val trigger = trigger()

            trigger.start()
            trigger.start()
            session.value = signedIn(IDENTITY_A)

            // Started twice, collected once.
            coVerify(exactly = 1) { scheduler.restart() }
        }

    // ---- what a kick does -----------------------------------------------------------------------

    @Test
    fun `the new identity's waiting rows get a fresh run`() =
        runTest {
            coEvery { downloadDao.pending() } returns
                listOf(download(serverId = SERVER_B, status = DownloadStatus.QUEUED))

            trigger().kick(IDENTITY_B)

            coVerify(exactly = 1) { scheduler.restart() }
        }

    @Test
    fun `a run already transferring for the identity is joined, not restarted`() =
        runTest {
            // A restart would cancel the live transcode and lose every byte of it.
            coEvery { downloadDao.pending() } returns
                listOf(
                    download(itemId = uuid(1), status = DownloadStatus.DOWNLOADING),
                    download(itemId = uuid(2), status = DownloadStatus.QUEUED),
                )

            trigger().kick(IDENTITY_A)

            coVerify(exactly = 1) { scheduler.ensureRunning() }
            coVerify(exactly = 0) { scheduler.restart() }
            coVerify(exactly = 0) { scheduler.stop() }
        }

    @Test
    fun `the identity just left has its transfer stopped when the new one has nothing to run`() =
        runTest {
            coEvery { downloadDao.pending() } returns listOf(download(status = DownloadStatus.DOWNLOADING))

            trigger().kick(IDENTITY_B)

            coVerify(exactly = 1) { scheduler.stop() }
            coVerify(exactly = 0) { scheduler.restart() }
        }

    @Test
    fun `another server's waiting rows alone start nothing`() =
        runTest {
            // They are held, and a run would only flash a notification over a queue it cannot drain.
            coEvery { downloadDao.pending() } returns listOf(download(status = DownloadStatus.QUEUED))

            trigger().kick(IDENTITY_B)

            coVerify(exactly = 0) { scheduler.restart() }
            coVerify(exactly = 0) { scheduler.ensureRunning() }
            coVerify(exactly = 0) { scheduler.stop() }
        }

    @Test
    fun `a paused row of the identity is not a reason to run`() =
        runTest {
            coEvery { downloadDao.pending() } returns listOf(download(status = DownloadStatus.PAUSED))

            trigger().kick(IDENTITY_A)

            coVerify(exactly = 0) { scheduler.restart() }
            coVerify(exactly = 0) { scheduler.ensureRunning() }
        }

    @Test
    fun `an unreadable queue is logged, not thrown into the session collector`() =
        runTest {
            coEvery { downloadDao.pending() } throws SQLiteException("disk")

            trigger().kick(IDENTITY_A)

            coVerify(exactly = 0) { scheduler.restart() }
        }

    @Test
    fun `a cancelled kick propagates`() =
        runTest {
            coEvery { downloadDao.pending() } throws CancellationException("scope cancelled")

            shouldThrow<CancellationException> { trigger().kick(IDENTITY_A) }
        }

    // ---- helpers --------------------------------------------------------------------------------

    private fun TestScope.trigger() =
        DownloadSessionTrigger(
            sessionRepository = sessionRepository,
            downloadDao = downloadDao,
            scheduler = scheduler,
            scope = backgroundScope,
        )

    private fun signedIn(
        identity: SessionIdentity,
        userName: String = "casey",
    ): SessionState =
        SessionState.LoggedIn(
            serverId = identity.serverId,
            userId = identity.userId,
            userName = userName,
            serverName = "test-server",
            serverVersion = "10.11.0",
        )
}
