package dev.jellyboost.feature.discover

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverDetails
import dev.jellyboost.core.common.discover.DiscoverDownload
import dev.jellyboost.core.common.discover.DiscoverDownloadEntry
import dev.jellyboost.core.common.discover.DiscoverLive
import dev.jellyboost.core.common.discover.DiscoverRefusal
import dev.jellyboost.core.common.discover.DiscoverRequest
import dev.jellyboost.core.common.discover.DiscoverRequestOutcome
import dev.jellyboost.core.common.discover.DiscoverRequestState
import dev.jellyboost.core.common.discover.DiscoverSeason
import dev.jellyboost.core.common.discover.DiscoverStatus
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TitleSheetControllerTest {
    private val repository = FakeDiscoverRepository()
    private val canRequest = MutableStateFlow(true)
    private val emptyLive = AppResult.Success(DiscoverLive(emptyList(), emptyList(), emptyMap()))

    private class Rig(
        val sheet: TitleSheetController,
        val live: DiscoverLiveFeed,
    )

    private fun TestScope.rig(): Rig {
        val live = DiscoverLiveFeed(repository, backgroundScope, { testScheduler.currentTime })
        live.start(flowOf(true))
        live.onResume()
        return Rig(TitleSheetController(repository, live, canRequest, backgroundScope), live)
    }

    private val seasons =
        listOf(
            DiscoverSeason(1, null, 6, DiscoverStatus.AVAILABLE),
            DiscoverSeason(2, null, 6, DiscoverStatus.REQUESTED),
            DiscoverSeason(3, null, 6, DiscoverStatus.PARTIAL),
            DiscoverSeason(4, null, 6, DiscoverStatus.MISSING),
            DiscoverSeason(5, "Season five", 8, DiscoverStatus.MISSING),
        )

    private fun seriesDetails() =
        AppResult.Success(
            DiscoverDetails(
                item =
                    Fixtures
                        .series(
                            2,
                        ).copy(status = DiscoverStatus.PARTIAL, jellyfinId = "00000000-0000-0000-0000-00000000d002"),
                genres = listOf("Drama", "Crime", "Comedy", "Thriller"),
                runtime = null,
                providers = listOf("Streamer One"),
                seasons = seasons,
            ),
        )

    @Test
    fun `the card is drawn at once, then the details are laid over it`() =
        runTest {
            val details = CompletableDeferred<Unit>()
            repository.detailsAnswer = { _, _ ->
                details.await()
                seriesDetails()
            }
            val rig = rig()

            rig.sheet.open(Fixtures.series(2).copy(rank = 3))
            runCurrent()
            val loading =
                rig.sheet.ui.value
                    .shouldNotBeNull()
            loading.loading shouldBe true
            loading.showRequest shouldBe false

            details.complete(Unit)
            runCurrent()
            val ui =
                rig.sheet.ui.value
                    .shouldNotBeNull()
            ui.loading shouldBe false
            ui.genres shouldContainExactly listOf("Drama", "Crime", "Comedy")
            ui.providers shouldContainExactly listOf("Streamer One")
            // The card's rank stays: the details do not carry one.
            ui.item.rank shouldBe 3
            ui.showPlay shouldBe true
        }

    @Test
    fun `a trailer the server knows shows the Trailer button, asked with the details`() =
        runTest {
            repository.trailerAnswer = { _, _ -> AppResult.Success("zrHUXEctQTc") }
            val rig = rig()

            rig.sheet.open(Fixtures.movie(1))
            runCurrent()

            rig.sheet.ui.value
                .shouldNotBeNull()
                .trailerYouTubeId shouldBe "zrHUXEctQTc"
            repository.calls shouldContain "trailer(movie,1)"
            repository.calls shouldContain "details(movie,1)"
        }

    @Test
    fun `no trailer ({}) or a failure leaves the sheet without the button`() =
        runTest {
            val rig = rig()
            rig.sheet.open(Fixtures.movie(1))
            runCurrent()
            rig.sheet.ui.value
                .shouldNotBeNull()
                .trailerYouTubeId
                .shouldBeNull()

            repository.trailerAnswer = { _, _ -> AppResult.Failure(AppError.Network()) }
            rig.sheet.open(Fixtures.series(2))
            runCurrent()
            rig.sheet.ui.value
                .shouldNotBeNull()
                .trailerYouTubeId
                .shouldBeNull()
        }

    @Test
    fun `a trailer answer for a title no longer open is dropped`() =
        runTest {
            val answer = CompletableDeferred<Unit>()
            repository.trailerAnswer = { _, tmdbId ->
                if (tmdbId == 1) answer.await()
                AppResult.Success("id-of-$tmdbId")
            }
            val rig = rig()
            rig.sheet.open(Fixtures.movie(1))
            runCurrent()
            rig.sheet.open(Fixtures.series(2))
            runCurrent()
            answer.complete(Unit)
            runCurrent()

            rig.sheet.ui.value
                .shouldNotBeNull()
                .trailerYouTubeId shouldBe "id-of-2"
        }

    @Test
    fun `the watch URL is YouTube's, carrying the video id only`() {
        youTubeWatchUrl("zrHUXEctQTc") shouldBe "https://www.youtube.com/watch?v=zrHUXEctQTc"
    }

    @Test
    fun `details that fail leave the card's data, not an error`() =
        runTest {
            repository.detailsAnswer = { _, _ -> AppResult.Failure(AppError.Server(502)) }
            val rig = rig()
            rig.sheet.open(Fixtures.movie(1))
            runCurrent()

            val ui =
                rig.sheet.ui.value
                    .shouldNotBeNull()
            ui.loading shouldBe false
            ui.item.title shouldBe "Movie 1"
            ui.showRequest shouldBe true
        }

    @Test
    fun `whole missing seasons start ticked, a partial one is opt-in, available and requested cannot be ticked`() =
        runTest {
            repository.detailsAnswer = { _, _ -> seriesDetails() }
            val rig = rig()
            rig.sheet.open(Fixtures.series(2))
            runCurrent()

            val ui =
                rig.sheet.ui.value
                    .shouldNotBeNull()
            ui.picked shouldBe setOf(4, 5)
            ui.showChecklist shouldBe true
            ui.requestCount shouldBe 2

            rig.sheet.toggleSeason(1)
            rig.sheet.toggleSeason(2)
            rig.sheet.toggleSeason(3)
            runCurrent()
            rig.sheet.ui.value!!
                .picked shouldBe setOf(3, 4, 5)

            rig.sheet.toggleSeason(3)
            rig.sheet.toggleSeason(4)
            rig.sheet.toggleSeason(5)
            runCurrent()
            val none = rig.sheet.ui.value!!
            none.picked shouldBe emptySet()
            none.requestEnabled shouldBe false
            // With nothing ticked the button still counts the seasons that can be asked for.
            none.requestCount shouldBe 3
        }

    @Test
    fun `requesting seasons sends the ticked ones, says so, and marks the title requested`() =
        runTest {
            repository.detailsAnswer = { _, _ -> seriesDetails() }
            val answer = CompletableDeferred<DiscoverRequestOutcome>()
            repository.requestGate = { answer }
            val rig = rig()
            rig.sheet.open(Fixtures.series(2))
            runCurrent()
            rig.sheet.toggleSeason(3)
            runCurrent()

            rig.sheet.request()
            runCurrent()
            rig.sheet.ui.value!!
                .requestPending shouldBe true
            rig.sheet.ui.value!!
                .requestEnabled shouldBe false
            repository.calls shouldContain "request(tv,2,[3, 4, 5])"

            answer.complete(DiscoverRequestOutcome.Sent)
            runCurrent()

            val ui = rig.sheet.ui.value!!
            ui.requested shouldBe true
            ui.showRequest shouldBe false
            ui.item.status shouldBe DiscoverStatus.REQUESTED
            rig.sheet.message.value shouldBe SheetMessage.RequestedSeasons(3)
            repository.calls.count { it == "live" } shouldBe 2
        }

    @Test
    fun `a movie is requested whole, and the request stays drawn for a minute before the server catches up`() =
        runTest {
            repository.liveAnswer = emptyLive
            val rig = rig()
            rig.sheet.open(Fixtures.movie(1))
            runCurrent()

            rig.sheet.request()
            runCurrent()
            repository.calls shouldContain "request(movie,1,null)"
            rig.sheet.message.value shouldBe SheetMessage.RequestSent
            rig.sheet.ui.value!!
                .item.status shouldBe DiscoverStatus.REQUESTED

            // The server's snapshot does not know the request yet: the local status wins for up to 60 s.
            advanceTimeBy(30_001)
            rig.sheet.ui.value!!
                .item.status shouldBe DiscoverStatus.REQUESTED
            advanceTimeBy(60_000)
            rig.sheet.ui.value!!
                .item.status shouldBe DiscoverStatus.MISSING
        }

    @Test
    fun `an account that may not request sees the hint, no Request`() =
        runTest {
            canRequest.value = false
            val rig = rig()
            rig.sheet.open(Fixtures.movie(1))
            runCurrent()

            val ui = rig.sheet.ui.value!!
            ui.showRequest shouldBe false
            ui.showNotAllowed shouldBe true
            rig.sheet.request()
            runCurrent()
            repository.calls.none { it.startsWith("request") } shouldBe true
        }

    @Test
    fun `a title in the library offers Play on Jellyfin and no Request`() =
        runTest {
            repository.liveAnswer =
                AppResult.Success(DiscoverLive(emptyList(), emptyList(), mapOf("movie:1" to DiscoverStatus.AVAILABLE)))
            val rig = rig()
            rig.sheet.open(Fixtures.movie(1).copy(status = DiscoverStatus.AVAILABLE, jellyfinId = "id"))
            runCurrent()

            val ui = rig.sheet.ui.value!!
            ui.showRequest shouldBe false
            ui.showPlay shouldBe true
            ui.showNotAllowed shouldBe false
        }

    @Test
    fun `a refused request keeps the sheet open with the reason and the server's sentence`() =
        runTest {
            val rig = rig()
            rig.sheet.open(Fixtures.movie(1))
            runCurrent()
            for ((reason, message) in listOf(
                DiscoverRefusal.NOT_ALLOWED to "You are not allowed to request titles: ask an administrator.",
                DiscoverRefusal.CONFLICT to "This movie is already available.",
                DiscoverRefusal.UNAVAILABLE to null,
            )) {
                repository.requestGate = { CompletableDeferred(DiscoverRequestOutcome.Refused(reason, message, false)) }
                rig.sheet.request()
                runCurrent()
                val ui = rig.sheet.ui.value!!
                ui.requestError shouldBe SheetError(reason, message)
                ui.requestPending shouldBe false
                ui.requested shouldBe false
            }
            rig.sheet.message.value
                .shouldBeNull()
        }

    @Test
    fun `search again ticks every season of the request and says how many it searches`() =
        runTest {
            val request = DiscoverRequest(DiscoverRequestState.NOT_FOUND, null, "Alex", listOf(2, 3))
            val rig = rig()
            rig.sheet.open(Fixtures.series(2).copy(status = DiscoverStatus.REQUESTED, request = request))
            runCurrent()

            val ui = rig.sheet.ui.value!!
            ui.canSearchAgain shouldBe true
            ui.searchManySeasons shouldBe true
            ui.searchPicked shouldBe setOf(2, 3)

            rig.sheet.toggleSearchSeason(2)
            runCurrent()
            rig.sheet.searchAgain()
            runCurrent()

            repository.calls shouldContain "searchAgain(tv,2,[3])"
            rig.sheet.message.value shouldBe SheetMessage.SearchingAgainSeasons(1)
        }

    @Test
    fun `search again for one season or a movie sends no seasons`() =
        runTest {
            val request = DiscoverRequest(DiscoverRequestState.NOT_FOUND, null, null, emptyList())
            val rig = rig()
            rig.sheet.open(Fixtures.movie(1).copy(status = DiscoverStatus.REQUESTED, request = request))
            runCurrent()

            rig.sheet.searchAgain()
            runCurrent()

            repository.calls shouldContain "searchAgain(movie,1,null)"
            rig.sheet.message.value shouldBe SheetMessage.SearchingAgain
        }

    @Test
    fun `search again is offered only for a request not found yet, to an account that may request`() =
        runTest {
            val rig = rig()
            rig.sheet.open(
                Fixtures
                    .movie(
                        1,
                    ).copy(request = DiscoverRequest(DiscoverRequestState.SEARCHING, null, null, emptyList())),
            )
            runCurrent()
            rig.sheet.ui.value!!
                .canSearchAgain shouldBe false

            canRequest.value = false
            rig.sheet.open(
                Fixtures
                    .movie(
                        1,
                    ).copy(request = DiscoverRequest(DiscoverRequestState.NOT_FOUND, null, null, emptyList())),
            )
            runCurrent()
            rig.sheet.ui.value!!
                .canSearchAgain shouldBe false
        }

    @Test
    fun `the live download of the title is laid over the sheet`() =
        runTest {
            val entry = DiscoverDownloadEntry(null, "downloading", 0.4f, 10, 6, null, listOf(4), 6)
            repository.liveAnswer =
                AppResult.Success(
                    DiscoverLive(
                        downloads = listOf(Fixtures.series(2).copy(download = DiscoverDownload(entry, listOf(entry)))),
                        requests = emptyList(),
                        statuses = mapOf("tv:2" to DiscoverStatus.REQUESTED),
                    ),
                )
            repository.detailsAnswer = { _, _ -> seriesDetails() }
            val rig = rig()
            runCurrent()
            rig.sheet.open(Fixtures.series(2))
            runCurrent()

            val ui = rig.sheet.ui.value!!
            ui.item.download
                .shouldNotBeNull()
                .summary.progress shouldBe 0.4f
            ui.item.status shouldBe DiscoverStatus.REQUESTED
        }

    @Test
    fun `closing forgets the title`() =
        runTest {
            val rig = rig()
            rig.sheet.open(Fixtures.movie(1))
            runCurrent()
            rig.sheet.close()
            runCurrent()

            rig.sheet.ui.value
                .shouldBeNull()
        }

    @Test
    fun `a request answered after its sheet closed posts no message, so no other title shows it`() =
        runTest {
            val answer = CompletableDeferred<DiscoverRequestOutcome>()
            repository.requestGate = { answer }
            val rig = rig()
            rig.sheet.open(Fixtures.movie(1))
            runCurrent()
            rig.sheet.request()
            runCurrent()
            rig.sheet.close()
            answer.complete(DiscoverRequestOutcome.Sent)
            runCurrent()

            rig.sheet.message.value
                .shouldBeNull()
            rig.sheet.open(Fixtures.movie(2))
            runCurrent()
            rig.sheet.message.value
                .shouldBeNull()
        }

    @Test
    fun `a message not shown yet goes with its sheet`() =
        runTest {
            val rig = rig()
            rig.sheet.open(Fixtures.movie(1))
            runCurrent()
            rig.sheet.request()
            runCurrent()
            rig.sheet.message.value shouldBe SheetMessage.RequestSent

            rig.sheet.open(Fixtures.movie(2))
            runCurrent()

            rig.sheet.message.value
                .shouldBeNull()
        }
}
