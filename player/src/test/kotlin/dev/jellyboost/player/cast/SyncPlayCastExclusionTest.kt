package dev.jellyboost.player.cast

import app.cash.turbine.test
import dev.jellyboost.player.syncplay.SyncPlayController
import dev.jellyboost.player.syncplay.SyncPlayPhase
import dev.jellyboost.player.syncplay.SyncPlayState
import dev.jellyboost.player.syncplay.group
import dev.jellyboost.player.syncplay.model.SyncPlayGroupState
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class SyncPlayCastExclusionTest {
    private val state = MutableStateFlow<SyncPlayState>(SyncPlayState.Idle)
    private val controller =
        mockk<SyncPlayController>(relaxed = true) {
            every { state } returns this@SyncPlayCastExclusionTest.state
        }
    private val exclusion = SyncPlayCastExclusion { controller }

    @Test
    fun `a join still in flight counts as a group, so a session starting now leaves it`() {
        state.value = SyncPlayState.Joining

        exclusion.isInGroup shouldBe true
        exclusion.leaveForCast()

        verify(exactly = 1) { controller.leaveGroup() }
        verify(exactly = 0) { controller.forgetLostMembership() }
    }

    @Test
    fun `with no group a session start sends no leave, but forgets a lost membership`() {
        exclusion.isInGroup shouldBe false
        exclusion.leaveForCast()

        verify(exactly = 0) { controller.leaveGroup() }
        verify(exactly = 1) { controller.forgetLostMembership() }
    }

    @Test
    fun `membership rises once when a join starts and holds through to the group`() =
        runTest {
            exclusion.membership.test {
                awaitItem() shouldBe false
                state.value = SyncPlayState.Joining
                awaitItem() shouldBe true
                state.value = SyncPlayState.InGroup(group(), null, SyncPlayGroupState.Paused, SyncPlayPhase.Paused)
                expectNoEvents()
                state.value = SyncPlayState.Idle
                awaitItem() shouldBe false
            }
        }
}
