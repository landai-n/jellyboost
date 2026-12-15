package dev.jellyboost.feature.detail

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.trailers.TrailerLookup
import dev.jellyboost.feature.detail.trailer.TrailerAt
import dev.jellyboost.feature.detail.trailer.TrailerStage
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Route area `Jellyboost/Trailers` on the detail page, against an unmodified Jellyfin server (the repository answers
 * [TrailerLookup.None]): the hero is exactly today's, no player is built, and nothing fails.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ItemDetailTrailerStockServerTest : ItemDetailViewModelFixture() {
    @Test
    fun `on a stock server a movie or series page has no trailer and builds no player`() =
        runTest(dispatcher) {
            for (item in listOf(movie, series)) {
                coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(item)
                val model = viewModel()
                advanceUntilIdle()
                model.trailer.onStarted()
                model.trailer.onResumed(true)
                advanceTimeBy(5_000)
                runCurrent()

                model.trailerUi.value.stage shouldBe TrailerStage.NONE
                model.uiState.value.errorMessage shouldBe null
            }
            trailerPlayers.created.shouldBeEmpty()
        }

    @Test
    fun `on a Jellyboost server with a trailer the page prepares it, and clearing the page releases it`() =
        runTest(dispatcher) {
            trailerRepository.answer = TrailerLookup.Available(TrailerAt)
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)
            val store = ViewModelStore()
            val model =
                ViewModelProvider(
                    store,
                    viewModelFactory { initializer { viewModel() } },
                )[ItemDetailViewModel::class.java]
            advanceUntilIdle()
            model.trailer.onStarted()
            runCurrent()

            model.trailerUi.value.stage shouldBe TrailerStage.PREPARING
            trailerRepository.asked shouldContainExactly listOf(ITEM_ID)
            trailerPlayers.last.released shouldBe false

            store.clear()
            trailerPlayers.last.released shouldBe true
        }
}
