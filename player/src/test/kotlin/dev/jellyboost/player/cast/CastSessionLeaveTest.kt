package dev.jellyboost.player.cast

import dev.jellyboost.player.PlayerFixtures
import dev.jellyboost.player.model.PlaybackMediaSource
import dev.jellyboost.player.model.PlaybackSnapshot
import dev.jellyboost.player.report.PlaybackReporter
import dev.jellyboost.player.session.FakePlayerHandle
import dev.jellyboost.player.session.RoutingPlayerHandle
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.jupiter.api.Test
import javax.inject.Provider

/** A cast left playing on the television when the account it belongs to is left. */
@OptIn(ExperimentalCoroutinesApi::class)
class CastSessionLeaveTest {
    private val dispatcher = StandardTestDispatcher()

    private val local = FakePlayerHandle()
    private val cast = FakePlayerHandle()
    private val routing = RoutingPlayerHandle(local, Provider { cast })

    private val reporter = mockk<PlaybackReporter>(relaxed = true)
    private val status = CastStatusHolder()
    private val metadata = CastMetadataHolder()

    /** Captures the coordinator's listener so a test can be the Cast framework. */
    private val monitor =
        object : CastSessionMonitor {
            var listener: CastSessionListener? = null

            override fun start(listener: CastSessionListener) {
                this.listener = listener
            }
        }

    private val coordinator =
        CastSessionCoordinator(
            monitor = monitor,
            routing = routing,
            reporter = reporter,
            status = status,
            detachedScope = CoroutineScope(dispatcher),
            mainDispatcher = dispatcher,
            metadata = metadata,
        ).also { it.start() }

    private val framework get() = requireNotNull(monitor.listener) { "The coordinator never started watching" }

    private val source = PlayerFixtures.remoteSource()

    private val host =
        object : CastPlaybackHost {
            override var castSource: PlaybackMediaSource? = source
        }

    @Test
    fun `leaving the session ends a cast left playing with no screen, before the next account can report`() =
        kotlinx.coroutines.test.runTest(dispatcher) {
            val ticker = Job()
            every { reporter.startReporting(any(), any(), any()) } returns ticker
            val onTheTelevision = PlaybackSnapshot(positionMs = 90_000L, isPlaying = true)
            cast.snapshot = onTheTelevision
            framework.onSessionStarted("Living Room TV")
            coordinator.attachHost(host)
            coordinator.detachHost(host)

            coordinator.endDetachedForSessionLeave() shouldBe true

            ticker.isCancelled shouldBe true
            cast.stopped shouldBe true
            coordinator.detached.value shouldBe null
            io.mockk.coVerify(exactly = 1) { reporter.reportStop(source, onTheTelevision) }
            // Nothing is left for the session end to report a second time.
            framework.onSessionEnded()
            verify(exactly = 0) { reporter.reportStopDetached(any(), any()) }
        }

    @Test
    fun `leaving the session leaves an attached screen's cast to the screen`() =
        kotlinx.coroutines.test.runTest(dispatcher) {
            framework.onSessionStarted("Living Room TV")
            coordinator.attachHost(host)

            coordinator.endDetachedForSessionLeave() shouldBe false

            io.mockk.coVerify(exactly = 0) { reporter.reportStop(any(), any()) }
        }
}
