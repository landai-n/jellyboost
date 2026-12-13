package dev.jellyboost.feature.detail

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.KeepForeverView
import dev.jellyboost.core.common.prune.LeavingKind
import dev.jellyboost.core.common.prune.LeavingNotice
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.ui.prune.PruneMessage
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class ItemDetailLeavingTest : ItemDetailViewModelFixture() {
    @BeforeEach
    fun setUpEpisodes() {
        coEvery { repository.getEpisodes(any(), any()) } returns AppResult.Success(emptyList())
        coEvery { repository.getSeriesEpisodes(any()) } returns AppResult.Success(emptyList())
    }

    private val movieNotice =
        LeavingNotice(
            id = "n-movie",
            kind = LeavingKind.MOVIE,
            itemId = ITEM_ID,
            seriesId = null,
            title = "Arrival",
            seriesName = null,
            seasonNumber = null,
            pruneAtEpochMillis = 5_000L,
            canKeep = true,
            canKeepForever = true,
        )

    private fun seasonNotice(
        id: String,
        seasonId: String,
        number: Int,
        at: Long,
    ) = movieNotice.copy(
        id = id,
        kind = LeavingKind.SEASON,
        itemId = seasonId,
        seriesId = ITEM_ID,
        title = "Westworld S$number",
        seriesName = "Westworld",
        seasonNumber = number,
        pruneAtEpochMillis = at,
    )

    private fun available(
        vararg notices: LeavingNotice,
        online: Boolean = true,
        canKeep: Boolean = true,
    ) = LeavingState.Available(canKeep = canKeep, notices = notices.toList(), online = online, loaded = true)

    private fun forever(
        kept: Boolean,
        inherited: Boolean = false,
        canChange: Boolean = true,
    ) = KeepForeverState(ITEM_ID, kept = kept, inherited = inherited, canChange = canChange, enabled = true)

    @Test
    fun `a leaving movie has one line, Keep it without the infinity button, and a toggle`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)
            coEvery { prune.keepForeverState(ITEM_ID) } returns AppResult.Success(forever(kept = false))
            leaving.value = available(movieNotice)
            val model = viewModel()
            advanceUntilIdle()

            val ui = model.leavingUi.value
            ui.lines.single().showKeep shouldBe true
            ui.lines.single().showKeepForever shouldBe false
            ui.lines.single().seasonNumber shouldBe null
            ui.foreverView shouldBe KeepForeverView.TOGGLE
            ui.kept shouldBe false
        }

    @Test
    fun `a series lists its leaving seasons soonest first, each with Keep it and the infinity button`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(series)
            leaving.value =
                available(
                    seasonNotice("n-s2", "season-2", number = 2, at = 9_000L),
                    seasonNotice("n-s0", "season-0", number = 0, at = 3_000L),
                    movieNotice.copy(id = "elsewhere", itemId = "other"),
                )
            val model = viewModel()
            advanceUntilIdle()

            val lines = model.leavingUi.value.lines
            lines.map { it.noticeId } shouldContainExactly listOf("n-s0", "n-s2")
            lines.map { it.seasonNumber } shouldContainExactly listOf(0, 2)
            lines.all { it.showKeepForever } shouldBe true
        }

    @Test
    fun `an episode shows its season's notice and no toggle`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(episode)
            leaving.value = available(seasonNotice("n-season", SEASON_ID, number = 1, at = 1_000L))
            val model = viewModel()
            advanceUntilIdle()

            model.leavingUi.value.lines
                .single()
                .noticeId shouldBe "n-season"
            model.leavingUi.value.foreverView shouldBe KeepForeverView.HIDDEN
            coVerify(exactly = 0) { prune.keepForeverState(any()) }
        }

    @Test
    fun `a season kept through its series reads, even for someone who may change it`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(season)
            coEvery { prune.keepForeverState(ITEM_ID) } returns
                AppResult.Success(forever(kept = true, inherited = true))
            leaving.value = available()
            val model = viewModel()
            advanceUntilIdle()

            model.leavingUi.value.foreverView shouldBe KeepForeverView.LABEL
            model.leavingUi.value.inherited shouldBe true
        }

    @Test
    fun `someone who may not change it sees the mark only when kept`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)
            coEvery { prune.keepForeverState(ITEM_ID) } returns
                AppResult.Success(forever(kept = false, canChange = false))
            leaving.value = available()
            val model = viewModel()
            advanceUntilIdle()
            model.leavingUi.value.foreverView shouldBe KeepForeverView.HIDDEN

            coEvery { prune.keepForeverState(ITEM_ID) } returns
                AppResult.Success(forever(kept = true, canChange = false))
            model.refresh()
            advanceUntilIdle()
            model.leavingUi.value.foreverView shouldBe KeepForeverView.LABEL
        }

    @Test
    fun `the toggle flips quietly and shows the server's answer`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)
            coEvery { prune.keepForeverState(ITEM_ID) } returns AppResult.Success(forever(kept = false))
            coEvery { prune.setKeepForever(ITEM_ID, true) } returns AppResult.Success(forever(kept = true))
            leaving.value = available()
            val model = viewModel()
            advanceUntilIdle()

            model.leaving.toggleForever()
            advanceUntilIdle()

            model.leavingUi.value.kept shouldBe true
            model.leavingMessage.value shouldBe null
        }

    @Test
    fun `offline the panel keeps its countdown and the toggle only says why`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)
            coEvery { prune.keepForeverState(ITEM_ID) } returns AppResult.Success(forever(kept = false))
            leaving.value = available(movieNotice, online = false)
            val model = viewModel()
            advanceUntilIdle()

            model.leavingUi.value.online shouldBe false
            model.leavingUi.value.lines
                .single()
                .pruneAtEpochMillis shouldBe 5_000L

            model.leaving.toggleForever()
            model.leaving.keep("n-movie")
            advanceUntilIdle()

            model.leavingMessage.value shouldBe PruneMessage.OfflineKeep
            coVerify(exactly = 0) { prune.setKeepForever(any(), any()) }
            coVerify(exactly = 0) { prune.keep(any()) }
        }

    @Test
    fun `a 409 on Keep it says the title is no longer leaving`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)
            coEvery { prune.keep("n-movie") } returns AppResult.Failure(AppError.Server(statusCode = 409))
            leaving.value = available(movieNotice)
            val model = viewModel()
            advanceUntilIdle()

            model.leaving.keep("n-movie")
            advanceUntilIdle()

            model.leavingMessage.value shouldBe PruneMessage.NoLongerLeaving
        }

    @Test
    fun `an account that may not keep sees the countdown without buttons`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(series)
            leaving.value = available(seasonNotice("n-s1", "season-1", number = 1, at = 1_000L), canKeep = false)
            val model = viewModel()
            advanceUntilIdle()

            val line =
                model.leavingUi.value.lines
                    .single()
            line.showKeep shouldBe false
            line.showKeepForever shouldBe false
        }

    @Test
    fun `nothing is asked before the server is known`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)
            val model = viewModel()
            advanceUntilIdle()

            model.leavingUi.value.lines
                .shouldBeEmpty()
            model.leavingUi.value.foreverView shouldBe KeepForeverView.HIDDEN
            coVerify(exactly = 0) { prune.keepForeverState(any()) }
        }
}
