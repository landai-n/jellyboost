package dev.jellyboost.data.userdata

import androidx.work.ListenableWorker
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * Only the backoff drain ever retries; a triggered drain that fails hands over to it, so a trigger is never parked
 * in a backoff of its own.
 */
class UserDataSyncWorkResultTest {
    @Test
    fun `a drained or empty queue is a success for either drain`() {
        SyncOutcome.DRAINED.needsRetry shouldBe false
        SyncOutcome.NOTHING_PENDING.needsRetry shouldBe false
        Drain.BACKOFF.decide(needsRetry = false) shouldBe success
        Drain.TRIGGERED.decide(needsRetry = false) shouldBe success
    }

    @Test
    fun `a session switch is no failure, since the switch's own trigger drains the account now signed in`() {
        SyncOutcome.IDENTITY_CHANGED.needsRetry shouldBe false
    }

    @Test
    fun `a failed backoff drain retries with its backoff`() {
        SyncOutcome.RETRY.needsRetry shouldBe true
        Drain.BACKOFF.decide(needsRetry = true) shouldBe
            WorkDecision(ListenableWorker.Result.retry(), scheduleBackoffDrain = false)
    }

    @Test
    fun `a failed triggered drain schedules the backoff drain and never retries itself`() {
        Drain.TRIGGERED.decide(needsRetry = true) shouldBe
            WorkDecision(ListenableWorker.Result.success(), scheduleBackoffDrain = true)
    }

    private val success = WorkDecision(ListenableWorker.Result.success(), scheduleBackoffDrain = false)
}
