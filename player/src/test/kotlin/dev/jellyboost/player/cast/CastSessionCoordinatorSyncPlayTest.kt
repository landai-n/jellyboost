package dev.jellyboost.player.cast

import app.cash.turbine.test
import dev.jellyboost.player.PlayerFixtures
import dev.jellyboost.player.model.PlaybackMediaSource
import dev.jellyboost.player.model.PlaybackSnapshot
import dev.jellyboost.player.report.PlaybackReporter
import dev.jellyboost.player.session.FakePlayerHandle
import dev.jellyboost.player.session.RoutingPlayerHandle
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import javax.inject.Provider

/**
 * Cast and SyncPlay are mutually exclusive, and the coordinator is where every session starts. The
 * 2026-12-11 device walk connected from the top bar's button with no player open: the session started,
 * the group was never left, and the group's Play went dead — the player screen was the only party that
 * left a group, and only when it was open.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CastSessionCoordinatorSyncPlayTest {
    private val dispatcher = StandardTestDispatcher()

    private val local = FakePlayerHandle()
    private val cast = FakePlayerHandle()
    private val routing = RoutingPlayerHandle(local, Provider { cast })

    private class FakeGroups(
        inGroup: Boolean,
    ) : CastGroupExclusion {
        override val membership = MutableStateFlow(inGroup)

        override val isInGroup: Boolean get() = membership.value

        var leaves = 0

        override fun leaveForCast() {
            leaves++
        }
    }

    private class RecordingMonitor : CastSessionMonitor {
        var listener: CastSessionListener? = null
        var ended = 0

        override fun start(listener: CastSessionListener) {
            this.listener = listener
        }

        override fun endSession() {
            ended++
        }
    }

    private class RecordingHost(
        override var castSource: PlaybackMediaSource?,
    ) : CastPlaybackHost {
        val leftGroup = mutableListOf<Boolean>()

        override fun onCastStarted(
            deviceName: String?,
            from: PlaybackSnapshot,
            playWhenReady: Boolean,
            leftSyncPlayGroup: Boolean,
        ) {
            leftGroup += leftSyncPlayGroup
        }
    }

    private val monitor = RecordingMonitor()

    private fun coordinator(groups: CastGroupExclusion) =
        CastSessionCoordinator(
            monitor = monitor,
            routing = routing,
            reporter = mockk<PlaybackReporter>(relaxed = true),
            status = CastStatusHolder(),
            detachedScope = CoroutineScope(dispatcher),
            mainDispatcher = dispatcher,
            groups = groups,
        ).also {
            it.start()
            dispatcher.scheduler.runCurrent()
        }

    private val framework get() = requireNotNull(monitor.listener) { "The coordinator never started watching" }

    @Test
    fun `a session started with no screen open leaves the group, and says so`() =
        runTest(dispatcher) {
            val groups = FakeGroups(inGroup = true)
            val coordinator = coordinator(groups)

            coordinator.notices.test {
                framework.onSessionStarted("Living Room TV")

                awaitItem() shouldBe CastNotice.LeftSyncPlayGroup("Living Room TV")
            }
            groups.leaves shouldBe 1
            coordinator.isCasting shouldBe true
        }

    @Test
    fun `with a screen attached the screen says it, and the group is left once, here`() =
        runTest(dispatcher) {
            val groups = FakeGroups(inGroup = true)
            val coordinator = coordinator(groups)
            val host = RecordingHost(PlayerFixtures.remoteSource())
            coordinator.attachHost(host)

            coordinator.notices.test {
                framework.onSessionStarted("Living Room TV")

                expectNoEvents()
            }
            host.leftGroup shouldBe listOf(true)
            groups.leaves shouldBe 1
        }

    @Test
    fun `a solo session says nothing, and still forgets a membership lost earlier`() =
        runTest(dispatcher) {
            val groups = FakeGroups(inGroup = false)
            val coordinator = coordinator(groups)
            val host = RecordingHost(PlayerFixtures.remoteSource())
            coordinator.attachHost(host)

            framework.onSessionStarted("Living Room TV")

            host.leftGroup shouldBe listOf(false)
            // The leave call itself is what forgets a lost group, so the next foreground cannot rejoin it.
            groups.leaves shouldBe 1
        }

    @Test
    fun `a resumed session is not a new one and leaves nothing again`() =
        runTest(dispatcher) {
            val groups = FakeGroups(inGroup = true)
            coordinator(groups)
            framework.onSessionStarted("Living Room TV")

            framework.onSessionStarted("Living Room TV")

            groups.leaves shouldBe 1
        }

    @Test
    fun `a group joined while casting ends the session, as Stop casting would`() =
        runTest(dispatcher) {
            val groups = FakeGroups(inGroup = false)
            coordinator(groups)
            framework.onSessionStarted("Living Room TV")

            groups.membership.value = true
            dispatcher.scheduler.runCurrent()

            monitor.ended shouldBe 1
        }

    @Test
    fun `a group joined with nothing casting ends nothing`() =
        runTest(dispatcher) {
            val groups = FakeGroups(inGroup = false)
            coordinator(groups)

            groups.membership.value = true
            dispatcher.scheduler.runCurrent()

            monitor.ended shouldBe 0
        }

    @Test
    fun `the group a starting session leaves is not mistaken for one joined`() =
        runTest(dispatcher) {
            val groups = FakeGroups(inGroup = true)
            coordinator(groups)
            framework.onSessionStarted("Living Room TV")

            groups.membership.value = false
            dispatcher.scheduler.runCurrent()

            monitor.ended shouldBe 0
        }
}
