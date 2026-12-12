package dev.jellyboost.player.session

import dev.jellyboost.core.common.music.MusicPlaybackState
import dev.jellyboost.core.common.playback.NowPlaying
import dev.jellyboost.player.PlayerFixtures
import dev.jellyboost.player.cast.CastMetadata
import dev.jellyboost.player.cast.CastSessionCoordinator
import dev.jellyboost.player.cast.DetachedCast
import dev.jellyboost.player.music.MusicPlaybackController
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class PlaybackStopSignOutHookTest {
    private val handover = PlaybackHandover()
    private val musicState = MutableStateFlow<MusicPlaybackState>(MusicPlaybackState.Idle)
    private val music =
        mockk<MusicPlaybackController>(relaxed = true) {
            every { state } returns musicState
        }
    private val transcript = mutableListOf<String>()
    private val detached = MutableStateFlow<DetachedCast?>(null)
    private val cast =
        mockk<CastSessionCoordinator> {
            every { this@mockk.detached } returns this@PlaybackStopSignOutHookTest.detached
            coEvery { endDetachedForSessionLeave() } answers {
                transcript += "cast ended"
                false
            }
        }

    @Test
    fun `leaving a session stops the film with its stop report, then ends the music queue`() =
        runTest {
            handover.claim(PlaybackKind.VIDEO) { transcript += "video stop report" }
            coEvery { music.stopAndAwait() } answers { transcript += "music ended" }

            PlaybackStopSignOutHook(handover, { music }, { cast }).onSignOut()

            transcript.shouldContainExactly("cast ended", "video stop report", "music ended")
            handover.currentOwner shouldBe null
        }

    @Test
    fun `nothing playing still ends a parked music queue`() =
        runTest {
            PlaybackStopSignOutHook(handover, { music }, { cast }).onSignOut()

            coVerify(exactly = 1) { music.stopAndAwait() }
        }

    @Test
    fun `a film owning the player is what is playing`() =
        runTest {
            handover.claim(PlaybackKind.VIDEO) {}

            HandoverActivePlayback(handover, music, { cast }).current() shouldBe
                NowPlaying(NowPlaying.Kind.VIDEO, title = null)
        }

    @Test
    fun `a film left casting with no screen open is what is playing`() {
        detached.value = DetachedCast(PlayerFixtures.remoteSource(), CastMetadata(title = "A film"))

        HandoverActivePlayback(handover, music, { cast }).current() shouldBe
            NowPlaying(NowPlaying.Kind.VIDEO, title = "A film")
    }

    @Test
    fun `nothing is playing with no owner and an idle queue`() {
        HandoverActivePlayback(handover, music, { cast }).current() shouldBe null
    }
}
