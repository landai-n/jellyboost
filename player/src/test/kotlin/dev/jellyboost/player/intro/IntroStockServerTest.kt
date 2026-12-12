package dev.jellyboost.player.intro

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.player.PlayerFixtures
import dev.jellyboost.player.api.PlayerApi
import dev.jellyboost.player.model.PlaybackMediaItemSpec
import dev.jellyboost.player.model.PlaybackMediaSource
import dev.jellyboost.player.resolve.ExoMediaSourceFactory
import dev.jellyboost.player.resolve.PlaybackInfoResolver
import dev.jellyboost.player.resolve.PlaybackResolveRequest
import dev.jellyboost.player.tracks.NO_SUBTITLES
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaType
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.UUID

/**
 * `GET /Items/{id}/Intros` is stock Jellyfin, but a stock server has no intro provider by default: the
 * list is empty, or the call fails. Every such answer is "no intros", and none of them may delay or
 * block the feature — the caller then prepares the feature alone, exactly as before intros existed
 * (`PlaybackSessionControllerIntroTest`, `PlayerViewModelIntroTest`).
 */
class IntroStockServerTest {
    private val api = mockk<PlayerApi>()
    private val resolver = mockk<PlaybackInfoResolver>()
    private val mediaSourceFactory = mockk<ExoMediaSourceFactory>()
    private val connection = MutableStateFlow(ConnectionState.ONLINE)
    private val connectionState = mockk<ConnectionStateProvider> { every { state } returns connection }

    private val feature = PlayerFixtures.remoteSource(maxStreamingBitrate = 8_000_000)

    private fun source() =
        ServerIntroSource(
            api = api,
            resolver = resolver,
            mediaSourceFactory = mediaSourceFactory,
            connectionState = connectionState,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    @BeforeEach
    fun setUp() {
        every { mediaSourceFactory.create(any()) } answers {
            PlaybackMediaItemSpec(mediaId = firstArg<PlaybackMediaSource>().itemId.toString(), uri = "u")
        }
    }

    @Test
    fun `an empty list is no intros`() =
        runTest {
            coEvery { api.getIntros(any()) } returns emptyList()

            source().introIds(PlayerFixtures.ITEM_ID).shouldBeEmpty()
        }

    @Test
    fun `a 404 is no intros`() =
        runTest {
            coEvery { api.getIntros(any()) } throws InvalidStatusException(404)

            source().introIds(PlayerFixtures.ITEM_ID).shouldBeEmpty()
        }

    @Test
    fun `a server error or a dropped connection is no intros`() =
        runTest {
            coEvery { api.getIntros(any()) } throws InvalidStatusException(500)
            source().introIds(PlayerFixtures.ITEM_ID).shouldBeEmpty()

            coEvery { api.getIntros(any()) } throws IOException("reset")
            source().introIds(PlayerFixtures.ITEM_ID).shouldBeEmpty()
        }

    @Test
    fun `a list that never arrives is no intros once the budget runs out`() =
        runTest {
            coEvery { api.getIntros(any()) } coAnswers { awaitCancellation() }

            source().introIds(PlayerFixtures.ITEM_ID).shouldBeEmpty()
        }

    @Test
    fun `offline asks nothing`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK

            source().introIds(PlayerFixtures.ITEM_ID).shouldBeEmpty()
            coVerify(exactly = 0) { api.getIntros(any()) }
        }

    @Test
    fun `keeps only other videos, once each, in the server's order`() =
        runTest {
            val first = UUID.randomUUID()
            val second = UUID.randomUUID()
            coEvery { api.getIntros(any()) } returns
                listOf(
                    item(first),
                    item(UUID.randomUUID(), mediaType = MediaType.AUDIO),
                    // The film listed as its own intro would play twice.
                    item(PlayerFixtures.ITEM_ID),
                    item(second),
                    item(first),
                )

            source().introIds(PlayerFixtures.ITEM_ID) shouldContainExactly listOf(first, second)
        }

    @Test
    fun `at most five intros are queued, the server's first five`() =
        runTest {
            val listed = List(6) { UUID.randomUUID() }
            coEvery { api.getIntros(any()) } returns listed.map { item(it) }

            source().introIds(PlayerFixtures.ITEM_ID) shouldContainExactly listed.take(5)
        }

    @Test
    fun `negotiates each intro under the film's cap, without subtitles, dropping one that fails`() =
        runTest {
            val good = UUID.randomUUID()
            val bad = UUID.randomUUID()
            val requests = mutableListOf<PlaybackResolveRequest>()
            coEvery { resolver.resolve(capture(requests)) } answers {
                val request = firstArg<PlaybackResolveRequest>()
                if (request.itemId == bad) {
                    AppResult.Failure(AppError.Network())
                } else {
                    AppResult.Success(feature.copy(itemId = request.itemId))
                }
            }

            val queued = source().resolve(listOf(bad, good), feature)

            queued.map { it.source.itemId } shouldContainExactly listOf(good)
            requests.forEach {
                it.maxStreamingBitrate shouldBe 8_000_000
                it.autoBitrate shouldBe false
                it.subtitleStreamIndex shouldBe NO_SUBTITLES
                it.startPositionTicks shouldBe 0L
            }
        }

    @Test
    fun `intros that take longer than the budget are dropped, not waited for`() =
        runTest {
            coEvery { resolver.resolve(any()) } coAnswers { awaitCancellation() }

            source().resolve(listOf(UUID.randomUUID()), feature).shouldBeEmpty()
        }

    private fun item(
        id: UUID,
        mediaType: MediaType = MediaType.VIDEO,
    ) = BaseItemDto(id = id, type = BaseItemKind.TRAILER, mediaType = mediaType)
}
