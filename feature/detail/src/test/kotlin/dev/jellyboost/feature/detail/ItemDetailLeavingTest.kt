package dev.jellyboost.feature.detail

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.KeepForeverView
import dev.jellyboost.core.common.prune.LeavingKind
import dev.jellyboost.core.common.prune.LeavingNotice
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneChange
import dev.jellyboost.core.ui.prune.PruneMessage
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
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
            // As the repository does: the answer is also published on keepForeverChanges.
            coEvery { prune.setKeepForever(ITEM_ID, true) } coAnswers {
                keepForeverChanges.emit(forever(kept = true))
                AppResult.Success(PruneChange(forever(kept = true), byThisCall = true))
            }
            leaving.value = available()
            val model = viewModel()
            advanceUntilIdle()

            model.leaving.toggleForever()
            advanceUntilIdle()

            model.leavingUi.value.kept shouldBe true
            model.leavingUi.value.title shouldBe "Arrival"
            model.leavingMessage.value shouldBe null
        }

    @Test
    fun `a tap on a toggle drawn before a change elsewhere shows that change and undoes nothing`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)
            coEvery { prune.keepForeverState(ITEM_ID) } returns AppResult.Success(forever(kept = false))
            leaving.value = available()
            val model = viewModel()
            advanceUntilIdle()
            model.leavingUi.value.kept shouldBe false

            coEvery { prune.keepForeverState(ITEM_ID) } returns AppResult.Success(forever(kept = true))
            model.leaving.toggleForever()
            advanceUntilIdle()

            model.leavingUi.value.kept shouldBe true
            coVerify(exactly = 0) { prune.setKeepForever(any(), any()) }
        }

    @Test
    fun `a toggle tap whose read fails changes nothing and says so`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)
            coEvery { prune.keepForeverState(ITEM_ID) } returns AppResult.Success(forever(kept = false))
            leaving.value = available()
            val model = viewModel()
            advanceUntilIdle()

            coEvery { prune.keepForeverState(ITEM_ID) } returns AppResult.Failure(AppError.Server(statusCode = 400))
            model.leaving.toggleForever()
            advanceUntilIdle()

            model.leavingMessage.value shouldBe PruneMessage.KeepForeverFailed("Arrival", ITEM_ID, true, false)
            coVerify(exactly = 0) { prune.setKeepForever(any(), any()) }
        }

    @Test
    fun `a transient failure reading the toggle is retried`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)
            coEvery { prune.keepForeverState(ITEM_ID) } returnsMany
                listOf(AppResult.Failure(AppError.Network()), AppResult.Success(forever(kept = true)))
            leaving.value = available()
            val model = viewModel()
            runCurrent()
            model.leavingUi.value.foreverView shouldBe KeepForeverView.HIDDEN

            advanceTimeBy(3_000L)
            runCurrent()

            model.leavingUi.value.foreverView shouldBe KeepForeverView.TOGGLE
            model.leavingUi.value.kept shouldBe true
        }

    @Test
    fun `the toggle is read again when the page comes back, and after a change made elsewhere`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(season)
            coEvery { prune.keepForeverState(ITEM_ID) } returns AppResult.Success(forever(kept = false))
            leaving.value = available()
            val model = viewModel()
            advanceUntilIdle()
            model.leaving.onStart()
            advanceUntilIdle()
            coVerify(exactly = 1) { prune.keepForeverState(ITEM_ID) }
            model.leavingUi.value.title shouldBe "Season 1"

            coEvery { prune.keepForeverState(ITEM_ID) } returns AppResult.Success(forever(kept = true))
            model.leaving.onStart()
            advanceUntilIdle()
            model.leavingUi.value.kept shouldBe true
            coVerify { prune.refreshNoticesIfStale() }

            coEvery { prune.keepForeverState(ITEM_ID) } returns
                AppResult.Success(forever(kept = true, inherited = true))
            keepForeverChanges.emit(
                KeepForeverState(SERIES_ID, kept = true, inherited = false, canChange = true, enabled = true),
            )
            advanceUntilIdle()
            model.leavingUi.value.inherited shouldBe true
        }

    @Test
    fun `while a line's keep is in flight its keep forever waits too`() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<AppResult<PruneChange<Unit>>>()
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(series)
            coEvery { prune.keep("n-s1") } coAnswers { gate.await() }
            leaving.value = available(seasonNotice("n-s1", "season-1", number = 1, at = 1_000L))
            val model = viewModel()
            advanceUntilIdle()

            model.leaving.keep("n-s1")
            runCurrent()
            model.leavingUi.value.lines
                .single()
                .busy shouldBe true
            model.leaving.keepNoticeForever("n-s1")
            runCurrent()

            coVerify(exactly = 0) { prune.setKeepForever(any(), any()) }
            gate.complete(AppResult.Success(PruneChange(Unit, byThisCall = true)))
            advanceUntilIdle()
            model.leavingUi.value.lines
                .single()
                .busy shouldBe false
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
