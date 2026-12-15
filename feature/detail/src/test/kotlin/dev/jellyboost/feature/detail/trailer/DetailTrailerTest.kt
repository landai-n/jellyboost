package dev.jellyboost.feature.detail.trailer

import android.view.Surface
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.trailers.TrailerLookup
import dev.jellyboost.core.common.trailers.TrailerSettings
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/** The States board, 1 to 8, and the lifetime rules around them. */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailTrailerTest {
    private val repository = FakeTrailerRepository()
    private val preferences = FakeTrailerPreferences()
    private val environment = FakePreviewEnvironment()
    private val playback = FakePlaybackActivity()
    private val factory = FakeTrailerPlayerFactory()
    private val movie = TrailerSubject(TRAILER_ITEM_ID, ItemType.MOVIE, foreign = false)

    private fun TestScope.trailer(subject: TrailerSubject? = movie): DetailTrailer =
        DetailTrailer(
            trailers = repository,
            preferences = preferences,
            environment = environment,
            playback = playback,
            playerFactory = factory,
            subject = MutableStateFlow(subject),
            scope = backgroundScope,
        ).also { it.start() }

    private fun TestScope.open(trailer: DetailTrailer) {
        trailer.onStarted()
        trailer.onResumed(true)
        runCurrent()
    }

    /** Opened, first frame in, a second gone: state 2. */
    private fun TestScope.playing(): DetailTrailer {
        val trailer = trailer()
        open(trailer)
        factory.last.firstFrame()
        advanceTimeBy(DetailTrailer.AUTOPLAY_DELAY_MS)
        runCurrent()
        stage(trailer) shouldBe TrailerStage.PLAYING
        return trailer
    }

    private fun TestScope.uiOf(trailer: DetailTrailer): TrailerUi {
        runCurrent()
        return trailer.ui.value
    }

    private fun TestScope.stage(trailer: DetailTrailer): TrailerStage = uiOf(trailer).stage

    @Nested
    inner class States {
        @Test
        fun `1 - opening prepares behind the backdrop, invisible, nothing playing`() =
            runTest {
                val trailer = trailer()
                open(trailer)

                uiOf(trailer).stage shouldBe TrailerStage.PREPARING
                uiOf(trailer).surfaceAttached shouldBe true
                uiOf(trailer).videoShown shouldBe false
                factory.last.calls shouldContainExactly listOf("prepare")
                factory.last.prepared shouldBe TrailerAt
            }

        @Test
        fun `2 - a second after opening, with its first frame, it plays muted and is shown`() =
            runTest {
                val trailer = trailer()
                open(trailer)
                factory.last.firstFrame()
                advanceTimeBy(DetailTrailer.AUTOPLAY_DELAY_MS - 1)
                runCurrent()

                stage(trailer) shouldBe TrailerStage.PREPARING

                advanceTimeBy(1)
                runCurrent()

                stage(trailer) shouldBe TrailerStage.PLAYING
                uiOf(trailer).muted shouldBe true
                uiOf(trailer).videoShown shouldBe true
                uiOf(trailer).videoAspect shouldBe 16f / 9f
                factory.last.calls shouldContainExactly listOf("prepare", "play")
                factory.last.focusRequested shouldBe false
            }

        @Test
        fun `2 - a first frame later than the second starts it when it arrives`() =
            runTest {
                val trailer = trailer()
                open(trailer)
                advanceTimeBy(2_000)
                runCurrent()
                stage(trailer) shouldBe TrailerStage.PREPARING

                factory.last.firstFrame()
                runCurrent()

                stage(trailer) shouldBe TrailerStage.PLAYING
            }

        @Test
        fun `2 - it waits for the page to be resumed and the hero to be on screen`() =
            runTest {
                val trailer = trailer()
                trailer.onStarted()
                trailer.onHeroVisible(false)
                runCurrent()
                factory.last.firstFrame()
                advanceTimeBy(2_000)
                runCurrent()
                stage(trailer) shouldBe TrailerStage.PREPARING

                trailer.onResumed(true)
                runCurrent()
                stage(trailer) shouldBe TrailerStage.PREPARING

                trailer.onHeroVisible(true)
                runCurrent()
                stage(trailer) shouldBe TrailerStage.PLAYING
            }

        @Test
        fun `2 - the progress follows the player while it plays`() =
            runTest {
                val trailer = playing()
                factory.last.position = 41_000
                factory.last.duration = 130_000
                advanceTimeBy(DetailTrailer.PROGRESS_TICK_MS)
                runCurrent()

                trailer.progress.value shouldBe TrailerProgress(41_000, 130_000)
            }

        @Test
        fun `3 - the sound button turns sound on, asking for focus, and off again`() =
            runTest {
                val trailer = playing()

                trailer.onSoundButton()
                uiOf(trailer).muted shouldBe false
                factory.last.focusRequested shouldBe true

                trailer.onSoundButton()
                uiOf(trailer).muted shouldBe true
                factory.last.calls shouldContainExactly listOf("prepare", "play", "setMuted(false)", "setMuted(true)")
            }

        @Test
        fun `3 - refused focus leaves it muted`() =
            runTest {
                factory.grantFocus = false
                val trailer = playing()

                trailer.onSoundButton()

                uiOf(trailer).muted shouldBe true
            }

        @Test
        fun `3 - a focus loss reported by the player is shown as muted`() =
            runTest {
                val trailer = playing()
                trailer.onSoundButton()
                factory.last.state.value =
                    factory.last.state.value
                        .copy(muted = true)
                advanceTimeBy(DetailTrailer.PROGRESS_TICK_MS)
                runCurrent()

                uiOf(trailer).muted shouldBe true
            }

        @Test
        fun `3 - sound on lasts for this trailer only - a replay and the next page start muted`() =
            runTest {
                val trailer = playing()
                trailer.onSoundButton()
                factory.last.end()
                advanceTimeBy(DetailTrailer.PROGRESS_TICK_MS)
                runCurrent()

                trailer.onPlayPill()
                runCurrent()
                factory.last.firstFrame()
                runCurrent()
                uiOf(trailer).muted shouldBe true
                factory.last.calls shouldNotContain "setMuted(false)"

                val next = playing()
                uiOf(next).muted shouldBe true
            }

        @Test
        fun `2 - the screen stays on only while it plays - not loading, paused or after its end`() =
            runTest {
                val trailer = trailer()
                open(trailer)
                uiOf(trailer).keepsScreenOn shouldBe false

                factory.last.firstFrame()
                advanceTimeBy(DetailTrailer.AUTOPLAY_DELAY_MS)
                runCurrent()
                uiOf(trailer).keepsScreenOn shouldBe true

                trailer.pause()
                uiOf(trailer).keepsScreenOn shouldBe false
                trailer.onSoundButton()
                uiOf(trailer).keepsScreenOn shouldBe true

                factory.last.end()
                advanceTimeBy(DetailTrailer.PROGRESS_TICK_MS)
                runCurrent()
                uiOf(trailer).keepsScreenOn shouldBe false
            }

        @Test
        fun `4 - a tap on the picture pauses, and the button resumes`() =
            runTest {
                val trailer = playing()

                trailer.pause()
                stage(trailer) shouldBe TrailerStage.PAUSED

                trailer.onSoundButton()
                stage(trailer) shouldBe TrailerStage.PLAYING
                factory.last.calls shouldContainExactly listOf("prepare", "play", "pause", "play")
            }

        @Test
        fun `4 - paused with sound on gives focus back, and resuming asks for it again`() =
            runTest {
                val trailer = playing()
                trailer.onSoundButton()
                factory.last.focusHeld shouldBe true

                trailer.pause()
                factory.last.focusHeld shouldBe false
                uiOf(trailer).muted shouldBe false

                trailer.onSoundButton()
                factory.last.focusHeld shouldBe true
                uiOf(trailer).muted shouldBe false
            }

        @Test
        fun `4 - resuming with sound on when focus is refused resumes muted`() =
            runTest {
                val trailer = playing()
                trailer.onSoundButton()
                trailer.pause()
                factory.last.grantFocus = false

                trailer.onSoundButton()

                stage(trailer) shouldBe TrailerStage.PLAYING
                uiOf(trailer).muted shouldBe true
                factory.last.focusHeld shouldBe false
            }

        @Test
        fun `4 - scrolled out of view pauses, and scrolled back it stays paused`() =
            runTest {
                val trailer = playing()

                trailer.onHeroVisible(false)
                stage(trailer) shouldBe TrailerStage.PAUSED
                trailer.onHeroVisible(true)
                runCurrent()

                stage(trailer) shouldBe TrailerStage.PAUSED
                factory.last.calls shouldContainExactly listOf("prepare", "play", "pause")
            }

        @Test
        fun `5 - played to its end it goes back to the backdrop with Replay, never looping`() =
            runTest {
                val trailer = playing()
                val first = factory.last

                first.end()
                advanceTimeBy(DetailTrailer.PROGRESS_TICK_MS)
                runCurrent()

                stage(trailer) shouldBe TrailerStage.REPLAY
                uiOf(trailer).videoShown shouldBe false
                first.released shouldBe true
                factory.created.size shouldBe 1
            }

        @Test
        fun `5 - after a natural end, the first tap on Replay plays it, on the surface the hero kept`() =
            runTest {
                val surface = mockk<Surface>()
                val trailer = playing()
                trailer.onSurface(surface)
                factory.last.end()
                advanceTimeBy(DetailTrailer.PROGRESS_TICK_MS)
                runCurrent()
                advanceTimeBy(5_000)
                runCurrent()
                stage(trailer) shouldBe TrailerStage.REPLAY

                trailer.onPlayPill()
                runCurrent()

                factory.created.size shouldBe 2
                factory.last.attachedSurface shouldBeSameInstanceAs surface
                factory.last.firstFrame()
                runCurrent()
                stage(trailer) shouldBe TrailerStage.PLAYING
            }

        @Test
        fun `5 - Replay plays it again from the start, muted, without the opening second`() =
            runTest {
                val trailer = playing()
                factory.last.end()
                advanceTimeBy(DetailTrailer.PROGRESS_TICK_MS)
                runCurrent()

                trailer.onPlayPill()
                runCurrent()
                stage(trailer) shouldBe TrailerStage.PREPARING
                factory.last.firstFrame()
                runCurrent()

                stage(trailer) shouldBe TrailerStage.PLAYING
                factory.created.size shouldBe 2
                uiOf(trailer).muted shouldBe true
            }

        @Test
        fun `6 - on a metered network it offers the pill, and a tap plays it muted`() =
            runTest {
                environment.metered.value = true
                val trailer = trailer()
                open(trailer)

                stage(trailer) shouldBe TrailerStage.PILL
                factory.created.shouldBeEmpty()

                trailer.onPlayPill()
                runCurrent()
                factory.last.firstFrame()
                runCurrent()

                stage(trailer) shouldBe TrailerStage.PLAYING
                uiOf(trailer).muted shouldBe true
            }

        @Test
        fun `6 - metered with Also on mobile data plays on its own`() =
            runTest {
                environment.metered.value = true
                preferences.settings.value = TrailerSettings(enabled = true, onMobileData = true)
                val trailer = trailer()
                open(trailer)

                stage(trailer) shouldBe TrailerStage.PREPARING
            }

        @Test
        fun `6 - Remove animations or battery saver offers the pill`() =
            runTest {
                environment.reducedMotion = true
                val reduced = trailer()
                open(reduced)
                stage(reduced) shouldBe TrailerStage.PILL

                environment.reducedMotion = false
                environment.batterySaver = true
                val saver = trailer()
                open(saver)
                stage(saver) shouldBe TrailerStage.PILL
            }

        @Test
        fun `7 - the setting off is today's page, and nothing is asked`() =
            runTest {
                preferences.settings.value = TrailerSettings(enabled = false)
                val trailer = trailer()
                open(trailer)

                stage(trailer) shouldBe TrailerStage.NONE
                repository.asked.shouldBeEmpty()
                factory.created.shouldBeEmpty()
            }

        @Test
        fun `7 - no trailer (a stock server, or 404) is today's page`() =
            runTest {
                repository.answer = TrailerLookup.None
                val trailer = trailer()
                open(trailer)

                stage(trailer) shouldBe TrailerStage.NONE
                factory.created.shouldBeEmpty()
            }

        @Test
        fun `7 - episodes, seasons and another server's download never ask`() =
            runTest {
                for (subject in listOf(
                    TrailerSubject(TRAILER_ITEM_ID, ItemType.EPISODE, foreign = false),
                    TrailerSubject(TRAILER_ITEM_ID, ItemType.SEASON, foreign = false),
                    TrailerSubject(TRAILER_ITEM_ID, ItemType.MUSIC_ALBUM, foreign = false),
                    TrailerSubject(TRAILER_ITEM_ID, ItemType.MOVIE, foreign = true),
                )) {
                    val trailer = trailer(subject)
                    open(trailer)
                    stage(trailer) shouldBe TrailerStage.NONE
                }
                val series = trailer(TrailerSubject(TRAILER_ITEM_ID, ItemType.SERIES, foreign = false))
                open(series)

                repository.asked shouldContainExactly listOf(TRAILER_ITEM_ID)
                stage(series) shouldBe TrailerStage.PREPARING
            }

        @Test
        fun `8 - a load error stays on the backdrop and releases the player`() =
            runTest {
                val trailer = trailer()
                open(trailer)
                factory.last.fail()
                runCurrent()

                stage(trailer) shouldBe TrailerStage.NONE
                factory.last.released shouldBe true
            }

        @Test
        fun `8 - no first frame within three seconds stays on the backdrop`() =
            runTest {
                val trailer = trailer()
                open(trailer)
                advanceTimeBy(DetailTrailer.STALL_MS - 1)
                runCurrent()
                stage(trailer) shouldBe TrailerStage.PREPARING

                advanceTimeBy(1)
                runCurrent()

                stage(trailer) shouldBe TrailerStage.NONE
                factory.last.released shouldBe true
            }

        @Test
        fun `8 - an error while playing goes back to the backdrop`() =
            runTest {
                val trailer = playing()
                factory.last.fail()
                advanceTimeBy(DetailTrailer.PROGRESS_TICK_MS)
                runCurrent()

                stage(trailer) shouldBe TrailerStage.NONE
                factory.last.released shouldBe true
            }

        @Test
        fun `8 - offline nothing is asked`() =
            runTest {
                environment.online.value = false
                val trailer = trailer()
                open(trailer)

                stage(trailer) shouldBe TrailerStage.NONE
                repository.asked.shouldBeEmpty()
            }

        @Test
        fun `8 - an unanswered lookup is nothing for this page, asked once, and the next page asks again`() =
            runTest {
                repository.answer = TrailerLookup.Unavailable
                val trailer = trailer()
                open(trailer)
                trailer.onStopped()
                open(trailer)

                stage(trailer) shouldBe TrailerStage.NONE
                repository.asked.size shouldBe 1

                repository.answer = TrailerLookup.Available(TrailerAt)
                val next = trailer()
                open(next)
                repository.asked.size shouldBe 2
                stage(next) shouldBe TrailerStage.PREPARING
            }
    }

    /** What TalkBack hears, and the node it is on, through each change of the control. */
    @Nested
    inner class Announcements {
        private fun TestScope.pillPage(): DetailTrailer {
            environment.metered.value = true
            val trailer = trailer()
            open(trailer)
            stage(trailer) shouldBe TrailerStage.PILL
            return trailer
        }

        @Test
        fun `a tapped pill stays in place, marked as loading, until the trailer shows`() =
            runTest {
                val trailer = pillPage()

                trailer.onPlayPill()
                runCurrent()

                uiOf(trailer).stage shouldBe TrailerStage.PREPARING
                uiOf(trailer).tappedFrom shouldBe TrailerStage.PILL
            }

        @Test
        fun `an autoplay load keeps no pill`() =
            runTest {
                val trailer = trailer()
                open(trailer)

                uiOf(trailer).stage shouldBe TrailerStage.PREPARING
                uiOf(trailer).tappedFrom shouldBe null
            }

        @Test
        fun `playing is announced, muted`() =
            runTest {
                val trailer = playing()

                uiOf(trailer).notice shouldBe TrailerNotice.PLAYING
            }

        @Test
        fun `played to its end is announced as finished`() =
            runTest {
                val trailer = playing()
                factory.last.end()
                advanceTimeBy(DetailTrailer.PROGRESS_TICK_MS)
                runCurrent()

                uiOf(trailer).stage shouldBe TrailerStage.REPLAY
                uiOf(trailer).notice shouldBe TrailerNotice.FINISHED
            }

        @Test
        fun `a tapped trailer that fails goes back to its pill and says so`() =
            runTest {
                val trailer = pillPage()
                trailer.onPlayPill()
                runCurrent()
                factory.last.fail()
                runCurrent()

                uiOf(trailer).stage shouldBe TrailerStage.PILL
                uiOf(trailer).notice shouldBe TrailerNotice.FAILED
                factory.last.released shouldBe true
            }

        @Test
        fun `a tapped Replay that stalls goes back to Replay and says so`() =
            runTest {
                val trailer = playing()
                factory.last.end()
                advanceTimeBy(DetailTrailer.PROGRESS_TICK_MS)
                runCurrent()
                trailer.onPlayPill()
                runCurrent()
                advanceTimeBy(DetailTrailer.STALL_MS)
                runCurrent()

                uiOf(trailer).stage shouldBe TrailerStage.REPLAY
                uiOf(trailer).notice shouldBe TrailerNotice.FAILED
            }

        @Test
        fun `an autoplay failure stays silent`() =
            runTest {
                val trailer = trailer()
                open(trailer)
                factory.last.fail()
                runCurrent()

                uiOf(trailer) shouldBe TrailerUi()
            }

        @Test
        fun `a tapped load stopped by leaving goes back to its pill, silently`() =
            runTest {
                val trailer = pillPage()
                trailer.onPlayPill()
                runCurrent()
                trailer.onStopped()
                runCurrent()

                uiOf(trailer) shouldBe TrailerUi(stage = TrailerStage.PILL)
            }

        @Test
        fun `pausing, sound and leaving clear the last announcement`() =
            runTest {
                val trailer = playing()
                trailer.onSoundButton()
                uiOf(trailer).notice shouldBe null

                trailer.pause()
                uiOf(trailer).notice shouldBe null

                val replayed = playing()
                replayed.onStopped()
                uiOf(replayed).notice shouldBe null
            }
    }

    @Nested
    inner class Lifetime {
        @Test
        fun `leaving or backgrounding releases the player, and coming back offers Replay`() =
            runTest {
                val trailer = playing()
                val player = factory.last

                trailer.onStopped()
                runCurrent()

                player.released shouldBe true
                stage(trailer) shouldBe TrailerStage.REPLAY

                open(trailer)
                stage(trailer) shouldBe TrailerStage.REPLAY
                factory.created.size shouldBe 1
            }

        @Test
        fun `stopped before it showed, it does not play on its own again - the pill instead`() =
            runTest {
                val trailer = trailer()
                open(trailer)
                trailer.onStopped()
                runCurrent()
                factory.last.released shouldBe true
                stage(trailer) shouldBe TrailerStage.NONE

                open(trailer)

                stage(trailer) shouldBe TrailerStage.PILL
                repository.asked.size shouldBe 1
            }

        @Test
        fun `the page paused pauses the trailer`() =
            runTest {
                val trailer = playing()

                trailer.onResumed(false)

                stage(trailer) shouldBe TrailerStage.PAUSED
            }

        @Test
        fun `another playback starting stops and releases it, and nothing is drawn meanwhile`() =
            runTest {
                val trailer = playing()

                playback.busy.value = true
                runCurrent()

                factory.last.released shouldBe true
                stage(trailer) shouldBe TrailerStage.NONE

                playback.busy.value = false
                runCurrent()
                stage(trailer) shouldBe TrailerStage.REPLAY
            }

        @Test
        fun `something already playing when the page opens - no trailer and no pill`() =
            runTest {
                playback.busy.value = true
                environment.metered.value = true
                val trailer = trailer()
                open(trailer)

                stage(trailer) shouldBe TrailerStage.NONE
                factory.created.shouldBeEmpty()
            }

        @Test
        fun `the pill does nothing while another playback runs`() =
            runTest {
                environment.metered.value = true
                val trailer = trailer()
                open(trailer)
                playback.busy.value = true
                runCurrent()

                trailer.onPlayPill()
                runCurrent()

                factory.created.shouldBeEmpty()
            }

        @Test
        fun `close releases the player`() =
            runTest {
                val trailer = playing()

                trailer.close()

                factory.last.released shouldBe true
            }

        @Test
        fun `the surface goes to the player, and a stale one going away does not clear the current one`() =
            runTest {
                val trailer = trailer()
                val first = mockk<Surface>()
                val second = mockk<Surface>()
                trailer.onSurface(first)
                open(trailer)
                factory.last.attachedSurface shouldBeSameInstanceAs first

                trailer.onSurface(second)
                trailer.onSurfaceGone(first)
                factory.last.attachedSurface shouldBeSameInstanceAs second

                trailer.onSurfaceGone(second)
                factory.last.attachedSurface shouldBe null
            }
    }
}
