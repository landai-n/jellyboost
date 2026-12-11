package dev.jellyboost.player.syncplay

import dev.jellyboost.core.network.ConnectionState
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * What a cast session and a user's group play need from the controller: a play that tells its caller
 * whether the group was asked, and a lost membership a cast session can forget.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SyncPlayControllerCastTest : SyncPlayControllerTestBase() {
    @Test
    fun `a group play in a group reaches the server and says it did`() =
        runTest {
            val fixture = fixture()
            joinWithQueue(fixture)
            fixture.api.clearCalls()

            val sent = fixture.controller.sendNewQueue(listOf(itemId), startPositionTicks = 900L)

            sent shouldBe true
            fixture.api.calls shouldBe listOf(SyncPlayCall.SetNewQueue(listOf(itemId), 0, 900L))
        }

    @Test
    fun `a group play with no group sends nothing and says so`() =
        runTest {
            val fixture = fixture()

            val sent = fixture.controller.sendNewQueue(listOf(itemId), startPositionTicks = 0L)

            sent shouldBe false
            fixture.api.calls shouldBe emptyList()
        }

    @Test
    fun `a group play the server refused says so`() =
        runTest {
            val fixture = fixture()
            joinWithQueue(fixture)
            fixture.api.setNewQueueError = IOException("refused")

            fixture.controller.sendNewQueue(listOf(itemId), startPositionTicks = 0L) shouldBe false
        }

    @Test
    fun `a lost membership forgotten for a cast session is not taken back on the next foreground`() =
        runTest {
            val fixture = fixture()
            fixture.api.groups = listOf(group())
            backgroundedUntilLost(fixture)
            fixture.connection.value = ConnectionState.ONLINE
            runCurrent()

            fixture.controller.forgetLostMembership()
            runCurrent()
            fixture.api.clearCalls()
            fixture.controller.onAppForegrounded()
            runCurrent()

            fixture.api.calls shouldBe emptyList()
            fixture.controller.state.value shouldBe SyncPlayState.Idle
        }
}
