package dev.jellyboost.player.music

import dev.jellyboost.data.downloads.offline.DownloadedMediaProvider
import dev.jellyboost.player.report.MusicReportTarget
import dev.jellyboost.player.report.PlaybackReporter
import dev.jellyboost.player.session.PlaybackHandover
import dev.jellyboost.player.syncplay.SyncPlayStatusHolder
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.RepeatMode
import kotlin.random.Random

/**
 * [MusicPlaybackControllerTest]'s plumbing for the test classes that outgrew it. [sessionScope] is
 * not the test scope: the one-second ticker would keep a scope the framework drains from going idle.
 */
internal class MusicControllerHarness {
    val scheduler = TestCoroutineScheduler()
    val dispatcher = StandardTestDispatcher(scheduler)
    val sessionScope = CoroutineScope(dispatcher + SupervisorJob())

    val port = FakeMusicPlayerPort()
    val downloads = mockk<DownloadedMediaProvider>()
    val reporter = mockk<PlaybackReporter>()
    val handover = PlaybackHandover()
    val syncPlay = SyncPlayStatusHolder()

    /** The shuffle's dice; a test that pins a start swaps in a stub. */
    var random: Random = Random(seed = 7)

    val reports = mutableListOf<String>()

    fun test(body: suspend TestScope.() -> Unit) =
        runTest(dispatcher) {
            try {
                body()
            } finally {
                sessionScope.cancel()
            }
        }

    /**
     * @param mainDispatcher a distinct instance makes every port call a real hop off the session
     *   dispatcher, as on a device; sharing it runs port calls undispatched.
     */
    fun controller(
        mainDispatcher: CoroutineDispatcher = dispatcher,
        reporter: PlaybackReporter = this.reporter.also { stubReporter() },
    ): MusicPlaybackController {
        coEvery { downloads.get(any()) } returns null
        return MusicPlaybackController(
            port = port,
            resolver = MusicStreamResolver(downloads, MusicFixtures.FakeAudioStreamUrlFactory()),
            specFactory = MusicQueueSpecFactory(),
            reporter = reporter,
            handover = handover,
            syncPlay = syncPlay,
            scope = sessionScope,
            mainDispatcher = mainDispatcher,
            random = random,
        ).also { scheduler.runCurrent() }
    }

    /** The device's shape: a separate main thread, and Media3's synchronous playlist-change echo. */
    fun deviceShapedController(
        reporter: PlaybackReporter = this.reporter.also { stubReporter() },
    ): MusicPlaybackController {
        port.echoQueueTransitions = true
        return controller(mainDispatcher = StandardTestDispatcher(scheduler), reporter = reporter)
    }

    private fun stubReporter() {
        every { reporter.sessionOpened(any()) } answers { }
        coEvery { reporter.reportMusicStart(any(), any(), any(), any(), any()) } answers {
            val target = firstArg<MusicReportTarget>()
            reports +=
                "start ${target.itemId} @${secondArg<Long>()} paused=${thirdArg<Boolean>()} " +
                "${arg<RepeatMode>(3).short()} ${arg<PlaybackOrder>(4).name}"
        }
        coEvery { reporter.reportMusicProgress(any(), any(), any(), any(), any()) } answers {
            val target = firstArg<MusicReportTarget>()
            reports +=
                "progress ${target.itemId} @${secondArg<Long>()} paused=${thirdArg<Boolean>()} " +
                "${arg<RepeatMode>(3).short()} ${arg<PlaybackOrder>(4).name}"
        }
        coEvery { reporter.reportMusicStop(any(), any(), any()) } answers {
            val target = firstArg<MusicReportTarget>()
            reports += "stop ${target.itemId} @${secondArg<Long>()} ended=${thirdArg<Boolean>()}"
        }
    }
}

private fun RepeatMode.short(): String = name.removePrefix("REPEAT_")
