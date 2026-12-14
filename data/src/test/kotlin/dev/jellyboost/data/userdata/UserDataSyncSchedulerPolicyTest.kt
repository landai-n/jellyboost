package dev.jellyboost.data.userdata

import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

internal class UserDataSyncSchedulerPolicyTest {
    private val followUp = DrainFollowUp()

    @Test
    fun `a drain waiting out a backoff or the network is replaced, so a reconnect drains now`() {
        followUp.policyReplacingParked(listOf(WorkInfo.State.ENQUEUED)) shouldBe ExistingWorkPolicy.REPLACE
        followUp.policyReplacingParked(listOf(WorkInfo.State.BLOCKED)) shouldBe ExistingWorkPolicy.REPLACE
        followUp.take() shouldBe false
    }

    @Test
    fun `a running drain is kept, and asked to hand over to a fresh one when it ends`() {
        followUp.policyReplacingParked(listOf(WorkInfo.State.RUNNING)) shouldBe ExistingWorkPolicy.KEEP

        followUp.take() shouldBe true
        followUp.take() shouldBe false
    }

    @Test
    fun `with no drain known, or only finished ones, a new one is enqueued`() {
        followUp.policyReplacingParked(emptyList()) shouldBe ExistingWorkPolicy.REPLACE
        followUp.policyReplacingParked(listOf(WorkInfo.State.SUCCEEDED)) shouldBe ExistingWorkPolicy.REPLACE
        followUp.take() shouldBe false
    }
}
