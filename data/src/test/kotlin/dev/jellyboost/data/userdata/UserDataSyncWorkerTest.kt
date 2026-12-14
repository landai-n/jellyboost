package dev.jellyboost.data.userdata

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.session.SessionGate
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * `doWork` as WorkManager runs it, for either drain: both are this worker, and both retry with their own backoff,
 * so nothing here depends on which unique work it was enqueued under.
 */
internal class UserDataSyncWorkerTest {
    private val sessionGate = mockk<SessionGate>()
    private val syncer = mockk<UserDataSyncer>()
    private val identity = SessionIdentity(serverId = UUID(0L, 1L), userId = UUID(0L, 2L))

    private fun worker() =
        UserDataSyncWorker(
            appContext = mockk<Context>(relaxed = true),
            workerParameters = mockk<WorkerParameters>(relaxed = true),
            sessionGate = sessionGate,
            syncer = syncer,
        )

    @Test
    fun `a drained or empty queue is a success`() =
        runTest {
            coEvery { sessionGate.activeIdentity() } returns identity
            coEvery { syncer.sync(identity) } returnsMany listOf(SyncOutcome.DRAINED, SyncOutcome.NOTHING_PENDING)

            worker().doWork() shouldBe ListenableWorker.Result.success()
            worker().doWork() shouldBe ListenableWorker.Result.success()
        }

    @Test
    fun `a session switch is a success, since the switch's own trigger drains the account now signed in`() =
        runTest {
            coEvery { sessionGate.activeIdentity() } returns identity
            coEvery { syncer.sync(identity) } returns SyncOutcome.IDENTITY_CHANGED

            worker().doWork() shouldBe ListenableWorker.Result.success()
        }

    @Test
    fun `a failed run retries with the drain's own backoff, handing nothing over`() =
        runTest {
            coEvery { sessionGate.activeIdentity() } returns identity
            coEvery { syncer.sync(identity) } returns SyncOutcome.RETRY

            worker().doWork() shouldBe ListenableWorker.Result.retry()
        }

    @Test
    fun `no session yet retries, since nothing else would ask again once it is restored`() =
        runTest {
            coEvery { sessionGate.activeIdentity() } returns null

            worker().doWork() shouldBe ListenableWorker.Result.retry()

            coVerify(exactly = 0) { syncer.sync(any()) }
        }

    @Test
    fun `an unexpected exception retries rather than ending the chain`() =
        runTest {
            coEvery { sessionGate.activeIdentity() } returns identity
            coEvery { syncer.sync(identity) } throws IllegalStateException("outside the taxonomy")

            worker().doWork() shouldBe ListenableWorker.Result.retry()
        }

    @Test
    fun `a cancellation propagates instead of being taken for a failed run`() =
        runTest {
            coEvery { sessionGate.activeIdentity() } returns identity
            coEvery { syncer.sync(identity) } throws CancellationException("work stopped")

            shouldThrow<CancellationException> { worker().doWork() }
        }
}
