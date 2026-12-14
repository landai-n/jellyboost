package dev.jellyboost.player.report

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.data.userdata.UserDataRepository
import dev.jellyboost.player.PlayMethod
import dev.jellyboost.player.PlayerFixtures
import dev.jellyboost.player.api.PlayerApi
import dev.jellyboost.player.model.PlaybackSnapshot
import dev.jellyboost.player.model.RemotePlaybackMediaSource
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Identity, for a player that holds more than one item: a reading of an intro queued ahead of the film
 * writes nothing to the film, and an intro reports as its own item — to the server only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackReporterIntroTest {
    private val api = mockk<PlayerApi>(relaxed = true)
    private val userDataRepository = mockk<UserDataRepository>()
    private val connectionState = mockk<ConnectionStateProvider>()

    private val feature = PlayerFixtures.remoteSource()
    private val intro: RemotePlaybackMediaSource =
        PlayerFixtures.remoteSource(playMethod = PlayMethod.TRANSCODE).copy(
            itemId = INTRO_ID,
            mediaSourceId = INTRO_ID.toString(),
            playSessionId = INTRO_SESSION,
            runTimeTicks = INTRO_RUN_TIME_TICKS,
        )

    @BeforeEach
    fun setUp() {
        every { api.deviceId } returns "device-1"
        every { connectionState.state } returns MutableStateFlow(ConnectionState.ONLINE)
        coEvery { userDataRepository.setPosition(any(), any()) } returns AppResult.Success(UserData())
        coEvery { userDataRepository.setReportedPosition(any(), any()) } returns AppResult.Success(UserData())
        coEvery { userDataRepository.setPlayed(any(), any()) } returns AppResult.Success(UserData())
    }

    // ---- the film, read on an intro -------------------------------------------------------------------

    @Test
    fun `a progress tick read on an intro writes nothing for the film`() =
        runTest {
            reporter().reportProgress(feature, introReading(positionMs = 45_000L))

            coVerify(exactly = 0) { api.reportPlaybackProgress(any()) }
            coVerify(exactly = 0) { userDataRepository.setPosition(any(), any()) }
        }

    @Test
    fun `a stop read on an intro closes the film without a position and keeps its data`() =
        runTest {
            val info = slot<PlaybackStopInfo>()
            coEvery { api.reportPlaybackStopped(capture(info)) } just Runs

            reporter().reportStop(feature, introReading(positionMs = 45_000L))

            info.captured.itemId shouldBe feature.itemId
            info.captured.positionTicks shouldBe null
            info.captured.failed shouldBe true
            coVerify(exactly = 0) { userDataRepository.setPosition(any(), any()) }
            coVerify(exactly = 0) { userDataRepository.setPlayed(any(), any()) }
        }

    @Test
    fun `an intro that ended is not the film ending`() =
        runTest {
            val info = slot<PlaybackStopInfo>()
            coEvery { api.reportPlaybackStopped(capture(info)) } just Runs

            reporter().reportStop(feature, PlaybackSnapshot(hasEnded = true, mediaId = INTRO_ID.toString()))

            info.captured.failed shouldBe true
            coVerify(exactly = 0) { userDataRepository.setPlayed(any(), any()) }
        }

    @Test
    fun `a reading that names the film is still the film's`() =
        runTest {
            reporter().reportProgress(
                feature,
                PlaybackSnapshot(positionMs = 45_000L, mediaId = feature.itemId.toString()),
            )

            coVerify(exactly = 1) { userDataRepository.setPosition(feature.itemId.toString(), 450_000_000L) }
        }

    // ---- the intro, as itself --------------------------------------------------------------------------

    @Test
    fun `an intro starts as its own item, from zero`() =
        runTest {
            val info = slot<PlaybackStartInfo>()
            coEvery { api.reportPlaybackStart(capture(info)) } just Runs

            reporter().reportIntroStart(intro)

            info.captured.itemId shouldBe INTRO_ID
            info.captured.playSessionId shouldBe INTRO_SESSION
            info.captured.positionTicks shouldBe 0L
        }

    @Test
    fun `an intro that played out stops at its runtime and kills its encoder, writing nothing locally`() =
        runTest {
            val info = slot<PlaybackStopInfo>()
            coEvery { api.reportPlaybackStopped(capture(info)) } just Runs

            reporter().reportIntroStop(intro, PlaybackSnapshot(hasEnded = true, mediaId = INTRO_ID.toString()))

            info.captured.itemId shouldBe INTRO_ID
            info.captured.positionTicks shouldBe INTRO_RUN_TIME_TICKS
            info.captured.failed shouldBe false
            coVerify(exactly = 1) { api.stopEncodingProcess("device-1", INTRO_SESSION) }
            coVerify(exactly = 0) { userDataRepository.setPosition(any(), any()) }
            coVerify(exactly = 0) { userDataRepository.setPlayed(any(), any()) }
        }

    @Test
    fun `an intro stopped on a reading of something else carries no position`() =
        runTest {
            val info = slot<PlaybackStopInfo>()
            coEvery { api.reportPlaybackStopped(capture(info)) } just Runs

            reporter().reportIntroStop(
                intro,
                PlaybackSnapshot(positionMs = 9_000L, mediaId = feature.itemId.toString()),
            )

            info.captured.positionTicks shouldBe null
            info.captured.failed shouldBe true
        }

    @Test
    fun `closing an intro phase kills every encoder the playlist may have buffered`() =
        runTest {
            val later = intro.copy(itemId = UUID.randomUUID(), playSessionId = "later")
            val transcodedFeature = feature.copy(playMethod = PlayMethod.TRANSCODE, playSessionId = "film")

            reporter().closeIntrosDetached(intro, introReading(positionMs = 3_000L), listOf(later, transcodedFeature))
            advanceUntilIdle()

            coVerify(exactly = 1) { api.stopEncodingProcess("device-1", INTRO_SESSION) }
            coVerify(exactly = 1) { api.stopEncodingProcess("device-1", "later") }
            coVerify(exactly = 1) { api.stopEncodingProcess("device-1", "film") }
            coVerify(exactly = 0) { userDataRepository.setPosition(any(), any()) }
        }

    @Test
    fun `a start that follows an intro is sent only once that intro's stop has been`() =
        runTest {
            val stopSent = CompletableDeferred<Unit>()
            val sent = mutableListOf<String>()
            coEvery { api.reportPlaybackStopped(any()) } coAnswers {
                stopSent.await()
                sent += "stop"
            }
            coEvery { api.reportPlaybackStart(any()) } coAnswers { sent += "start" }
            val reporter = reporter()

            reporter.closeIntrosDetached(intro, introReading(positionMs = 3_000L), abandoned = emptyList())
            launch {
                reporter.reportStart(feature, PlaybackSnapshot(isPlaying = true, mediaId = feature.itemId.toString()))
            }
            advanceUntilIdle()
            // The stock server's stop clears "now playing" whichever item it names: the film's start waits.
            sent.isEmpty() shouldBe true

            stopSent.complete(Unit)
            advanceUntilIdle()

            sent shouldContainExactly listOf("stop", "start")
        }

    @Test
    fun `the next intro's start also waits for the previous intro's stop`() =
        runTest {
            val stopSent = CompletableDeferred<Unit>()
            val sent = mutableListOf<String>()
            coEvery { api.reportPlaybackStopped(any()) } coAnswers {
                stopSent.await()
                sent += "stop"
            }
            coEvery { api.reportPlaybackStart(any()) } coAnswers { sent += "start" }
            val reporter = reporter()
            val next = intro.copy(itemId = UUID.randomUUID(), playSessionId = "next")

            reporter.closeIntrosDetached(intro, introReading(positionMs = 3_000L), abandoned = emptyList())
            launch { reporter.reportIntroStart(next) }
            advanceUntilIdle()
            sent.isEmpty() shouldBe true

            stopSent.complete(Unit)
            advanceUntilIdle()

            sent shouldContainExactly listOf("stop", "start")
        }

    // ---- the account a play opened under, across an intro handover ----------------------------------

    @Test
    fun `a film released while its start waits behind an intro's stop is still stopped, after a switch`() =
        runTest {
            var current: SessionIdentity? = ACCOUNT_A
            val reporter = reporter(ReportSessionGuard { current })
            val film = feature.copy(playMethod = PlayMethod.TRANSCODE, playSessionId = "film")
            // The same film, played once under the account before.
            reporter.sessionOpened(film.itemId)
            reporter.reportStop(film.copy(playSessionId = "earlier"), filmReading(film, positionMs = 10_000L))
            current = ACCOUNT_B
            val introStopSent = CompletableDeferred<Unit>()
            coEvery { api.reportPlaybackStopped(match { it.itemId == INTRO_ID }) } coAnswers { introStopSent.await() }

            // `enterFeature`: the intro's close, the film opened, its start launched behind the close.
            reporter.closeIntrosDetached(intro, introReading(positionMs = 3_000L), abandoned = emptyList())
            reporter.sessionOpened(film.itemId)
            val start = launch { reporter.reportStart(film, PlaybackSnapshot(isPlaying = true)) }
            advanceUntilIdle()
            // The screen goes while the start still waits: its scope with it, the stop detached.
            start.cancel()
            reporter.reportStopDetached(film, filmReading(film, positionMs = 20_000L))
            advanceUntilIdle()
            introStopSent.complete(Unit)
            advanceUntilIdle()

            coVerify(exactly = 1) {
                api.reportPlaybackStopped(match { it.itemId == film.itemId && it.positionTicks == 200_000_000L })
            }
            coVerify(exactly = 1) { api.stopEncodingProcess("device-1", "film") }
            coVerify(exactly = 1) { userDataRepository.setReportedPosition(film.itemId.toString(), 200_000_000L) }
            coVerify(exactly = 0) { api.reportPlaybackStart(any()) }
        }

    @Test
    fun `a start still waiting behind an intro's stop when a switch lands is never sent`() =
        runTest {
            var current: SessionIdentity? = ACCOUNT_A
            val reporter = reporter(ReportSessionGuard { current })
            val introStopSent = CompletableDeferred<Unit>()
            coEvery { api.reportPlaybackStopped(any()) } coAnswers { introStopSent.await() }

            reporter.closeIntrosDetached(intro, introReading(positionMs = 3_000L), abandoned = emptyList())
            reporter.sessionOpened(feature.itemId)
            launch { reporter.reportStart(feature, PlaybackSnapshot(isPlaying = true)) }
            advanceUntilIdle()
            current = ACCOUNT_B
            introStopSent.complete(Unit)
            advanceUntilIdle()

            coVerify(exactly = 0) { api.reportPlaybackStart(any()) }
        }

    @Test
    fun `an intro opened under one account sends no start once another is current`() =
        runTest {
            var current: SessionIdentity? = ACCOUNT_A
            val reporter = reporter(ReportSessionGuard { current })
            reporter.sessionOpened(intro.itemId)

            current = ACCOUNT_B
            reporter.reportIntroStart(intro)

            coVerify(exactly = 0) { api.reportPlaybackStart(any()) }
        }

    @Test
    fun `an intro still under the account that opened it starts as before`() =
        runTest {
            val reporter = reporter(ReportSessionGuard { ACCOUNT_A })
            reporter.sessionOpened(intro.itemId)

            reporter.reportIntroStart(intro)

            coVerify(exactly = 1) { api.reportPlaybackStart(match { it.itemId == INTRO_ID }) }
        }

    private fun introReading(positionMs: Long) =
        PlaybackSnapshot(positionMs = positionMs, isPlaying = true, mediaId = INTRO_ID.toString())

    private fun filmReading(
        film: RemotePlaybackMediaSource,
        positionMs: Long,
    ) = PlaybackSnapshot(positionMs = positionMs, isPlaying = true, mediaId = film.itemId.toString())

    private fun TestScope.reporter(guard: ReportSessionGuard = ReportSessionGuard.Unguarded) =
        PlaybackReporter(
            api = api,
            userDataRepository = userDataRepository,
            connectionState = connectionState,
            detachedScope = this,
            guard = guard,
        )

    private companion object {
        val ACCOUNT_A = SessionIdentity(UUID(0L, 1L), UUID(0L, 2L), generation = 1)
        val ACCOUNT_B = SessionIdentity(UUID(0L, 1L), UUID(0L, 3L), generation = 2)
        val INTRO_ID: UUID = UUID.fromString("44444444-4444-4444-8444-444444444444")
        const val INTRO_SESSION = "intro-session"
        const val INTRO_RUN_TIME_TICKS = 900_000_000L
    }
}
