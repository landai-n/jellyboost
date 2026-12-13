package dev.jellyboost.core.common.prune

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.model.ItemType
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import java.io.IOException

/** The web client's `notices.ts` and `keepForeverStore.ts` rules, with its test cases where it has them. */
class PruneRulesTest {
    // ---- countdown -----------------------------------------------------------------------------------

    @ParameterizedTest(name = "{0} ms left reads {1} days")
    @CsvSource(
        // past, now and within the minute of slack: today
        "-86400000, 0",
        "0, 0",
        "60000, 0",
        // any part of a day past the slack rounds up to a whole one
        "60001, 1",
        "86400000, 1",
        "86460000, 1",
        "86460001, 2",
        "432000000, 5",
        "432060001, 6",
    )
    fun `days left are whole days rounded up with a minute of slack`(
        remainingMillis: Long,
        days: Int,
    ) {
        PruneRules.daysLeft(pruneAtEpochMillis = NOW + remainingMillis, nowEpochMillis = NOW) shouldBe days
    }

    // ---- which notices a page shows ------------------------------------------------------------------

    private val movie = notice(id = "n1", itemId = MOVIE_ID, pruneAt = NOW + 5 * DAY)
    private val season2 =
        notice(
            id = "n2",
            kind = LeavingKind.SEASON,
            itemId = SEASON_2_ID,
            seriesId = SERIES_ID,
            title = "Night Shift S02",
            seriesName = "Night Shift",
            seasonNumber = 2,
            pruneAt = NOW + 1 * DAY,
        )
    private val specials =
        notice(
            id = "n3",
            kind = LeavingKind.SEASON,
            itemId = SPECIALS_ID,
            seriesId = SERIES_ID,
            title = "Night Shift S00",
            seriesName = "Night Shift",
            seasonNumber = 0,
            pruneAt = NOW + 6 * DAY,
        )
    private val all = listOf(specials, movie, season2)

    @Test
    fun `a movie and a season show their own notice`() {
        PruneRules.noticesForItem(MOVIE_ID, ItemType.MOVIE, null, all) shouldContainExactly listOf(movie)
        PruneRules.noticesForItem(SEASON_2_ID, ItemType.SEASON, null, all) shouldContainExactly listOf(season2)
    }

    @Test
    fun `an episode shows its season's notice, and nothing without a season`() {
        PruneRules.noticesForItem("e1", ItemType.EPISODE, SEASON_2_ID, all) shouldContainExactly listOf(season2)
        PruneRules.noticesForItem("e1", ItemType.EPISODE, null, all).shouldBeEmpty()
    }

    @Test
    fun `a series shows its seasons' notices soonest first`() {
        PruneRules.noticesForItem(SERIES_ID, ItemType.SERIES, null, all) shouldContainExactly listOf(season2, specials)
    }

    @Test
    fun `ids match whatever their spelling`() {
        val dashed = "0000000a-0000-0000-0000-00000000000A"
        val notice = movie.copy(itemId = "0000000a00000000000000000000000a")
        PruneRules.noticesForItem(dashed, ItemType.MOVIE, null, listOf(notice)) shouldContainExactly listOf(notice)
    }

    @Test
    fun `other kinds of item show nothing`() {
        PruneRules.noticesForItem(MOVIE_ID, ItemType.AUDIO, null, all).shouldBeEmpty()
    }

    @Test
    fun `the row is soonest first, then by title`() {
        val sameDay = movie.copy(id = "n4", title = "Aardvark", pruneAtEpochMillis = season2.pruneAtEpochMillis)
        PruneRules.sortedBySoonest(all + sameDay) shouldContainExactly listOf(sameDay, season2, movie, specials)
    }

    @Test
    fun `a season is named by its series`() {
        season2.displayTitle shouldBe "Night Shift"
        movie.displayTitle shouldBe movie.title
        season2.copy(seriesName = null).displayTitle shouldBe "Night Shift S02"
    }

    @Test
    fun `keep and keep forever need both the account's right and the notice's`() {
        PruneRules.canKeep(movie, userMayKeep = true) shouldBe true
        PruneRules.canKeep(movie, userMayKeep = false) shouldBe false
        PruneRules.canKeep(movie.copy(canKeep = false), userMayKeep = true) shouldBe false
        PruneRules.canKeepForever(movie, userMayKeep = true) shouldBe true
        PruneRules.canKeepForever(movie.copy(canKeepForever = false), userMayKeep = true) shouldBe false
        PruneRules.canKeepForever(movie, userMayKeep = false) shouldBe false
    }

    // ---- keep forever --------------------------------------------------------------------------------

    @Test
    fun `the detail view follows the web's keepForeverView`() {
        PruneRules.keepForeverView(null) shouldBe KeepForeverView.HIDDEN
        PruneRules.keepForeverView(state(kept = false, canChange = true)) shouldBe KeepForeverView.TOGGLE
        PruneRules.keepForeverView(state(kept = true, canChange = true)) shouldBe KeepForeverView.TOGGLE
        PruneRules.keepForeverView(state(kept = true, inherited = true, canChange = true)) shouldBe
            KeepForeverView.LABEL
        PruneRules.keepForeverView(state(kept = true, canChange = false)) shouldBe KeepForeverView.LABEL
        PruneRules.keepForeverView(state(kept = false, canChange = false)) shouldBe KeepForeverView.HIDDEN
    }

