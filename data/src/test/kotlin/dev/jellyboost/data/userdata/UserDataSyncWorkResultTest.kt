package dev.jellyboost.data.userdata

import androidx.work.ListenableWorker
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * Only a drain that reached the end of its identity's rows, or one handing over to a fresh drain, may tell
 * WorkManager it is done; a retry is the one way to inherit a backoff, so it is kept for a drain nothing superseded.
 */
class UserDataSyncWorkResultTest {
    @Test
    fun `a drained or empty queue is a success`() {
        SyncOutcome.DRAINED.workDecision(followUpRequested = false) shouldBe
            WorkDecision(ListenableWorker.Result.success(), freshDrain = false)
        SyncOutcome.NOTHING_PENDING.workDecision(followUpRequested = false) shouldBe
            WorkDecision(ListenableWorker.Result.success(), freshDrain = false)
    }

    @Test
    fun `a failed row asks for a retry`() {
        SyncOutcome.RETRY.workDecision(followUpRequested = false) shouldBe
            WorkDecision(ListenableWorker.Result.retry(), freshDrain = false)
    }

    @Test
    fun `a drain stopped by a session switch hands over to a fresh drain, inheriting no backoff`() {
        SyncOutcome.IDENTITY_CHANGED.workDecision(followUpRequested = false) shouldBe
            WorkDecision(ListenableWorker.Result.success(), freshDrain = true)
    }

    @Test
    fun `a failed drain a reconnect asked again for hands over to a fresh drain instead of backing off`() {
        SyncOutcome.RETRY.workDecision(followUpRequested = true) shouldBe
            WorkDecision(ListenableWorker.Result.success(), freshDrain = true)
    }

    @Test
    fun `a drain asked for again while it ran still gets the fresh one after it`() {
        SyncOutcome.DRAINED.workDecision(followUpRequested = true) shouldBe
            WorkDecision(ListenableWorker.Result.success(), freshDrain = true)
    }
}
