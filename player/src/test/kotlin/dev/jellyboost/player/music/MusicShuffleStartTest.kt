package dev.jellyboost.player.music

import dev.jellyboost.core.common.music.MusicPlaybackState
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * A header's Shuffle names no track, so its first track is drawn; a tapped track with shuffle on
 * still starts on that track. Either way the play order handed to the player begins on the start
 * and covers the queue.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MusicShuffleStartTest {
    private val harness = MusicControllerHarness()
    private val port get() = harness.port

    @Test
    fun `a shuffle with no track asked for starts on the track the dice pick`() =
        harness.test {
            harness.random = FirstDraw(2)
            val controller = harness.controller()

            controller.play(MusicFixtures.album(), startIndex = null, shuffled = true) shouldBe true
            runCurrent()

            port.calls.last() shouldBe "setQueue(3, 2, 0, true)"
            port.shuffleOrder.shouldStartOn(2)
            controller.currentIndex() shouldBe 2
            harness.reports.single() shouldBe "start ${MusicFixtures.TRACK_IDS[2]} @0 paused=false NONE SHUFFLE"
        }

    @Test
    fun `repeated shuffles of one album do not always open on its first track`() =
        harness.test {
            harness.random = Random(seed = 1)
            val controller = harness.controller()

            val starts =
                List(SHUFFLES) {
                    controller.play(MusicFixtures.album(), startIndex = null, shuffled = true)
                    runCurrent()
                    controller.currentIndex()
                }

            starts.toSet() shouldContainExactlyInAnyOrder listOf(0, 1, 2)
        }

    @Test
    fun `a tapped track with shuffle on starts on that track`() =
        harness.test {
            harness.random = FirstDraw(2)
            val controller = harness.controller()

            controller.play(MusicFixtures.album(), startIndex = 1, shuffled = true)
            runCurrent()

            port.calls.last() shouldBe "setQueue(3, 1, 0, true)"
            port.shuffleOrder.shouldStartOn(1)
            controller.currentIndex() shouldBe 1
        }

    @Test
    fun `an unshuffled play with no track asked for starts on the first and leaves the order alone`() =
        harness.test {
            harness.random = FirstDraw(2)
            val controller = harness.controller()

            controller.play(MusicFixtures.album(), startIndex = null)
            runCurrent()

            port.calls.last() shouldBe "setQueue(3, 0, 0, true)"
            port.shuffleOrder.shouldBeNull()
        }

    @Test
    fun `replaying an exhausted shuffled queue draws its first track again`() =
        harness.test {
            val dice = FirstDraw(0)
            harness.random = dice
            val controller = harness.controller()
            controller.play(MusicFixtures.album(), startIndex = null, shuffled = true)
            runCurrent()
            port.emit(MusicPlayerEvent.Ended)
            runCurrent()
            dice.next = 2

            controller.togglePlayPause()
            runCurrent()

            port.calls.last() shouldBe "setQueue(3, 2, 0, true)"
            port.shuffleOrder.shouldStartOn(2)
            controller.currentIndex() shouldBe 2
        }

    private fun MusicPlaybackController.currentIndex(): Int =
        state.value.shouldBeInstanceOf<MusicPlaybackState.Active>().currentIndex

    private fun List<Int>?.shouldStartOn(start: Int) {
        val order = shouldNotBeNull()
        order.first() shouldBe start
        order shouldContainExactlyInAnyOrder listOf(0, 1, 2)
    }

    /**
     * Answers [next] to the next draw over the whole queue (the start), once until re-armed; every
     * other draw, the order of the remaining tracks, gets 0. Pins a start, not a seed's sequence.
     */
    private class FirstDraw(
        var next: Int?,
    ) : Random() {
        override fun nextBits(bitCount: Int): Int = 0

        override fun nextInt(until: Int): Int = if (until == QUEUE_SIZE) (next ?: 0).also { next = null } else 0
    }

    private companion object {
        const val SHUFFLES = 12
        const val QUEUE_SIZE = 3
    }
}