    @Test
    fun `the toggle shows while pruning is switched off`() {
        PruneRules.keepForeverView(state(kept = false, canChange = true, enabled = false)) shouldBe
            KeepForeverView.TOGGLE
    }

    @ParameterizedTest
    @EnumSource(ItemType::class)
    fun `keep forever exists on movies, series and seasons only`(type: ItemType) {
        PruneRules.supportsKeepForever(type) shouldBe
            (type == ItemType.MOVIE || type == ItemType.SERIES || type == ItemType.SEASON)
    }

    @Test
    fun `batch options apply when at least one selected title would change`() {
        val states =
            KeepForeverStates(
                canChange = true,
                enabled = true,
                flags =
                    mapOf(
                        "a" to KeepForeverFlag(kept = false, inherited = false),
                        "b" to KeepForeverFlag(kept = true, inherited = false),
                        "c" to KeepForeverFlag(kept = true, inherited = true),
                    ),
            )
        PruneRules.options(states, listOf("a")) shouldBe KeepForeverOptions(keep = true, release = false)
        PruneRules.options(states, listOf("b")) shouldBe KeepForeverOptions(keep = false, release = true)
        PruneRules.options(states, listOf("a", "b")) shouldBe KeepForeverOptions(keep = true, release = true)
        PruneRules.options(states, listOf("c", "unknown")) shouldBe KeepForeverOptions.None
        PruneRules.options(states.copy(canChange = false), listOf("a", "b")) shouldBe KeepForeverOptions.None
        PruneRules.options(null, listOf("a")) shouldBe KeepForeverOptions.None
        PruneRules.batchTargets(states, listOf("a", "b", "c", "unknown"), keep = true) shouldContainExactly listOf("a")
        PruneRules.batchTargets(states, listOf("a", "b", "c"), keep = false) shouldContainExactly listOf("b")
    }

    // ---- failures ------------------------------------------------------------------------------------

    @Test
    fun `a 409 or a vanished notice is no longer leaving, never retried`() {
        PruneRules.keepFailure(AppError.Server(statusCode = 409)) shouldBe PruneFailure.NO_LONGER_LEAVING
        PruneRules.keepFailure(AppError.NotFound(id = "")) shouldBe PruneFailure.NO_LONGER_LEAVING
    }

    @Test
    fun `network and server-side failures are retryable, refusals are not`() {
        PruneRules.changeFailure(AppError.Network(IOException())) shouldBe PruneFailure.RETRYABLE
        PruneRules.changeFailure(AppError.Server(statusCode = 503)) shouldBe PruneFailure.RETRYABLE
        PruneRules.changeFailure(AppError.Server(statusCode = 408)) shouldBe PruneFailure.RETRYABLE
        PruneRules.changeFailure(AppError.Server(statusCode = 429)) shouldBe PruneFailure.RETRYABLE
        PruneRules.changeFailure(AppError.Server(statusCode = null)) shouldBe PruneFailure.RETRYABLE
        PruneRules.changeFailure(AppError.Server(statusCode = 409)) shouldBe PruneFailure.REFUSED
        PruneRules.changeFailure(AppError.Unauthorized()) shouldBe PruneFailure.REFUSED
        PruneRules.keepFailure(AppError.Unauthorized()) shouldBe PruneFailure.REFUSED
        PruneRules.keepFailure(AppError.Network()) shouldBe PruneFailure.RETRYABLE
    }

    private fun state(
        kept: Boolean,
        canChange: Boolean,
        inherited: Boolean = false,
        enabled: Boolean = true,
    ) = KeepForeverState(MOVIE_ID, kept = kept, inherited = inherited, canChange = canChange, enabled = enabled)

    private companion object {
        const val NOW = 1_797_000_000_000L
        const val DAY = 86_400_000L
        const val MOVIE_ID = "0000000000000000000000000000b001"
        const val SEASON_2_ID = "0000000000000000000000000000b002"
        const val SERIES_ID = "0000000000000000000000000000b003"
        const val SPECIALS_ID = "0000000000000000000000000000b005"

        @Suppress("LongParameterList")
        fun notice(
            id: String,
            itemId: String,
            pruneAt: Long,
            kind: LeavingKind = LeavingKind.MOVIE,
            seriesId: String? = null,
            title: String = "Paper Harbour",
            seriesName: String? = null,
            seasonNumber: Int? = null,
        ) = LeavingNotice(
            id = id,
            kind = kind,
            itemId = itemId,
            seriesId = seriesId,
            title = title,
            seriesName = seriesName,
            seasonNumber = seasonNumber,
            pruneAtEpochMillis = pruneAt,
            canKeep = true,
            canKeepForever = true,
        )
    }
}
