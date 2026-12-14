package dev.jellyboost.feature.detail.missing

import dev.jellyboost.core.common.missing.MissingInfo
import dev.jellyboost.core.common.missing.MissingState
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.time.LocalDate

/** The web fork's `place.test.ts`, then the cards and rows both builds draw from it. */
class MissingPlacementTest {
    private val real = listOf(Placed("a", 1), Placed("b", 4), Placed("c", 5))

    @Test
    fun `puts each placeholder before the first real item with a higher number`() {
        placeAmong(real, listOf(6, 3, 2)) { it } shouldContainExactly listOf(2 to "b", 3 to "b", 6 to null)
    }

    @Test
    fun `drops a placeholder for a number the page already shows`() {
        placeAmong(real, listOf(4, 0)) { it } shouldContainExactly listOf(0 to "a")
    }

    @Test
    fun `appends everything when the page has no real item`() {
        placeAmong(emptyList(), listOf(2, 1)) { it } shouldContainExactly listOf(1 to null, 2 to null)
    }

    @Test
    fun `keeps refreshing only while something is on its way`() {
        listOf(MissingState.REQUESTED, MissingState.DOWNLOADING, MissingState.MISSING, MissingState.UPCOMING)
            .map { it.isMoving() } shouldContainExactly listOf(true, true, false, false)
    }

    private fun seasonItem(number: Int) =
        JellyfinItem(id = "season-$number", name = "Season $number", type = ItemType.SEASON, indexNumber = number)

    private fun season(
        number: Int,
        state: MissingState,
        missing: Int = 0,
        episodes: List<MissingInfo.Episode>? = null,
        progress: Float? = null,
    ) = MissingInfo.Season(
        number,
        null,
        episodeCount = 10,
        missingCount = missing,
        state = state,
        progress = progress,
        episodes = episodes,
    )

    private fun info(
        vararg seasons: MissingInfo.Season,
        canRequest: Boolean = true,
        episodesKnown: Boolean = true,
    ) = MissingInfo(canRequest, episodesKnown, seasons.toList())

    @Test
    fun `seasons - badges on real cards, placeholders slotted by number, specials never missing`() {
        val missing =
            info(
                season(0, MissingState.MISSING, missing = 4),
                season(1, MissingState.AVAILABLE),
                season(2, MissingState.PARTIAL, missing = 3),
                season(3, MissingState.MISSING, missing = 10),
                season(5, MissingState.UPCOMING),
                season(6, MissingState.DOWNLOADING, progress = 0.4f),
            )
        val cards = seasonCards(listOf(seasonItem(1), seasonItem(2), seasonItem(4)), missing, acquisition = true)

        cards.map { it.key } shouldContainExactly
            listOf("season-1", "season-2", "missing-season-3", "season-4", "missing-season-5", "missing-season-6")
        (cards[0] as SeasonCard.Real).badge shouldBe null
        (cards[1] as SeasonCard.Real).badge shouldBe MissingBadge.Count(3)
        val third = cards[2].shouldBeInstanceOf<SeasonCard.Placeholder>()
        third.requestable shouldBe true
        third.badge shouldBe MissingBadge.Missing
        (cards[4] as SeasonCard.Placeholder).requestable shouldBe false
        (cards[4] as SeasonCard.Placeholder).badge shouldBe MissingBadge.Upcoming
        (cards[5] as SeasonCard.Placeholder).badge shouldBe MissingBadge.Downloading(40)
    }

    @Test
    fun `seasons in the play build keep placeholders and badges but offer no request and no progress`() {
        val missing =
            info(
                season(3, MissingState.MISSING, missing = 10),
                season(4, MissingState.REQUESTED, missing = 10),
                season(5, MissingState.DOWNLOADING, progress = 0.4f),
            )
        val cards = seasonCards(listOf(seasonItem(1)), missing, acquisition = false)

        cards.filterIsInstance<SeasonCard.Placeholder>().map { it.requestable } shouldContainExactly
            listOf(false, false, false)
        cards.filterIsInstance<SeasonCard.Placeholder>().map { it.badge } shouldContainExactly
            listOf(MissingBadge.Missing, MissingBadge.Missing, MissingBadge.Missing)
    }

    @Test
    fun `a server that does not let this account request shows no request either`() {
        val cards =
            seasonCards(emptyList(), info(season(3, MissingState.MISSING, missing = 2), canRequest = false), true)
        (cards.single() as SeasonCard.Placeholder).requestable shouldBe false
    }

