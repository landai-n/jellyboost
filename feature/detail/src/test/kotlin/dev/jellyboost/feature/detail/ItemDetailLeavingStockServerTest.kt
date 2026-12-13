package dev.jellyboost.feature.detail

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.prune.KeepForeverView
import dev.jellyboost.core.common.prune.LeavingState
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Route area `Jellyboost/Prune` on the detail page, against an unmodified Jellyfin server (the repository reads
 * [LeavingState.Absent]): no panel, no toggle, no mark, and no keep-forever read sent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ItemDetailLeavingStockServerTest : ItemDetailViewModelFixture() {
    @BeforeEach
    fun setUpEpisodes() {
        coEvery { repository.getEpisodes(any(), any()) } returns AppResult.Success(emptyList())
        coEvery { repository.getSeriesEpisodes(any()) } returns AppResult.Success(emptyList())
    }

    @Test
    fun `on a stock server no movie, series or season page shows any of it`() =
        runTest(dispatcher) {
            leaving.value = LeavingState.Absent
            for (item in listOf(movie, series, season)) {
                coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(item)
                val model = viewModel()
                advanceUntilIdle()

                model.leavingUi.value.lines
                    .shouldBeEmpty()
                model.leavingUi.value.foreverView shouldBe KeepForeverView.HIDDEN
                model.leavingMessage.value shouldBe null
            }
            coVerify(exactly = 0) { prune.keepForeverState(any()) }
        }
}
