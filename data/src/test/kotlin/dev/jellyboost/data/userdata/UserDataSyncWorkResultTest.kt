package dev.jellyboost.data.userdata

import androidx.work.ListenableWorker
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** Only a drain that reached the end of its identity's rows may tell WorkManager the queue is done. */
class UserDataSyncWorkResultTest {
    @Test
    fun `a drained or empty queue is a success`() {
        SyncOutcome.DRAINED.toWorkResult() shouldBe ListenableWorker.Result.success()
        SyncOutcome.NOTHING_PENDING.toWorkResult() shouldBe ListenableWorker.Result.success()
    }

    @Test
    fun `a failed row asks for a retry`() {
        SyncOutcome.RETRY.toWorkResult() shouldBe ListenableWorker.Result.retry()
    }

    @Test
    fun `a drain stopped by a session switch parks like a missing session, never reporting success`() {
        SyncOutcome.IDENTITY_CHANGED.toWorkResult() shouldBe ListenableWorker.Result.retry()
    }
}
