package dev.jellyboost.player.music

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.data.downloads.offline.DownloadedMedia
import dev.jellyboost.data.userdata.UserDataRepository
import dev.jellyboost.player.api.PlayerApi
import dev.jellyboost.player.report.PlaybackReporter
import dev.jellyboost.player.session.PlaybackKind
import io.kotest.matchers.collections.shouldContainExactly
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.junit.jupiter.api.Test

/**
 * The music ⇄ video handover as the server sees it: the controller wired to the real
 * [PlaybackReporter], with only the HTTP seam ([PlayerApi]) mocked.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MusicHandoverReportTest {
    private val harness = MusicControllerHarness()
    private val api = mockk<PlayerApi>(relaxed = true)
    private val userData = mockk<UserDataRepository>()
    private val connection = mockk<ConnectionStateProvider>()

    private val starts = mutableListOf<PlaybackStartInfo>()
    private val stops = mutableListOf<PlaybackStopInfo>()

    init {
        every { api.deviceId } returns "device-1"
        every { connection.state } returns MutableStateFlow(ConnectionState.ONLINE)
        coEvery { api.reportPlaybackStart(capture(starts)) } returns Unit
        coEvery { api.reportPlaybackStopped(capture(stops)) } returns Unit
        coEvery { userData.setPosition(any(), any()) } returns AppResult.Success(UserData())
        coEvery { userData.setReportedPosition(any(), any()) } returns AppResult.Success(UserData())
        coEvery { userData.setPlayed(any(), any()) } returns AppResult.Success(UserData())
    }

    @Test
    fun `a streamed track handed to a film sends exactly one Stopped, before the claim returns`() =
        harness.test {
            val controller = streamedController()
            controller.play(MusicFixtures.album(), startIndex = 1)
            runCurrent()
            starts.clear()

            harness.handover.claim(PlaybackKind.VIDEO) {}

            stops.map { it.itemId } shouldContainExactly listOf(MusicFixtures.TRACK_IDS[1])
            starts shouldContainExactly emptyList()
        }

    @Test
    fun `resuming a streamed queue after the film sends exactly one start for the resumed track`() =
        harness.test {
            val controller = streamedController()
            controller.play(MusicFixtures.album(), startIndex = 1)
            runCurrent()
            harness.handover.claim(PlaybackKind.VIDEO) {}
            runCurrent()
            harness.handover.releaseNow(PlaybackKind.VIDEO)
            starts.clear()
            stops.clear()

            controller.togglePlayPause()
            runCurrent()

            starts.map { it.itemId } shouldContainExactly listOf(MusicFixtures.TRACK_IDS[1])
            stops shouldContainExactly emptyList()
        }

    @Test
    fun `a downloaded queue tells the server nothing across the handover and still keeps its position`() =
        harness.test {
            val controller = streamedController()
            val downloaded = mockk<DownloadedMedia> { every { foreign } returns false }
            coEvery { downloaded.mediaUri } returns "file:///music/track.flac"
            coEvery { downloaded.mediaSourceId } returns "source-1"
            coEvery { downloaded.runTimeTicks } returns MusicFixtures.RUN_TIME_TICKS
            coEvery { harness.downloads.get(any()) } returns downloaded
            controller.play(MusicFixtures.album(), startIndex = 1)
            runCurrent()

            harness.handover.claim(PlaybackKind.VIDEO) {}
            runCurrent()
            harness.handover.releaseNow(PlaybackKind.VIDEO)
            controller.togglePlayPause()
            runCurrent()

            starts shouldContainExactly emptyList()
            stops shouldContainExactly emptyList()
            coVerify(exactly = 1) { userData.setPosition(MusicFixtures.TRACK_IDS[1].toString(), any()) }
        }

    private fun TestScope.streamedController(): MusicPlaybackController =
        harness.deviceShapedController(
            reporter =
                PlaybackReporter(
                    api = api,
                    userDataRepository = userData,
                    connectionState = connection,
                    detachedScope = backgroundScope,
                ),
        )
}
