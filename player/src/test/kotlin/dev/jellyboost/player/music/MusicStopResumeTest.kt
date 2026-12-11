package dev.jellyboost.player.music

import dev.jellyboost.core.common.music.MusicPlaybackState
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/**
 * A stop that does not come from the controller — headset, notification, `media_session dispatch
 * stop` — leaves the shared player in `IDLE` with its playlist, where a bare `play()` does nothing.
 * The queue is kept as if paused, and every way back to playing re-prepares it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MusicStopResumeTest {
    private val harness = MusicControllerHarness()
    private val port get() = harness.port
    private val reports get() = harness.reports

    @Test
    fun `a stop from the media session keeps the queue, paused where it stopped`() =
        harness.test {
            val controller = playingAlbum(startIndex = 1)

            stopFromSession(positionMs = 42_000L)

            val state = controller.state.value.shouldBeInstanceOf<MusicPlaybackState.Active>()
            state.isPlaying shouldBe false
            state.currentIndex shouldBe 1
            state.positionMs shouldBe 42_000L
            // `stop()` keeps playWhenReady; without the pause, reviving a skip would start playing.
            port.calls shouldContainExactly listOf("pause")
            // The session stays open as a paused one: play resumes the same track and playSessionId.
            reports shouldContainExactly emptyList()
        }

    @Test
    fun `play after a session stop re-prepares the retained queue instead of a bare play`() =
        harness.test {
            val controller = playingAlbum(startIndex = 1)
            stopFromSession(positionMs = 42_000L)
            port.calls.clear()

            controller.togglePlayPause()
            runCurrent()

            port.calls shouldContainExactly listOf("retryPrepare", "play")
            controller.state.value
                .shouldBeInstanceOf<MusicPlaybackState.Active>()
                .isPlaying shouldBe true
            reports shouldContainExactly emptyList()
        }

    @Test
    fun `a skip dispatched through the session after a stop still leaves play able to revive the player`() =
        harness.test {
            val controller = playingAlbum(startIndex = 0)
            stopFromSession(positionMs = 10_000L)
            // `media_session dispatch next` seeks the idle player directly; the controller only sees
            // the transition, and the player is still idle.
            port.emit(MusicPlayerEvent.ItemTransition(index = 1, mediaId = null, automatic = false))
            runCurrent()
            port.calls.clear()

            controller.togglePlayPause()
            runCurrent()

            port.calls shouldContainExactly listOf("retryPrepare", "play")
        }

    @Test
    fun `an in-app skip after a stop re-prepares the player before moving`() =
        harness.test {
            val controller = playingAlbum(startIndex = 0)
            stopFromSession(positionMs = 10_000L)
            port.calls.clear()

            controller.next()
            runCurrent()

            port.calls shouldContainExactly listOf("retryPrepare", "next")
        }

    @Test
    fun `a stop processed after play already revived the player is ignored`() =
        harness.test {
            val controller = playingAlbum(startIndex = 0)
            // The player is playing again by the time the buffered stop event is processed.
            port.currentSnapshot = port.currentSnapshot.copy(isPlaying = true, idle = false)
            port.calls.clear()

            port.emit(MusicPlayerEvent.Stopped)
            runCurrent()

            port.calls shouldNotContain "pause"
            controller.state.value
                .shouldBeInstanceOf<MusicPlaybackState.Active>()
                .isPlaying shouldBe true
        }

    @Test
    fun `a new queue after a stop is prepared afresh`() =
        harness.test {
            val controller = playingAlbum(startIndex = 0)
            stopFromSession(positionMs = 10_000L)
            port.calls.clear()

            controller.play(MusicFixtures.album(), startIndex = 0, shuffled = true) shouldBe true
            runCurrent()

            port.calls shouldContainExactly
                listOf("setShuffleEnabled(true)", "setRepeatMode(OFF)", "setQueue(3, 0, 0, true)")
        }

    @Test
    fun `play after the service released the player during a long pause rebuilds the queue where it paused`() =
        harness.test {
            val controller = playingAlbum(startIndex = 1)
            port.currentSnapshot = port.currentSnapshot.copy(positionMs = 128_000L, isPlaying = true)
            advanceTimeBy(1.seconds)
            runCurrent()
            port.currentSnapshot = port.currentSnapshot.copy(isPlaying = false)
            port.emit(MusicPlayerEvent.IsPlayingChanged(false))
            runCurrent()
            // The paused session timed out: PlaybackService.onDestroy released the shared player,
            // and the next resolution builds an empty, idle one.
            port.currentSnapshot = MusicPortSnapshot(idle = true)
            port.calls.clear()
            reports.clear()

            controller.togglePlayPause()
            runCurrent()

            port.calls shouldContainExactly
                listOf("setShuffleEnabled(false)", "setRepeatMode(OFF)", "setQueue(3, 1, 128000, true)")
            reports shouldContainExactly emptyList()
        }

    @Test
    fun `a skip after the service released the player rebuilds the queue paused, then skips`() =
        harness.test {
            val controller = playingAlbum(startIndex = 1)
            port.emit(MusicPlayerEvent.IsPlayingChanged(false))
            runCurrent()
            port.currentSnapshot = MusicPortSnapshot(idle = true)
            port.calls.clear()

            controller.next()
            runCurrent()

            port.calls shouldContainExactly
                listOf("setShuffleEnabled(false)", "setRepeatMode(OFF)", "setQueue(3, 1, 0, false)", "next")
            controller.state.value
                .shouldBeInstanceOf<MusicPlaybackState.Active>()
                .isPlaying shouldBe false
        }

    private suspend fun TestScope.playingAlbum(startIndex: Int): MusicPlaybackController {
        val controller = harness.controller()
        controller.play(MusicFixtures.album(), startIndex = startIndex)
        runCurrent()
        port.currentSnapshot = port.currentSnapshot.copy(isPlaying = true)
        port.calls.clear()
        reports.clear()
        return controller
    }

    /** What Media3 does on a session stop: `IDLE`, playlist and position retained, not playing. */
    private suspend fun TestScope.stopFromSession(positionMs: Long) {
        port.currentSnapshot = port.currentSnapshot.copy(positionMs = positionMs, isPlaying = false, idle = true)
        port.emit(MusicPlayerEvent.Stopped)
        port.emit(MusicPlayerEvent.IsPlayingChanged(false))
        runCurrent()
        reports.removeAll { it.startsWith("progress") }
    }
}