    private fun episodeItem(number: Int) =
        JellyfinItem(id = "episode-$number", name = "E$number", type = ItemType.EPISODE, indexNumber = number)

    private fun episode(
        number: Int,
        state: MissingState,
        progress: Float? = null,
    ) = MissingInfo.Episode(
        2,
        number,
        name = "Name $number",
        airDate = LocalDate.of(2025, 10, number),
        state = state,
        progress = progress,
    )

    private val seasonTwo =
        info(
            season(
                2,
                MissingState.PARTIAL,
                missing = 3,
                episodes =
                    listOf(
                        episode(1, MissingState.AVAILABLE),
                        episode(3, MissingState.MISSING),
                        episode(5, MissingState.DOWNLOADING, progress = 0.4f),
                        episode(6, MissingState.MISSING),
                        episode(7, MissingState.REQUESTED),
                        episode(8, MissingState.UPCOMING),
                    ),
            ),
        )

    @Test
    fun `episodes - placeholders slotted among the real rows, Request on the missing ones, a header for all`() {
        val list = episodeList(listOf(episodeItem(1), episodeItem(2), episodeItem(4)), 2, seasonTwo, acquisition = true)

        list.entries.map { it.key } shouldContainExactly
            listOf(
                "episode-1",
                "episode-2",
                "missing-episode-2-3",
                "episode-4",
                "missing-episode-2-5",
                "missing-episode-2-6",
                "missing-episode-2-7",
                "missing-episode-2-8",
            )
        val placeholders = list.entries.filterIsInstance<EpisodeEntry.Placeholder>()
        placeholders.map { it.requestable } shouldContainExactly listOf(true, false, true, false, false)
        placeholders.map { it.badge } shouldContainExactly
            listOf(null, MissingBadge.Downloading(40), null, MissingBadge.Requested, MissingBadge.Upcoming)
        placeholders[1].progress shouldBe 0.4f
        placeholders[4].upcoming shouldBe true
        list.header shouldBe MissingHeader(count = 2, wholeSeason = false, inFlight = false)
    }

    @Test
    fun `episodes in the play build - no Request, no header, requested and downloading read Missing`() {
        val list = episodeList(listOf(episodeItem(1)), 2, seasonTwo, acquisition = false)

        val placeholders = list.entries.filterIsInstance<EpisodeEntry.Placeholder>()
        placeholders.none { it.requestable } shouldBe true
        placeholders.map { it.badge } shouldContainExactly
            listOf(
                MissingBadge.Missing,
                MissingBadge.Missing,
                MissingBadge.Missing,
                MissingBadge.Missing,
                MissingBadge.Upcoming,
            )
        placeholders.all { it.progress == null } shouldBe true
        list.header shouldBe null
    }

    @Test
    fun `one missing episode has no Request all bar`() {
        val one =
            info(season(2, MissingState.PARTIAL, missing = 1, episodes = listOf(episode(3, MissingState.MISSING))))
        episodeList(emptyList(), 2, one, acquisition = true).header shouldBe null
    }

    @Test
    fun `episodes not known - a bar asks for the season instead`() {
        val unknown = info(season(2, MissingState.PARTIAL, missing = 4), episodesKnown = false)

        val list = episodeList(listOf(episodeItem(1)), 2, unknown, acquisition = true)

        list.entries.map { it.key } shouldContainExactly listOf("episode-1")
        list.header shouldBe MissingHeader(count = 4, wholeSeason = true, inFlight = false, seasonNumber = 2)
        episodeList(listOf(episodeItem(1)), 2, unknown, acquisition = false).header shouldBe null
    }

    @Test
    fun `the specials season is never shown as missing`() {
        val specials =
            info(season(0, MissingState.MISSING, missing = 3, episodes = listOf(episode(1, MissingState.MISSING))))
        episodeList(emptyList(), 0, specials, acquisition = true) shouldBe EpisodeListUi(emptyList(), null)
    }

    @Test
    fun `a request in flight disables its own button only`() {
        val list =
            episodeList(emptyList(), 2, seasonTwo, acquisition = true, inFlight = setOf(RequestKey.Episode(2, 3)))
        list.entries.filterIsInstance<EpisodeEntry.Placeholder>().map { it.inFlight } shouldContainExactly
            listOf(true, false, false, false, false)
    }
}
