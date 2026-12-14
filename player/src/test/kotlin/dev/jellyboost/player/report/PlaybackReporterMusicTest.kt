package dev.jellyboost.player.report

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.data.userdata.UserDataRepository
import dev.jellyboost.player.PlayMethod
import dev.jellyboost.player.api.PlayerApi
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.RepeatMode
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.UUID

/**
 * The music half of [PlaybackReporter] — a parallel entry point rather than a widened
 * `PlaybackMediaSource`, so the video path's own tests are untouched. Pins the vocabulary a
 * *queue* has that a film does not (repeat and shuffle reach the wire), the completed-track rule
 * (full runtime, marked played), and the two silences: a downloaded track and an offline session
 * tell the server nothing while still writing the position locally.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackReporterMusicTest {
    private val api = mockk<PlayerApi>(relaxed = true)
    private val userDataRepository = mockk<UserDataRepository>()
    private val connectionState = mockk<ConnectionStateProvider>()
    private val state = MutableStateFlow(ConnectionState.ONLINE)

    @BeforeEach
    fun setUp() {
        every { api.deviceId } returns "device-1"
        every { connectionState.state } returns state
        coEvery { userDataRepository.setPosition(any(), any()) } returns AppResult.Success(UserData())
        coEvery { userDataRepository.setReportedPosition(any(), any()) } returns AppResult.Success(UserData())
        coEvery { userDataRepository.setPlayed(any(), any()) } returns AppResult.Success(UserData())
    }

    @Test
    fun `a start report carries the queue's repeat and shuffle modes`() =
        runTest {
            val info = slot<PlaybackStartInfo>()
            coEvery { api.reportPlaybackStart(capture(info)) } just Runs

            reporter().reportMusicStart(
                target = target(),
                positionTicks = 0L,
                isPaused = false,
                repeatMode = RepeatMode.REPEAT_ALL,
                playbackOrder = PlaybackOrder.SHUFFLE,
            )

            info.captured.itemId shouldBe ITEM_ID
            info.captured.playSessionId shouldBe PLAY_SESSION_ID
            info.captured.mediaSourceId shouldBe ITEM_ID.toString()
            info.captured.repeatMode shouldBe RepeatMode.REPEAT_ALL
            info.captured.playbackOrder shouldBe PlaybackOrder.SHUFFLE
            info.captured.isPaused shouldBe false
        }

    @Test
    fun `a progress report writes the position locally as well as to the server`() =
        runTest {
            val info = slot<PlaybackProgressInfo>()
            coEvery { api.reportPlaybackProgress(capture(info)) } just Runs

            reporter().reportMusicProgress(
                target = target(),
                positionTicks = 450_000_000L,
                isPaused = true,
                repeatMode = RepeatMode.REPEAT_ONE,
                playbackOrder = PlaybackOrder.DEFAULT,
            )

            info.captured.positionTicks shouldBe 450_000_000L
            info.captured.isPaused shouldBe true
            info.captured.repeatMode shouldBe RepeatMode.REPEAT_ONE
            coVerify(exactly = 1) { userDataRepository.setPosition(ITEM_ID.toString(), 450_000_000L) }
        }

    @Test
    fun `a track played to the end stops at its full runtime and is marked played`() =
        runTest {
            val info = slot<PlaybackStopInfo>()
            coEvery { api.reportPlaybackStopped(capture(info)) } just Runs

            reporter().reportMusicStop(target(), positionTicks = 1_000L, hasEnded = true)

            info.captured.positionTicks shouldBe RUN_TIME_TICKS
            coVerify(exactly = 1) { userDataRepository.setPlayed(ITEM_ID.toString(), played = true) }
            coVerify(exactly = 0) { userDataRepository.setPosition(any(), any()) }
        }

    @Test
    fun `a track skipped away from keeps its position and is not marked played`() =
        runTest {
            reporter().reportMusicStop(target(), positionTicks = 300_000_000L, hasEnded = false)

            coVerify(exactly = 1) { userDataRepository.setReportedPosition(ITEM_ID.toString(), 300_000_000L) }
            coVerify(exactly = 0) { userDataRepository.setPosition(any(), any()) }
            coVerify(exactly = 0) { userDataRepository.setPlayed(any(), any()) }
        }

    @Test
    fun `a track whose stop report the server never took still owes its position`() =
        runTest {
            coEvery { api.reportPlaybackStopped(any()) } throws IOException("unreachable")

            reporter().reportMusicStop(target(), positionTicks = 300_000_000L, hasEnded = false)

            coVerify(exactly = 1) { userDataRepository.setPosition(ITEM_ID.toString(), 300_000_000L) }
            coVerify(exactly = 0) { userDataRepository.setReportedPosition(any(), any()) }
        }

    @Test
    fun `a transcoded track has its encoder killed on stop`() =
        runTest {
            reporter().reportMusicStop(
                target(playMethod = PlayMethod.TRANSCODE),
                positionTicks = 0L,
                hasEnded = false,
            )

            coVerify(exactly = 1) {
                api.stopEncodingProcess(deviceId = "device-1", playSessionId = PLAY_SESSION_ID)
            }
        }

    @Test
    fun `a direct-played track has no encoder to kill`() =
        runTest {
            reporter().reportMusicStop(target(), positionTicks = 0L, hasEnded = false)

            coVerify(exactly = 0) { api.stopEncodingProcess(any(), any()) }
        }

    @Test
    fun `a downloaded track tells the server nothing and still writes the position`() =
        runTest {
            val target = target(playSessionId = null)

            reporter().reportMusicStart(target, 0L, false, RepeatMode.REPEAT_NONE, PlaybackOrder.DEFAULT)
            reporter().reportMusicProgress(target, 900L, false, RepeatMode.REPEAT_NONE, PlaybackOrder.DEFAULT)
            reporter().reportMusicStop(target, 900L, hasEnded = false)

            coVerify(exactly = 0) { api.reportPlaybackStart(any()) }
            coVerify(exactly = 0) { api.reportPlaybackProgress(any()) }
            coVerify(exactly = 0) { api.reportPlaybackStopped(any()) }
            coVerify(exactly = 2) { userDataRepository.setPosition(ITEM_ID.toString(), 900L) }
        }

    @Test
    fun `an offline session writes the position locally and sends nothing`() =
        runTest {
            state.value = ConnectionState.OFFLINE_NO_NETWORK

            reporter().reportMusicProgress(target(), 900L, false, RepeatMode.REPEAT_NONE, PlaybackOrder.DEFAULT)

            coVerify(exactly = 0) { api.reportPlaybackProgress(any()) }
            coVerify(exactly = 1) { userDataRepository.setPosition(ITEM_ID.toString(), 900L) }
        }

    @Test
    fun `another server's downloaded track reports nothing and writes for the account that downloaded it`() =
        runTest {
            coEvery { userDataRepository.writeForDownloadOwner(any(), any(), any()) } returns
                AppResult.Success(UserData())
            val target = target(playSessionId = null).copy(ownerServerId = OWNER)

            reporter().reportMusicStart(target, 0L, false, RepeatMode.REPEAT_NONE, PlaybackOrder.DEFAULT)
            reporter().reportMusicProgress(target, 900L, false, RepeatMode.REPEAT_NONE, PlaybackOrder.DEFAULT)
            reporter().reportMusicStop(target, 900L, hasEnded = true)

            coVerifyOrder {
                userDataRepository.writeForDownloadOwner(
                    OWNER.toString(),
                    ITEM_ID.toString(),
                    UserDataRepository.Write.Position(900L),
                )
                userDataRepository.writeForDownloadOwner(
                    OWNER.toString(),
                    ITEM_ID.toString(),
                    UserDataRepository.Write.Played(played = true),
                )
            }
            coVerify(exactly = 0) { api.reportPlaybackStart(any()) }
            coVerify(exactly = 0) { api.reportPlaybackProgress(any()) }
            coVerify(exactly = 0) { api.reportPlaybackStopped(any()) }
            coVerify(exactly = 0) { api.stopEncodingProcess(any(), any()) }
            coVerify(exactly = 0) { userDataRepository.setPosition(any(), any()) }
            coVerify(exactly = 0) { userDataRepository.setPlayed(any(), any()) }
        }

    @Test
    fun `another server's track carrying a session id still reports nothing`() =
        runTest {
            coEvery { userDataRepository.writeForDownloadOwner(any(), any(), any()) } returns
                AppResult.Success(UserData())
            val target = target(playMethod = PlayMethod.TRANSCODE).copy(ownerServerId = OWNER)

            reporter().reportMusicStart(target, 0L, false, RepeatMode.REPEAT_NONE, PlaybackOrder.DEFAULT)
            reporter().reportMusicProgress(target, 900L, false, RepeatMode.REPEAT_NONE, PlaybackOrder.DEFAULT)
            reporter().reportMusicStop(target, 900L, hasEnded = false)

            coVerify(exactly = 0) { api.reportPlaybackStart(any()) }
            coVerify(exactly = 0) { api.reportPlaybackProgress(any()) }
            coVerify(exactly = 0) { api.reportPlaybackStopped(any()) }
            coVerify(exactly = 0) { api.stopEncodingProcess(any(), any()) }
        }

    @Test
    fun `a queue opened under one account reports and writes nothing once another is current`() =
        runTest {
            var current: SessionIdentity? = SessionIdentity(UUID(0L, 1L), UUID(0L, 2L), generation = 1)
            val reporter = reporter(ReportSessionGuard { current })
            reporter.sessionOpened(target().itemId)
            reporter.reportMusicStart(target(), 0L, false, RepeatMode.REPEAT_NONE, PlaybackOrder.DEFAULT)

            current = SessionIdentity(UUID(0L, 1L), UUID(0L, 3L), generation = 2)
            reporter.reportMusicProgress(target(), 900L, false, RepeatMode.REPEAT_NONE, PlaybackOrder.DEFAULT)
            reporter.reportMusicStop(target(), 900L, hasEnded = false)

            coVerify(exactly = 0) { api.reportPlaybackProgress(any()) }
            coVerify(exactly = 0) { api.reportPlaybackStopped(any()) }
            coVerify(exactly = 0) { userDataRepository.setPosition(any(), any()) }
        }

    @Test
    fun `a track opened under one account sends no start once another is current`() =
        runTest {
            var current: SessionIdentity? = SessionIdentity(UUID(0L, 1L), UUID(0L, 2L), generation = 1)
            val reporter = reporter(ReportSessionGuard { current })
            reporter.sessionOpened(target().itemId)

            current = SessionIdentity(UUID(0L, 1L), UUID(0L, 3L), generation = 2)
            reporter.reportMusicStart(target(), 0L, false, RepeatMode.REPEAT_NONE, PlaybackOrder.DEFAULT)

            coVerify(exactly = 0) { api.reportPlaybackStart(any()) }
        }

    @Test
    fun `a track still under the account that opened it starts as before`() =
        runTest {
            val same = SessionIdentity(UUID(0L, 1L), UUID(0L, 2L), generation = 1)
            val reporter = reporter(ReportSessionGuard { same })
            reporter.sessionOpened(target().itemId)

            reporter.reportMusicStart(target(), 0L, false, RepeatMode.REPEAT_NONE, PlaybackOrder.DEFAULT)

            coVerify(exactly = 1) { api.reportPlaybackStart(any()) }
        }

    private fun kotlinx.coroutines.test.TestScope.reporter(guard: ReportSessionGuard = ReportSessionGuard.Unguarded) =
        PlaybackReporter(
            api = api,
            userDataRepository = userDataRepository,
            connectionState = connectionState,
            detachedScope = this,
            guard = guard,
        )

    private fun target(
        playMethod: PlayMethod = PlayMethod.DIRECT_PLAY,
        playSessionId: String? = PLAY_SESSION_ID,
    ) = MusicReportTarget(
        itemId = ITEM_ID,
        mediaSourceId = ITEM_ID.toString(),
        playMethod = playMethod,
        playSessionId = playSessionId,
        runTimeTicks = RUN_TIME_TICKS,
    )

    private companion object {
        val ITEM_ID: UUID = UUID.fromString("11111111-1111-4111-8111-111111111111")
        const val PLAY_SESSION_ID = "music-session-1"
        const val RUN_TIME_TICKS = 2_400_000_000L
        val OWNER: UUID = UUID.fromString("22222222-2222-4222-8222-222222222222")
    }
}
