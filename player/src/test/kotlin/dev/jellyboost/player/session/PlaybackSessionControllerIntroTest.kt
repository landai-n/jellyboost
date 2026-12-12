package dev.jellyboost.player.session

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.player.PlayerFixtures
import dev.jellyboost.player.cast.CastConnection
import dev.jellyboost.player.cast.CastStatusHolder
import dev.jellyboost.player.intro.IntroSource
import dev.jellyboost.player.intro.QueuedIntro
import dev.jellyboost.player.model.PlaybackMediaItemSpec
import dev.jellyboost.player.model.PlaybackSnapshot
import dev.jellyboost.player.model.RemotePlaybackMediaSource
import dev.jellyboost.player.report.PlaybackReporter
import dev.jellyboost.player.resolve.ExoMediaSourceFactory
import dev.jellyboost.player.resolve.PlaybackResolveRequest
import dev.jellyboost.player.resolve.PlaybackSourceResolver
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * When intros are queued, and when the feature plays alone exactly as it did before them. Each skip rule
 * the controller owns is pinned here: a resume, a downloaded file, a receiver, a handle that cannot queue,
 * and a server with nothing to queue.
 */
class PlaybackSessionControllerIntroTest {
    private val resolver = mockk<PlaybackSourceResolver>()
    private val mediaSourceFactory = mockk<ExoMediaSourceFactory>()
    private val playerHandle = FakePlayerHandle()
    private val reporter = mockk<PlaybackReporter>(relaxed = true)
    private val castStatus = CastStatusHolder()

    private val feature = PlayerFixtures.remoteSource(startPositionTicks = 0L)
    private val featureSpec =
        PlaybackMediaItemSpec(mediaId = PlayerFixtures.ITEM_ID.toString(), uri = "https://server/x")
    private val intro = introSource(INTRO_ID)
    private val introSpec = PlaybackMediaItemSpec(mediaId = INTRO_ID.toString(), uri = "https://server/i")
    private val intros = RecordingIntroSource(listOf(QueuedIntro(intro, introSpec)))

    private fun controller(source: IntroSource = intros) =
        PlaybackSessionController(
            resolver = resolver,
            mediaSourceFactory = mediaSourceFactory,
            ioDispatcher = UnconfinedTestDispatcher(),
            playerHandle = playerHandle,
            reporter = reporter,
            castStatus = castStatus,
            intros = source,
        )

    @BeforeEach
    fun setUp() {
        coEvery { resolver.resolve(any()) } returns AppResult.Success(feature)
        every { mediaSourceFactory.create(any()) } returns featureSpec
    }

    @Test
    fun `queues the intros ahead of the feature in one prepare`() =
        runTest {
            val result = controller().open(request(), playWhenReady = true, withIntros = true)

            val opened = result.shouldBeInstanceOf<SessionOpenResult.Opened>()
            opened.source shouldBe feature
            opened.intros shouldContainExactly listOf(intro)
            playerHandle.preparedIntros.single() shouldContainExactly listOf(introSpec)
            playerHandle.prepared.single().spec shouldBe featureSpec
            intros.resolvedFor shouldBe feature
        }

    @Test
    fun `a stock server with no intros prepares the feature exactly as before`() =
        runTest {
            val result =
                controller(
                    RecordingIntroSource(emptyList()),
                ).open(request(), playWhenReady = true, withIntros = true)

            result.shouldBeInstanceOf<SessionOpenResult.Opened>().intros.shouldBeEmpty()
            playerHandle.preparedIntros.shouldBeEmpty()
            playerHandle.prepared.single().spec shouldBe featureSpec
            playerHandle.prepared.single().startPositionMs shouldBe 0L
        }

    @Test
    fun `an open that does not ask never lists intros`() =
        runTest {
            controller().open(request(), playWhenReady = true)

            intros.listed shouldBe 0
            playerHandle.preparedIntros.shouldBeEmpty()
        }

    @Test
    fun `a resume plays the feature alone`() =
        runTest {
            coEvery { resolver.resolve(any()) } returns
                AppResult.Success(PlayerFixtures.remoteSource(startPositionTicks = RESUME_TICKS))

            val result = controller().open(request(), playWhenReady = true, withIntros = true)

            result.shouldBeInstanceOf<SessionOpenResult.Opened>().intros.shouldBeEmpty()
            intros.resolvedFor shouldBe null
            playerHandle.prepared.single().startPositionMs shouldBe RESUME_TICKS / 10_000L
        }

    @Test
    fun `a downloaded feature plays alone`() =
        runTest {
            coEvery { resolver.resolve(any()) } returns AppResult.Success(PlayerFixtures.localSource())

            val result = controller().open(request(), playWhenReady = true, withIntros = true)

            result.shouldBeInstanceOf<SessionOpenResult.Opened>().intros.shouldBeEmpty()
            intros.resolvedFor shouldBe null
            playerHandle.preparedIntros.shouldBeEmpty()
        }

    @Test
    fun `a receiver plays the feature alone`() =
        runTest {
            castStatus.setConnection(CastConnection.Connected("Living Room TV"))

            val result =
                controller().open(request().copy(castTarget = true), playWhenReady = true, withIntros = true)

            result.shouldBeInstanceOf<SessionOpenResult.Opened>().intros.shouldBeEmpty()
            intros.resolvedFor shouldBe null
            playerHandle.preparedIntros.shouldBeEmpty()
        }

    @Test
    fun `a handle that cannot queue has prepared the feature alone`() =
        runTest {
            playerHandle.queuesIntros = false

            val result = controller().open(request(), playWhenReady = true, withIntros = true)

            result.shouldBeInstanceOf<SessionOpenResult.Opened>().intros.shouldBeEmpty()
            playerHandle.prepared.single().spec shouldBe featureSpec
        }

