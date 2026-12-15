package dev.jellyboost.player.session

import app.cash.turbine.test
import dev.jellyboost.core.common.music.MusicPlaybackState
import dev.jellyboost.core.common.music.MusicRepeatMode
import dev.jellyboost.player.PlayerFixtures
import dev.jellyboost.player.cast.CastAvailability
import dev.jellyboost.player.cast.CastDeviceState
import dev.jellyboost.player.cast.CastMetadata
import dev.jellyboost.player.cast.CastSessionCoordinator
import dev.jellyboost.player.cast.DetachedCast
import dev.jellyboost.player.music.MusicPlaybackController
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class HandoverPlaybackActivityTest {
    private val handover = PlaybackHandover()
    private val musicState = MutableStateFlow<MusicPlaybackState>(MusicPlaybackState.Idle)
    private val music = mockk<MusicPlaybackController>(relaxed = true) { every { state } returns musicState }
    private val detached = MutableStateFlow<DetachedCast?>(null)
    private val cast =
        mockk<CastSessionCoordinator> {
            every { this@mockk.detached } returns
                this@HandoverPlaybackActivityTest.detached
        }
    private val castState = MutableStateFlow<CastDeviceState>(CastDeviceState.Unavailable)
    private val availability =
        object : CastAvailability() {
            override val state: StateFlow<CastDeviceState> = castState

            override fun initialize(context: android.content.Context) = Unit
        }
    private val activity = HandoverPlaybackActivity(handover, music, { cast }, availability)

    private fun music(
        playing: Boolean,
        parked: Boolean = false,
    ) = MusicPlaybackState.Active(
        queue = emptyList(),
        currentIndex = 0,
        isPlaying = playing,
        positionMs = 0,
        durationMs = 0,
        shuffleEnabled = false,
        repeatMode = MusicRepeatMode.OFF,
        parked = parked,
    )

    @Test
    fun `busy while a film owns the player, and quiet again once it lets go`() =
        runTest {
            activity.busy.test {
                awaitItem() shouldBe false
                handover.claim(PlaybackKind.VIDEO) {}
                awaitItem() shouldBe true
                handover.release(PlaybackKind.VIDEO)
                awaitItem() shouldBe false
            }
        }

    @Test
    fun `a playing music queue is busy, a paused or parked one is not`() =
        runTest {
            activity.busy.test {
                awaitItem() shouldBe false
                musicState.value = music(playing = true)
                awaitItem() shouldBe true
                musicState.value = music(playing = false)
                awaitItem() shouldBe false
                musicState.value = music(playing = true, parked = true)
                expectNoEvents()
            }
        }

    @Test
    fun `a connected cast session or a film held on the television is busy`() =
        runTest {
            activity.busy.test {
                awaitItem() shouldBe false
                castState.value = CastDeviceState.Connected(deviceName = null)
                awaitItem() shouldBe true
                castState.value = CastDeviceState.Available
                awaitItem() shouldBe false
                detached.value = DetachedCast(PlayerFixtures.remoteSource(), CastMetadata(title = "A film"))
                awaitItem() shouldBe true
            }
        }
}
