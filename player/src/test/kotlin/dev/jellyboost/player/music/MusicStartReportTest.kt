package dev.jellyboost.player.music

import dev.jellyboost.player.session.PlaybackKind
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Test

/**
 * Exactly one `Sessions/Playing` per track start. Every test runs the controller device-shaped: on a
 * device the playlist-change echo of the controller's own `setQueue` reaches the session dispatcher
 * while the start path is still suspended on the main hop.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MusicStartReportTest {
    private val harness = MusicControllerHarness()
    private val reports get() = harness.reports

    @Test
    fun `a music start reports exactly one start even when the playlist echo lands mid-call`() =
        harness.test {
            val controller = harness.deviceShapedController()

            controller.play(MusicFixtures.album(), startIndex = 1) shouldBe true
            runCurrent()

            reports shouldContainExactly listOf("start ${MusicFixtures.TRACK_IDS[1]} @0 paused=false NONE DEFAULT")
        }

    @Test
    fun `restarting an exhausted queue reports exactly one start`() =
        harness.test {
            val controller = harness.deviceShapedController()
            controller.play(MusicFixtures.album(), startIndex = 2)
            runCurrent()
            harness.port.emit(MusicPlayerEvent.Ended)
            runCurrent()
            reports.clear()

            controller.togglePlayPause()
            runCurrent()

            reports shouldContainExactly listOf("start ${MusicFixtures.TRACK_IDS[0]} @0 paused=false NONE DEFAULT")
        }

    @Test
    fun `resuming a parked queue reports exactly one start`() =
        harness.test {
            val controller = harness.deviceShapedController()
            controller.play(MusicFixtures.album(), startIndex = 1)
            runCurrent()
            harness.handover.claim(PlaybackKind.VIDEO) {}
            runCurrent()
            reports.clear()

            controller.togglePlayPause()
            runCurrent()

            reports shouldContainExactly listOf("start ${MusicFixtures.TRACK_IDS[1]} @0 paused=false NONE DEFAULT")
        }

    @Test
    fun `re-preparing a rebuilt player after an error reports exactly one start`() =
        harness.test {
            val controller = harness.deviceShapedController()
            controller.play(MusicFixtures.album(), startIndex = 1)
            runCurrent()
            harness.port.emit(MusicPlayerEvent.Error(1, "decoder died"))
            runCurrent()
            harness.port.currentSnapshot = harness.port.currentSnapshot.copy(mediaItemCount = 0)
            reports.clear()

            controller.togglePlayPause()
            runCurrent()

            reports shouldContainExactly listOf("start ${MusicFixtures.TRACK_IDS[1]} @0 paused=false NONE DEFAULT")
        }
}
