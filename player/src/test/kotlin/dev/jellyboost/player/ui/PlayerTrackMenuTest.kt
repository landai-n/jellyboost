package dev.jellyboost.player.ui

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.player.PlayerFixtures
import dev.jellyboost.player.model.PlaybackQuality
import dev.jellyboost.player.model.PlaybackTrack
import dev.jellyboost.player.resolve.PlaybackResolveRequest
import dev.jellyboost.player.session.PlayerEvent
import dev.jellyboost.player.tracks.NO_SUBTITLES
import dev.jellyboost.player.tracks.entryFor
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Rule: playback starts on the server's chosen tracks, an explicit pick wins for the rest of the session, and the
 * pickers list one entry per language with forced subtitles folded into "Off".
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PlayerTrackMenuTest : PlayerViewModelFixture() {
    private val english = PlaybackTrack(index = 1, label = "English", language = "eng", codec = "ac3")
    private val french = PlaybackTrack(index = 2, label = "French", language = "fra", codec = "aac")
    private val frenchForced =
        PlaybackTrack(index = 3, label = "French Forced", language = "fra", codec = "subrip", isForced = true)
    private val englishFull = PlaybackTrack(index = 4, label = "English", language = "eng", codec = "subrip")

    private fun film(
        selectedAudioIndex: Int? = 1,
        selectedSubtitleIndex: Int? = null,
    ) = PlayerFixtures.remoteSource(
        audioTracks = listOf(english, french),
        subtitleTracks = listOf(frenchForced, englishFull),
        selectedAudioIndex = selectedAudioIndex,
        selectedSubtitleIndex = selectedSubtitleIndex,
    )

    private fun recordResolves(): MutableList<PlaybackResolveRequest> {
        val requests = mutableListOf<PlaybackResolveRequest>()
        coEvery { resolver.resolve(capture(requests)) } answers { AppResult.Success(film()) }
        return requests
    }

    // ---- the server's choice ---------------------------------------------------------------------

    @Test
    fun `the open asks for no track, and starts on the ones the server chose`() =
        runTest(dispatcher) {
            val requests = mutableListOf<PlaybackResolveRequest>()
            coEvery { resolver.resolve(capture(requests)) } returns
                AppResult.Success(film(selectedAudioIndex = 2, selectedSubtitleIndex = 3))

            val model = viewModel()
            advanceUntilIdle()
            playerHandle.emit(PlayerEvent.TracksChanged)
            advanceUntilIdle()

            requests.single().audioStreamIndex.shouldBeNull()
            requests.single().subtitleStreamIndex.shouldBeNull()
            model.uiState.value.selectedAudioIndex shouldBe 2
            model.uiState.value.selectedSubtitleIndex shouldBe 3
            playerHandle.selectedAudioIndices shouldContainExactly listOf(2)
            playerHandle.selectedSubtitleIndices shouldContainExactly listOf(3)
        }

    @Test
    fun `subtitles turned off stay off across a quality change`() =
        runTest(dispatcher) {
            coEvery { resolver.resolve(any()) } returns AppResult.Success(film(selectedSubtitleIndex = 4))
            val model = viewModel()
            advanceUntilIdle()
            model.selectSubtitleTrack(null)
            advanceUntilIdle()
            val requests = recordResolves()

            model.selectQuality(PlaybackQuality.LOW)
            advanceUntilIdle()

            requests.single().subtitleStreamIndex shouldBe PlayerViewModel.SUBTITLES_OFF
        }

    @Test
    fun `an audio switch the stream cannot make keeps subtitles off`() =
        runTest(dispatcher) {
            coEvery { resolver.resolve(any()) } returns AppResult.Success(film())
            val model = viewModel()
            advanceUntilIdle()
            playerHandle.trackSelectionSucceeds = false
            val requests = recordResolves()

            model.selectAudioTrack(2)
            advanceUntilIdle()

            requests.single().audioStreamIndex shouldBe 2
            requests.single().subtitleStreamIndex shouldBe PlayerViewModel.SUBTITLES_OFF
        }

    // ---- the menus -------------------------------------------------------------------------------

    @Test
    fun `the forced track is never listed, and shows as Off while it plays`() =
        runTest(dispatcher) {
            coEvery { resolver.resolve(any()) } returns
                AppResult.Success(film(selectedAudioIndex = 2, selectedSubtitleIndex = 3))
            val model = viewModel()
            advanceUntilIdle()

            val menu = model.uiState.value.subtitleMenu
            menu.map { it.index } shouldContainExactly listOf(3, 4)
            menu.entryFor(model.uiState.value.selectedSubtitleIndex)?.off shouldBe true
        }

    @Test
    fun `Off plays the forced track of the audio's language`() =
        runTest(dispatcher) {
            coEvery { resolver.resolve(any()) } returns
                AppResult.Success(film(selectedAudioIndex = 2, selectedSubtitleIndex = 4))
            val model = viewModel()
            advanceUntilIdle()

            model.selectSubtitleEntry(
                model.uiState.value.subtitleMenu
                    .first()
                    .index,
            )
            advanceUntilIdle()

            model.uiState.value.selectedSubtitleIndex shouldBe 3
        }

    @Test
    fun `switching audio while subtitles are off moves to the new language's forced track`() =
        runTest(dispatcher) {
            coEvery { resolver.resolve(any()) } returns AppResult.Success(film())
            val model = viewModel()
            advanceUntilIdle()

            model.selectAudioEntry(2)
            advanceUntilIdle()

            model.uiState.value.selectedAudioIndex shouldBe 2
            model.uiState.value.selectedSubtitleIndex shouldBe 3
            playerHandle.selectedSubtitleIndices.last() shouldBe 3
        }

    @Test
    fun `switching back drops the forced track the other language needed`() =
        runTest(dispatcher) {
            coEvery { resolver.resolve(any()) } returns
                AppResult.Success(film(selectedAudioIndex = 2, selectedSubtitleIndex = 3))
            val model = viewModel()
            advanceUntilIdle()

            model.selectAudioEntry(1)
            advanceUntilIdle()

            model.uiState.value.selectedSubtitleIndex
                .shouldBeNull()
        }

    @Test
    fun `full subtitles survive an audio switch`() =
        runTest(dispatcher) {
            coEvery { resolver.resolve(any()) } returns AppResult.Success(film(selectedSubtitleIndex = 4))
            val model = viewModel()
            advanceUntilIdle()
            val before = playerHandle.selectedSubtitleIndices.size

            model.selectAudioEntry(2)
            advanceUntilIdle()

            model.uiState.value.selectedSubtitleIndex shouldBe 4
            playerHandle.selectedSubtitleIndices shouldHaveSize before
        }

    @Test
    fun `an audio switch that needs the server asks for the forced track in the same negotiation`() =
        runTest(dispatcher) {
            coEvery { resolver.resolve(any()) } returns AppResult.Success(film())
            val model = viewModel()
            advanceUntilIdle()
            playerHandle.trackSelectionSucceeds = false
            val requests = recordResolves()

            model.selectAudioEntry(2)
            advanceUntilIdle()

            requests.single().audioStreamIndex shouldBe 2
            requests.single().subtitleStreamIndex shouldBe 3
        }

    @Test
    fun `a language the download holds under another stream plays from the file`() =
        runTest(dispatcher) {
            val sidecar =
                PlaybackTrack(index = 0, label = "English", language = "eng", codec = "subrip", isExternal = true)
            val embedded =
                PlaybackTrack(index = 7, label = "English", language = "eng", codec = "subrip", isDefaultFlagged = true)
            coEvery { resolver.resolve(any()) } returns
                AppResult.Success(
                    PlayerFixtures.localSource(
                        subtitleTracks = listOf(sidecar),
                        allSubtitleTracks = listOf(sidecar, embedded),
                    ),
                )
            val model = viewModel()
            advanceUntilIdle()
            val entry = model.uiState.value.subtitleMenu[1]
            entry.index shouldBe 7

            model.selectSubtitleEntry(entry.index)
            advanceUntilIdle()

            playerHandle.selectedSubtitleIndices.last() shouldBe 0
            coVerify(exactly = 1) { resolver.resolve(any()) }
        }

    @Test
    fun `Off with no forced track turns subtitles off`() =
        runTest(dispatcher) {
            coEvery { resolver.resolve(any()) } returns AppResult.Success(film(selectedSubtitleIndex = 4))
            val model = viewModel()
            advanceUntilIdle()
            model.uiState.value.subtitleMenu
                .first()
                .index shouldBe NO_SUBTITLES

            model.selectSubtitleEntry(null)
            advanceUntilIdle()

            model.uiState.value.selectedSubtitleIndex
                .shouldBeNull()
        }
}