    @Test
    fun `a music claim mid-intro stops the intro as itself, not the feature`() =
        runTest {
            val handover = PlaybackHandover()
            val controller =
                PlaybackSessionController(
                    resolver = resolver,
                    mediaSourceFactory = mediaSourceFactory,
                    ioDispatcher = UnconfinedTestDispatcher(),
                    playerHandle = playerHandle,
                    reporter = reporter,
                    handover = handover,
                    mainDispatcher = UnconfinedTestDispatcher(),
                    intros = intros,
                )
            controller.open(request(), playWhenReady = true, withIntros = true)
            playerHandle.snapshot = PlaybackSnapshot(positionMs = 7_000L, mediaId = INTRO_ID.toString())

            handover.claim(PlaybackKind.MUSIC) {}

            coVerify(exactly = 1) { reporter.reportIntroStop(intro, playerHandle.snapshot) }
            coVerify(exactly = 1) { reporter.stopTranscoding(feature) }
            coVerify(exactly = 0) { reporter.reportStop(any(), any()) }
        }

    @Test
    fun `a music claim mid-intro also kills the encoders of the intros queued after it`() =
        runTest {
            val later = introSource(LATER_INTRO_ID)
            val laterSpec = PlaybackMediaItemSpec(mediaId = LATER_INTRO_ID.toString(), uri = "https://server/l")
            val handover = PlaybackHandover()
            val controller =
                PlaybackSessionController(
                    resolver = resolver,
                    mediaSourceFactory = mediaSourceFactory,
                    ioDispatcher = UnconfinedTestDispatcher(),
                    playerHandle = playerHandle,
                    reporter = reporter,
                    handover = handover,
                    mainDispatcher = UnconfinedTestDispatcher(),
                    intros = RecordingIntroSource(listOf(QueuedIntro(intro, introSpec), QueuedIntro(later, laterSpec))),
                )
            controller.open(request(), playWhenReady = true, withIntros = true)
            playerHandle.snapshot = PlaybackSnapshot(positionMs = 88_000L, mediaId = INTRO_ID.toString())

            handover.claim(PlaybackKind.MUSIC) {}

            coVerify(exactly = 1) { reporter.reportIntroStop(intro, playerHandle.snapshot) }
            coVerify(exactly = 1) { reporter.stopTranscoding(later) }
            coVerify(exactly = 1) { reporter.stopTranscoding(feature) }
            coVerify(exactly = 0) { reporter.stopTranscoding(intro) }
        }

    @Test
    fun `a receiver connecting while intros resolve re-opens the feature for it, without intros`() =
        runTest {
            val requests = mutableListOf<PlaybackResolveRequest>()
            coEvery { resolver.resolve(capture(requests)) } returns AppResult.Success(feature)
            val flipping =
                RecordingIntroSource(listOf(QueuedIntro(intro, introSpec))) {
                    castStatus.setConnection(CastConnection.Connected("Living Room TV"))
                }

            val result = controller(flipping).open(request(), playWhenReady = true, withIntros = true)

            requests.map { it.castTarget } shouldContainExactly listOf(false, true)
            result.shouldBeInstanceOf<SessionOpenResult.Opened>().intros.shouldBeEmpty()
            playerHandle.preparedIntros.shouldBeEmpty()
            playerHandle.prepared.single().spec shouldBe featureSpec
        }

    @Test
    fun `a receiver connecting while intros resolve re-opens the feature for it even when none survive`() =
        runTest {
            val requests = mutableListOf<PlaybackResolveRequest>()
            coEvery { resolver.resolve(capture(requests)) } returns AppResult.Success(feature)
            // Every intro failed to resolve, or the budget ran out: nothing to queue, but the wait happened.
            val flipping =
                RecordingIntroSource(listOf(QueuedIntro(intro, introSpec)), survives = false) {
                    castStatus.setConnection(CastConnection.Connected("Living Room TV"))
                }

            controller(flipping).open(request(), playWhenReady = true, withIntros = true)

            requests.map { it.castTarget } shouldContainExactly listOf(false, true)
            playerHandle.prepared.single().spec shouldBe featureSpec
        }

    private fun request() = PlaybackResolveRequest(itemId = PlayerFixtures.ITEM_ID)

    private fun introSource(id: UUID): RemotePlaybackMediaSource =
        PlayerFixtures.remoteSource().copy(itemId = id, mediaSourceId = id.toString(), playSessionId = "intro")

    /**
     * @param survives `false` answers the listing but drops every intro at resolve, as failed resolves do.
     * @param duringResolve runs while the intros resolve: the window a cast session can start in.
     */
    private class RecordingIntroSource(
        private val queue: List<QueuedIntro>,
        private val survives: Boolean = true,
        private val duringResolve: () -> Unit = {},
    ) : IntroSource {
        var listed = 0
            private set
        var resolvedFor: RemotePlaybackMediaSource? = null
            private set

        override suspend fun introIds(itemId: UUID): List<UUID> {
            listed++
            return queue.map { it.source.itemId }
        }

        override suspend fun resolve(
            ids: List<UUID>,
            feature: RemotePlaybackMediaSource,
        ): List<QueuedIntro> {
            resolvedFor = feature
            duringResolve()
            return if (survives) queue.filter { it.source.itemId in ids } else emptyList()
        }
    }

    private companion object {
        const val RESUME_TICKS = 12_000_000_000L
        val INTRO_ID: UUID = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val LATER_INTRO_ID: UUID = UUID.fromString("44444444-4444-4444-8444-444444444444")
    }
}
