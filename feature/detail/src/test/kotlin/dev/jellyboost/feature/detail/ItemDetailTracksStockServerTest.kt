package dev.jellyboost.feature.detail

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.missing.MissingInfo
import dev.jellyboost.core.common.missing.MissingRequestOutcome
import dev.jellyboost.core.common.missing.MissingState
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.releases.ReleasesItem
import dev.jellyboost.feature.detail.missing.EpisodeEntry
import dev.jellyboost.feature.detail.missing.MissingBadge
import dev.jellyboost.feature.detail.missing.episodeList
import dev.jellyboost.feature.detail.missing.seasonCards
import dev.jellyboost.feature.detail.releases.TagStyle
import dev.jellyboost.feature.detail.releases.TrackTag
import dev.jellyboost.feature.detail.releases.TracksHeading
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Route areas `Jellyboost/Releases` and `Jellyboost/Discover` on the detail page. Against an unmodified Jellyfin
 * server the "Audio and subtitles" section is the file's own tracks, with no offer, and no missing season or episode
 * is shown; then the same page on a Jellyboost server, in the open-source build and in the Play build.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ItemDetailTracksStockServerTest : ItemDetailViewModelFixture() {
    private val frenchMovie = movie.copy(audioLanguages = listOf("en", "fr"), subtitleLanguages = listOf("en"))

    private val seasonTwo = season.copy(indexNumber = 2)

    @BeforeEach
    fun setUpEpisodes() {
        coEvery { repository.getEpisodes(any(), any()) } returns
            AppResult.Success(
                listOf(
                    JellyfinItem(
                        id = EPISODE_1,
                        name = "One",
                        type = ItemType.EPISODE,
                        indexNumber = 1,
                        audioLanguages = listOf("en"),
                        subtitleLanguages = emptyList(),
                    ),
                    JellyfinItem(
                        id = EPISODE_2,
                        name = "Two",
                        type = ItemType.EPISODE,
                        indexNumber = 2,
                        audioLanguages = listOf("en", "ja"),
                        subtitleLanguages = listOf("fr"),
                    ),
                ),
            )
        coEvery { repository.getSeriesEpisodes(any()) } returns AppResult.Success(emptyList())
    }

    private val offer =
        ReleasesItem(
            itemId = ITEM_ID,
            fileCount = 1,
            source = "live",
            ladder = "standard",
            betterTiers = listOf(1),
            summary = ReleasesItem.Summary(known = 1, worstTier = 4, canImprove = true, byTier = mapOf(4 to 1)),
            files = listOf(ReleasesItem.File(kind = "movie", tier = 4, effectiveTier = 4, dubStatus = "yes")),
        )

    private val missingEpisode =
        MissingInfo(
            canRequest = true,
            episodesKnown = true,
            seasons =
                listOf(
                    MissingInfo.Season(
                        seasonNumber = 2,
                        name = null,
                        episodeCount = 4,
                        missingCount = 2,
                        state = MissingState.PARTIAL,
                        progress = null,
                        episodes =
                            listOf(
                                MissingInfo.Episode(2, 3, null, null, MissingState.MISSING, null),
                                MissingInfo.Episode(2, 4, null, null, MissingState.REQUESTED, null),
                            ),
                    ),
                ),
        )

    @Test
    fun `on a stock server the section shows the file's tracks, and nothing is asked of the fork's routes`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(frenchMovie)
            val model = viewModel()
            model.onScreenResumed(true)
            advanceUntilIdle()

            val ui = model.tracksUi.value
            ui.visible shouldBe true
            ui.audio shouldContainExactly listOf(TrackTag("en", TagStyle.HAS), TrackTag("fr", TagStyle.HAS))
            ui.subtitles shouldContainExactly listOf(TrackTag("en", TagStyle.HAS))
            ui.heading shouldBe TracksHeading.None
            coVerify(exactly = 0) { releases.releases(any()) }
            coVerify(exactly = 0) { missingRepository.missing(any()) }
        }

    @Test
    fun `a season shows its episodes' languages together and no placeholder on a stock server`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(seasonTwo)
            val model = viewModel()
            advanceUntilIdle()

            model.tracksUi.value.audio
                .map { it.language } shouldContainExactly listOf("en", "ja")
            model.tracksUi.value.subtitles
                .map { it.language } shouldContainExactly listOf("fr")
            model
                .episodeEntries()
                .all { it is EpisodeEntry.Real } shouldBe true
        }

    @Test
    fun `on a Jellyboost server in the open-source build the offer and the missing episodes show`() =
        runTest(dispatcher) {
            releasesAvailable.value = true
            missingAvailable.value = true
            coEvery { releases.personLanguages() } returns listOf("fr")
            coEvery { releases.releases(ITEM_ID) } returns AppResult.Success(offer)
            coEvery { missingRepository.missing(ITEM_ID) } returns AppResult.Success(missingEpisode)

            coEvery { repository.getItem(ITEM_ID) } returns
                AppResult.Success(frenchMovie.copy(subtitleLanguages = emptyList()))
            val moviePage = viewModel()
            advanceUntilIdle()
            moviePage.tracksUi.value.heading
                .shouldBeInstanceOf<TracksHeading.Offer>()

            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(seasonTwo)
            val seasonPage = viewModel()
            advanceUntilIdle()
            val placeholders =
                seasonPage
                    .episodeEntries()
                    .filterIsInstance<EpisodeEntry.Placeholder>()
            placeholders.map { it.requestable } shouldContainExactly listOf(true, false)
            placeholders.map { it.badge } shouldContainExactly listOf(null, MissingBadge.Requested)
        }

    @Test
    fun `the Play build reads no offer, keeps the placeholders, and offers no request`() =
        runTest(dispatcher) {
            acquisition = false
            releasesAvailable.value = true
            missingAvailable.value = true
            coEvery { releases.releases(any()) } returns AppResult.Success(offer)
            coEvery { missingRepository.missing(ITEM_ID) } returns AppResult.Success(missingEpisode)

            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(frenchMovie)
            val moviePage = viewModel()
            advanceUntilIdle()
            moviePage.tracksUi.value.heading shouldBe TracksHeading.None
            moviePage.tracksUi.value.audio
                .none { it.style != TagStyle.HAS } shouldBe true

            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(seasonTwo)
            val seasonPage = viewModel()
            advanceUntilIdle()
            val list = episodeList(seasonPage.uiState.value.episodes, seasonPage.missingUi.value.episodes)
            list.header shouldBe null
            list.entries.filterIsInstance<EpisodeEntry.Placeholder>().map { it.badge } shouldContainExactly
                listOf(MissingBadge.Missing, MissingBadge.Missing)
            list.entries.filterIsInstance<EpisodeEntry.Placeholder>().none { it.requestable } shouldBe true
            coVerify(exactly = 0) { releases.releases(any()) }
        }

    @Test
    fun `a request's outcome reaches the page's snackbar`() =
        runTest(dispatcher) {
            missingAvailable.value = true
            coEvery { missingRepository.missing(ITEM_ID) } returns AppResult.Success(missingEpisode)
            coEvery { missingRepository.request(any(), any(), any()) } returns MissingRequestOutcome.Sent
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(seasonTwo)
            val model = viewModel()
            advanceUntilIdle()

            model.missing.requestEpisode(2, 3)
            advanceUntilIdle()

            model.uiState.value.userMessage shouldBe UserMessage.EpisodeRequested
        }

    @Test
    fun `a download progressing on a real episode does not rebuild the missing placeholders`() =
        runTest(dispatcher) {
            missingAvailable.value = true
            coEvery { missingRepository.missing(ITEM_ID) } returns AppResult.Success(missingEpisode)
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(seasonTwo)
            val model = viewModel()
            advanceUntilIdle()
            val before = model.missingUi.value

            for (percent in listOf(10, 20, 30)) {
                downloadStates.value = mapOf(EPISODE_1 to DownloadState.Downloading(percent / 100f))
                advanceUntilIdle()
            }

            model.missingUi.value shouldBeSameInstanceAs before
            model.uiState.value.episodes
                .first()
                .downloadState
                .shouldBeInstanceOf<DownloadState.Downloading>()
        }

    @Test
    fun `an episode that arrives in the library reloads the page, so the real row replaces the placeholder`() =
        runTest(dispatcher) {
            missingAvailable.value = true
            coEvery { missingRepository.missing(ITEM_ID) } returns AppResult.Success(missingEpisode)
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(seasonTwo)
            val model = viewModel()
            advanceUntilIdle()
            coVerify(exactly = 1) { repository.getEpisodes(any(), any()) }

            val arrived =
                missingEpisode.copy(
                    seasons =
                        missingEpisode.seasons.map { season ->
                            season.copy(episodes = season.episodes?.map { it.copy(state = MissingState.AVAILABLE) })
                        },
                )
            coEvery { missingRepository.missing(ITEM_ID) } returns AppResult.Success(arrived)
            model.missing.refresh()
            advanceUntilIdle()

            coVerify(exactly = 2) { repository.getEpisodes(any(), any()) }
        }

    @Test
    fun `a season page with missing episodes keeps its real ones, slots the missing in, and has no seasons row`() =
        runTest(dispatcher) {
            missingAvailable.value = true
            // As the fork answers a Season item: its own season only, the episodes it knows included.
            val partial =
                MissingInfo(
                    canRequest = true,
                    episodesKnown = true,
                    seasons =
                        listOf(
                            MissingInfo.Season(
                                seasonNumber = 2,
                                name = "Season 2",
                                episodeCount = 8,
                                missingCount = 6,
                                state = MissingState.PARTIAL,
                                progress = null,
                                episodes =
                                    (1..8).map { number ->
                                        val state = if (number <= 2) MissingState.AVAILABLE else MissingState.MISSING
                                        MissingInfo.Episode(2, number, "E$number", null, state, null)
                                    },
                            ),
                        ),
                )
            coEvery { missingRepository.missing(ITEM_ID) } returns AppResult.Success(partial)
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(seasonTwo)
            val model = viewModel()
            advanceUntilIdle()

            val entries = model.episodeEntries()
            entries.map { it.key } shouldContainExactly
                listOf(EPISODE_1, EPISODE_2) + (3..8).map { "missing-episode-2-$it" }
            episodeList(model.uiState.value.episodes, model.missingUi.value.episodes).header?.count shouldBe 6
            seasonCards(model.uiState.value.seasons, model.missingUi.value.seasons) shouldBe emptyList()
        }

    private fun ItemDetailViewModel.episodeEntries() =
        episodeList(uiState.value.episodes, missingUi.value.episodes).entries
}
