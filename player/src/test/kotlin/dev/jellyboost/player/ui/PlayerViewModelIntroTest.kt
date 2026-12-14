package dev.jellyboost.player.ui

import androidx.media3.common.PlaybackException
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.player.PlayMethod
import dev.jellyboost.player.PlayerFixtures
import dev.jellyboost.player.intro.IntroSource
import dev.jellyboost.player.intro.QueuedIntro
import dev.jellyboost.player.model.PlaybackMediaItemSpec
import dev.jellyboost.player.model.PlaybackQuality
import dev.jellyboost.player.model.PlaybackSnapshot
import dev.jellyboost.player.model.PlaybackTrack
import dev.jellyboost.player.model.RemotePlaybackMediaSource
import dev.jellyboost.player.resolve.PlaybackResolveRequest
import dev.jellyboost.player.session.PlayerEvent
import dev.jellyboost.player.syncplay.SyncPlayPhase
import dev.jellyboost.player.syncplay.SyncPlayState
import dev.jellyboost.player.syncplay.group
import dev.jellyboost.player.syncplay.model.SyncPlayGroupState
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Intros queued ahead of the film in one playlist. What is pinned hardest is identity: while an intro
 * plays, nothing — no start, progress or stop report, no saved position, no segment or up-next decision,
 * no track choice — is attributed to the film, and the intro's own reports carry the intro's id.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PlayerViewModelIntroTest : PlayerViewModelFixture() {
    private val feature =
        PlayerFixtures.remoteSource(
            playMethod = PlayMethod.DIRECT_PLAY,
            startPositionTicks = 0L,
            audioTracks =
                listOf(
                    PlaybackTrack(index = 1, label = "English", language = "eng", codec = "ac3"),
                    PlaybackTrack(index = 2, label = "French", language = "fra", codec = "aac"),
                ),
            selectedAudioIndex = 1,
        )
    private val firstIntro = introSource(FIRST_INTRO_ID)
    private val secondIntro = introSource(SECOND_INTRO_ID)

    private val fakeIntros = FakeIntroSource(listOf(queued(firstIntro), queued(secondIntro)))

    override val introSource: IntroSource get() = fakeIntros

    @BeforeEach
    fun playFromTheStart() {
        coEvery { resolver.resolve(any()) } returns AppResult.Success(feature)
    }

    private fun fromTheStart() = navArgs(PlayerViewModel.ARG_START_TICKS to 0L)

    // ---- queueing ------------------------------------------------------------------------------

    @Test
    fun `queues the intros ahead of the film and reports only the intro on screen`() =
        runTest(dispatcher) {
            val model = viewModel(fromTheStart())
            advanceUntilIdle()

            playerHandle.preparedIntros.single().map { it.mediaId } shouldContainExactly
                listOf(FIRST_INTRO_ID.toString(), SECOND_INTRO_ID.toString())
            coVerify(exactly = 1) { reporter.reportIntroStart(firstIntro) }
            coVerify(exactly = 0) { reporter.reportStart(any(), any()) }
            verify(exactly = 0) { reporter.startReporting(any(), any(), any()) }
            model.uiState.value.intro shouldBe IntroProgress(number = 1, count = 2)
        }

    @Test
    fun `with no intros the film opens exactly as before`() =
        runTest(dispatcher) {
            fakeIntros.queue = emptyList()
            val model = viewModel(fromTheStart())
            advanceUntilIdle()

            playerHandle.preparedIntros.shouldBeEmpty()
            playerHandle.prepared.single().startPositionMs shouldBe 0L
            coVerify(exactly = 1) { reporter.reportStart(feature, any()) }
            verify(exactly = 1) { reporter.startReporting(any(), any(), any()) }
            coVerify(exactly = 0) { reporter.reportIntroStart(any()) }
            model.uiState.value.intro
                .shouldBeNull()
        }

    // ---- skip rules ----------------------------------------------------------------------------

    @Test
    fun `a resumed film asks for no intros`() =
        runTest(dispatcher) {
            viewModel()
            advanceUntilIdle()

            fakeIntros.listed shouldBe 0
            playerHandle.preparedIntros.shouldBeEmpty()
        }

    @Test
    fun `a film opened in a group asks for no intros`() =
        runTest(dispatcher) {
            syncPlayState.value = SyncPlayState.InGroup(group(), null, SyncPlayGroupState.Paused, SyncPlayPhase.Paused)
            viewModel(fromTheStart())
            advanceUntilIdle()

            fakeIntros.listed shouldBe 0
            playerHandle.preparedIntros.shouldBeEmpty()
        }

    @Test
    fun `joining a group mid-intro starts the film`() =
        runTest(dispatcher) {
            val model = viewModel(fromTheStart())
            advanceUntilIdle()

            syncPlayState.value = SyncPlayState.InGroup(group(), null, SyncPlayGroupState.Paused, SyncPlayPhase.Paused)
            advanceUntilIdle()

            playerHandle.skipsToFeature shouldBe 1
            model.uiState.value.intro
                .shouldBeNull()
            coVerify(exactly = 1) { reporter.reportStart(feature, any()) }
        }

    // ---- identity --------------------------------------------------------------------------------

    @Test
    fun `leaving mid-intro stops the intro as itself and never reports the film`() =
        runTest(dispatcher) {
            val handle = fromTheStart()
            val model = viewModel(handle)
            advanceUntilIdle()
            playerHandle.snapshot = introReading(positionMs = 40_000L)
            model.onTick(playerHandle.snapshot)

            model.releaseSession()
            advanceUntilIdle()

            verify(exactly = 1) {
                reporter.closeIntrosDetached(
                    firstIntro,
                    introReading(positionMs = 40_000L),
                    listOf(secondIntro, feature),
                )
            }
            verify(exactly = 0) { reporter.reportStopDetached(any(), any()) }
            coVerify(exactly = 0) { reporter.reportStop(any(), any()) }
            handle.get<Long>(PlayerViewModel.KEY_LIVE_POSITION_TICKS).shouldBeNull()
        }

    @Test
    fun `the seek bar follows the intro while nothing of the film's is offered`() =
        runTest(dispatcher) {
            coEvery { segmentLoader.load(any()) } returns listOf(intro)
            val model = viewModel(fromTheStart())
            advanceUntilIdle()

            model.onTick(introReading(positionMs = 60_000L))

            model.position.value.positionMs shouldBe 60_000L
            model.uiState.value.durationMs shouldBe INTRO_DURATION_MS
            model.uiState.value.skippableSegment
                .shouldBeNull()
        }

    @Test
    fun `the film's segments are offered once the film plays`() =
        runTest(dispatcher) {
            coEvery { segmentLoader.load(any()) } returns listOf(intro)
            val model = viewModel(fromTheStart())
            advanceUntilIdle()
            model.skipIntros()

            model.onTick(PlaybackSnapshot(positionMs = 60_000L, isPlaying = true, mediaId = feature.itemId.toString()))

            model.uiState.value.skippableSegment shouldBe intro
        }

    @Test
    fun `the film's pending track choice waits for the film`() =
        runTest(dispatcher) {
            viewModel(fromTheStart())
            advanceUntilIdle()

            playerHandle.emit(PlayerEvent.TracksChanged)
            advanceUntilIdle()
            playerHandle.selectedAudioIndices.shouldBeEmpty()

            playerHandle.snapshot = PlaybackSnapshot(mediaId = feature.itemId.toString())
            playerHandle.emit(PlayerEvent.MediaItemChanged(SECOND_INTRO_ID.toString(), automatic = true))
            playerHandle.emit(PlayerEvent.MediaItemChanged(feature.itemId.toString(), automatic = true))
            playerHandle.emit(PlayerEvent.TracksChanged)
            advanceUntilIdle()

            playerHandle.selectedAudioIndices shouldContainExactly listOf(1)
        }

    // ---- flowing through ---------------------------------------------------------------------------

    @Test
    fun `an intro that plays out flows into the next and then into the film`() =
        runTest(dispatcher) {
            val model = viewModel(fromTheStart())
            advanceUntilIdle()

            playerHandle.emit(PlayerEvent.MediaItemChanged(SECOND_INTRO_ID.toString(), automatic = true))
            advanceUntilIdle()

            verify(exactly = 1) { reporter.closeIntrosDetached(firstIntro, ended(FIRST_INTRO_ID), emptyList()) }
            coVerify(exactly = 1) { reporter.reportIntroStart(secondIntro) }
            model.uiState.value.intro shouldBe IntroProgress(number = 2, count = 2)
            coVerify(exactly = 0) { reporter.reportStart(any(), any()) }

            playerHandle.emit(PlayerEvent.MediaItemChanged(feature.itemId.toString(), automatic = true))
            advanceUntilIdle()

            verify(exactly = 1) { reporter.closeIntrosDetached(secondIntro, ended(SECOND_INTRO_ID), emptyList()) }
            coVerify(exactly = 1) { reporter.reportStart(feature, any()) }
            verify(exactly = 1) { reporter.startReporting(any(), any(), any()) }
            model.uiState.value.intro
                .shouldBeNull()
            model.uiState.value.durationMs shouldBe PlayerFixtures.RUN_TIME_TICKS / 10_000L
            // One negotiation for the whole playlist: the film was resolved before the first intro.
            coVerify(exactly = 1) { resolver.resolve(any()) }
        }

    @Test
    fun `skip goes straight to the film without re-negotiating it`() =
        runTest(dispatcher) {
            val model = viewModel(fromTheStart())
            advanceUntilIdle()
            playerHandle.snapshot = introReading(positionMs = 12_000L)

            model.skipIntros()
            advanceUntilIdle()

            playerHandle.skipsToFeature shouldBe 1
            verify(exactly = 1) {
                reporter.closeIntrosDetached(firstIntro, introReading(positionMs = 12_000L), listOf(secondIntro))
            }
            coVerify(exactly = 1) { reporter.reportStart(feature, any()) }
            coVerify(exactly = 1) { resolver.resolve(any()) }
            model.uiState.value.intro
                .shouldBeNull()
        }

    @Test
    fun `skip closes the intros once even when the player reports the move from inside the seek`() =
        runTest(dispatcher) {
            val model = viewModel(fromTheStart())
            advanceUntilIdle()
            playerHandle.snapshot = introReading(positionMs = 12_000L)
            // ExoPlayer's seekTo delivers onMediaItemTransition before it returns, and on the main thread the
            // event reaches the ViewModel inline.
            playerHandle.duringSkip = {
                model.onPlayerEvent(PlayerEvent.MediaItemChanged(feature.itemId.toString(), automatic = false))
            }

            model.skipIntros()
            advanceUntilIdle()

            verify(exactly = 1) { reporter.closeIntrosDetached(any(), any(), any()) }
            coVerify(exactly = 1) { reporter.reportStart(feature, any()) }
            verify(exactly = 1) { reporter.startReporting(any(), any(), any()) }
        }

    @Test
    fun `the film reached leaves the playlist the film alone`() =
        runTest(dispatcher) {
            viewModel(fromTheStart())
            advanceUntilIdle()

            playerHandle.emit(PlayerEvent.MediaItemChanged(SECOND_INTRO_ID.toString(), automatic = true))
            advanceUntilIdle()
            playerHandle.droppedIntros shouldBe 0

            playerHandle.emit(PlayerEvent.MediaItemChanged(feature.itemId.toString(), automatic = true))
            advanceUntilIdle()

            // A media-session "previous" then has no intro to go back to.
            playerHandle.droppedIntros shouldBe 1
        }

    @Test
    fun `skipping also leaves the playlist the film alone`() =
        runTest(dispatcher) {
            val model = viewModel(fromTheStart())
            advanceUntilIdle()

            model.skipIntros()
            advanceUntilIdle()

            playerHandle.droppedIntros shouldBe 1
        }

    @Test
    fun `each start after an intro is handed to the reporter after that intro's close`() =
        runTest(dispatcher) {
            viewModel(fromTheStart())
            advanceUntilIdle()

            playerHandle.emit(PlayerEvent.MediaItemChanged(SECOND_INTRO_ID.toString(), automatic = true))
            advanceUntilIdle()
            playerHandle.emit(PlayerEvent.MediaItemChanged(feature.itemId.toString(), automatic = true))
            advanceUntilIdle()

            // The reporter sends each start behind every close handed to it before (`PlaybackReporterIntroTest`).
            coVerifyOrder {
                reporter.closeIntrosDetached(firstIntro, any(), any())
                reporter.reportIntroStart(secondIntro)
                reporter.closeIntrosDetached(secondIntro, any(), any())
                reporter.reportStart(feature, any())
            }
        }

    @Test
    fun `each item of the playlist is opened with the reporter before its start is handed over`() =
        runTest(dispatcher) {
            viewModel(fromTheStart())
            advanceUntilIdle()

            playerHandle.emit(PlayerEvent.MediaItemChanged(SECOND_INTRO_ID.toString(), automatic = true))
            advanceUntilIdle()
            playerHandle.emit(PlayerEvent.MediaItemChanged(feature.itemId.toString(), automatic = true))
            advanceUntilIdle()

            // Opened before the launched start, ahead of the ticker armed in the same step: a release landing
            // while the start waits behind the intro's close is judged against this play (`PlaybackReporterIntroTest`).
            coVerifyOrder {
                reporter.sessionOpened(firstIntro.itemId)
                reporter.reportIntroStart(firstIntro)
                reporter.closeIntrosDetached(firstIntro, any(), any())
                reporter.sessionOpened(secondIntro.itemId)
                reporter.reportIntroStart(secondIntro)
                reporter.closeIntrosDetached(secondIntro, any(), any())
                reporter.sessionOpened(feature.itemId)
                reporter.startReporting(any(), any(), any())
            }
        }

    @Test
    fun `the group is told the film is at its start while an intro plays`() =
        runTest(dispatcher) {
            val model = viewModel(fromTheStart())
            advanceUntilIdle()
            playerHandle.snapshot = introReading(positionMs = 70_000L)

            val told = model.snapshot()

            told.itemId shouldBe feature.itemId
            told.positionTicks shouldBe 0L
        }

    // ---- failures and re-negotiations ----------------------------------------------------------------

    @Test
    fun `a quality change during an intro closes the intros and re-negotiates the film alone`() =
        runTest(dispatcher) {
            val requests = mutableListOf<PlaybackResolveRequest>()
            coEvery { resolver.resolve(capture(requests)) } returns AppResult.Success(feature)
            val model = viewModel(fromTheStart())
            advanceUntilIdle()
            playerHandle.snapshot = introReading(positionMs = 20_000L)

            model.selectQuality(PlaybackQuality.LOW)
            advanceUntilIdle()

            verify(exactly = 1) {
                reporter.closeIntrosDetached(firstIntro, introReading(positionMs = 20_000L), listOf(secondIntro))
            }
            requests.last().maxStreamingBitrate shouldBe PlaybackQuality.LOW.maxStreamingBitrate
            requests.last().startPositionTicks shouldBe 0L
            playerHandle.preparedIntros.size shouldBe 1
            coVerify(exactly = 0) { reporter.reportStop(feature, introReading(positionMs = 20_000L)) }
            model.uiState.value.intro
                .shouldBeNull()
        }

    @Test
    fun `a new item during an intro stops the intro as itself and every encoder queued after it`() =
        runTest(dispatcher) {
            val model = viewModel(fromTheStart())
            advanceUntilIdle()
            val reading = introReading(positionMs = 25_000L)
            playerHandle.snapshot = reading

            model.loadItem(UUID.fromString("66666666-6666-4666-8666-666666666666"), startPositionTicks = 0L)
            advanceUntilIdle()

            coVerify(exactly = 1) { reporter.reportIntroStop(firstIntro, reading) }
            coVerify(exactly = 1) { reporter.stopTranscoding(secondIntro) }
            coVerify(exactly = 1) { reporter.stopTranscoding(feature) }
            coVerify(exactly = 0) { reporter.reportStop(feature, any()) }
        }

    @Test
    fun `an intro that fails plays the film alone from its start`() =
        runTest(dispatcher) {
            val requests = mutableListOf<PlaybackResolveRequest>()
            coEvery { resolver.resolve(capture(requests)) } returns AppResult.Success(feature)
            val model = viewModel(fromTheStart())
            advanceUntilIdle()
            playerHandle.snapshot = introReading(positionMs = 5_000L)

            playerHandle.emit(PlayerEvent.Error(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, "gone"))
            advanceUntilIdle()

            requests.size shouldBe 2
            requests.last().startPositionTicks shouldBe 0L
            playerHandle.preparedIntros.size shouldBe 1
            playerHandle.prepared.last().startPositionMs shouldBe 0L
            model.uiState.value.errorMessage
                .shouldBeNull()
            model.uiState.value.intro
                .shouldBeNull()
            verify(exactly = 1) { reporter.closeIntrosDetached(firstIntro, any(), listOf(secondIntro)) }
        }

    @Test
    fun `a track change during an intro re-negotiates the film from its start`() =
        runTest(dispatcher) {
            val requests = mutableListOf<PlaybackResolveRequest>()
            coEvery { resolver.resolve(capture(requests)) } returns AppResult.Success(feature)
            val model = viewModel(fromTheStart())
            advanceUntilIdle()
            playerHandle.snapshot = introReading(positionMs = 30_000L)

            model.selectAudioTrack(2)
            advanceUntilIdle()

            // Never offered to the intro's own tracks.
            playerHandle.selectedAudioIndices.shouldBeEmpty()
            requests.last().audioStreamIndex shouldBe 2
            requests.last().startPositionTicks shouldBe 0L
            model.uiState.value.intro
                .shouldBeNull()
        }

    // ---- fixture ----------------------------------------------------------------------------------

    private fun introReading(positionMs: Long) =
        PlaybackSnapshot(
            positionMs = positionMs,
            durationMs = INTRO_DURATION_MS,
            isPlaying = true,
            mediaId = FIRST_INTRO_ID.toString(),
        )

    private fun ended(id: UUID) = PlaybackSnapshot(hasEnded = true, mediaId = id.toString())

    private fun introSource(id: UUID): RemotePlaybackMediaSource =
        PlayerFixtures.remoteSource(startPositionTicks = 0L).copy(
            itemId = id,
            mediaSourceId = id.toString(),
            playSessionId = "intro-$id",
            runTimeTicks = INTRO_DURATION_MS * 10_000L,
        )

    private fun queued(source: RemotePlaybackMediaSource) =
        QueuedIntro(source, PlaybackMediaItemSpec(mediaId = source.itemId.toString(), uri = "https://server/i"))

    /** Records how often the list was asked for; answers whatever [queue] holds. */
    private class FakeIntroSource(
        var queue: List<QueuedIntro>,
    ) : IntroSource {
        var listed = 0
            private set

        override suspend fun introIds(itemId: UUID): List<UUID> {
            listed++
            return queue.map { it.source.itemId }
        }

        override suspend fun resolve(
            ids: List<UUID>,
            feature: RemotePlaybackMediaSource,
        ): List<QueuedIntro> = queue.filter { it.source.itemId in ids }
    }

    private companion object {
        val FIRST_INTRO_ID: UUID = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val SECOND_INTRO_ID: UUID = UUID.fromString("22222222-2222-4222-8222-222222222222")
        const val INTRO_DURATION_MS = 90_000L
    }
}
