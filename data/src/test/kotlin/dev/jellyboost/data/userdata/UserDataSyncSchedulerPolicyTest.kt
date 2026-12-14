package dev.jellyboost.data.userdata

import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

internal class UserDataSyncSchedulerPolicyTest {
    @Test
    fun `a drain waiting out a backoff or the network is replaced, so a reconnect drains now`() {
        policyReplacingParked(listOf(WorkInfo.State.ENQUEUED)) shouldBe ExistingWorkPolicy.REPLACE
        policyReplacingParked(listOf(WorkInfo.State.BLOCKED)) shouldBe ExistingWorkPolicy.REPLACE
    }

    @Test
    fun `a running drain is kept, since it lists the pending rows itself`() {
        policyReplacingParked(listOf(WorkInfo.State.RUNNING)) shouldBe ExistingWorkPolicy.KEEP
    }

    @Test
    fun `with no drain known, or only finished ones, a new one is enqueued`() {
        policyReplacingParked(emptyList()) shouldBe ExistingWorkPolicy.REPLACE
        policyReplacingParked(listOf(WorkInfo.State.SUCCEEDED)) shouldBe ExistingWorkPolicy.REPLACE
    }
}
