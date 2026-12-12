package dev.jellyboost.player.ui

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.player.PlayerFixtures
import dev.jellyboost.player.intro.IntroSource
import dev.jellyboost.player.intro.QueuedIntro
import dev.jellyboost.player.model.PlaybackMediaItemSpec
import dev.jellyboost.player.model.PlaybackSnapshot
import dev.jellyboost.player.model.RemotePlaybackMediaSource
import dev.jellyboost.player.resolve.PlaybackResolveRequest
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * A receiver connecting while an intro plays: the phone's reading is the intro's, so it must neither
 * position the film on the television nor close the film's session (which never started) — the intro is
 * closed as itself and the film goes over from its own start, alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PlayerViewModelCastIntroTest : PlayerViewModelCastFixture() {
    private val feature = PlayerFixtures.remoteSource(startPositionTicks = 0L)
    private val trailer: RemotePlaybackMediaSource =
        PlayerFixtures.remoteSource().copy(itemId = INTRO_ID, mediaSourceId = INTRO_ID.toString(), playSessionId = "i")

    override val introSource: IntroSource =
        object : IntroSource {
            override suspend fun introIds(itemId: UUID): List<UUID> = listOf(INTRO_ID)

            override suspend fun resolve(
                ids: List<UUID>,
                feature: RemotePlaybackMediaSource,
            ): List<QueuedIntro> =
                listOf(
                    QueuedIntro(
                        trailer,
                        PlaybackMediaItemSpec(mediaId = INTRO_ID.toString(), uri = "https://server/i"),
                    ),
                )
        }

    @Test
    fun `a receiver that connects mid-intro gets the film from its start, alone`() =
        runTest(dispatcher) {
            val requests = mutableListOf<PlaybackResolveRequest>()
            coEvery { resolver.resolve(capture(requests)) } returns AppResult.Success(feature)
            castViewModel(navArgs(PlayerViewModel.ARG_START_TICKS to 0L))
            advanceUntilIdle()
            local.preparedIntros.size shouldBe 1
            val midIntro = PlaybackSnapshot(positionMs = 40_000L, isPlaying = true, mediaId = INTRO_ID.toString())
            local.snapshot = midIntro

            framework.onSessionStarted("Living Room TV")
            advanceUntilIdle()

            requests.last().castTarget shouldBe true
            requests.last().startPositionTicks shouldBe 0L
            castHandle.preparedIntros.shouldBeEmpty()
            coVerify(exactly = 1) { reporter.reportIntroStop(trailer, midIntro) }
            coVerify(exactly = 1) { reporter.stopTranscoding(feature) }
            coVerify(exactly = 0) { reporter.reportStop(feature, midIntro) }
        }

    private companion object {
        val INTRO_ID: UUID = UUID.fromString("55555555-5555-4555-8555-555555555555")
    }
}
