package dev.jellyboost.player.ui

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.releases.OutOfSyncOutcome
import dev.jellyboost.player.PlayerFixtures
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Route area `Jellyboost/Releases` in the player: Out of sync is offered for a movie or episode of a Jellyboost
 * server only — never against an unmodified Jellyfin server — and each answer reads as its own message.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PlayerOutOfSyncTest : PlayerViewModelFixture() {
    @Test
    fun `a stock server offers no Out of sync and is asked nothing`() =
        runTest(dispatcher) {
            val model = viewModel()
            advanceUntilIdle()

            model.uiState.value.offersOutOfSync shouldBe false
            model.reportOutOfSync()
            advanceUntilIdle()
            coVerify(exactly = 0) { releases.outOfSync(any()) }
        }

    @Test
    fun `a movie on a Jellyboost server offers it`() =
        runTest(dispatcher) {
            releasesAvailable.value = true
            val model = viewModel()
            advanceUntilIdle()

            model.uiState.value.offersOutOfSync shouldBe true
        }

    @Test
    fun `something other than a movie or an episode does not`() =
        runTest(dispatcher) {
            releasesAvailable.value = true
            coEvery { repository.getItem(any()) } returns
                AppResult.Success(JellyfinItem(id = "x", name = "Trailer", type = ItemType.UNKNOWN))
            val model = viewModel()
            advanceUntilIdle()

            model.uiState.value.offersOutOfSync shouldBe false
        }

    @Test
    fun `each outcome reads as its own message`() =
        runTest(dispatcher) {
            releasesAvailable.value = true
            val model = viewModel()
            advanceUntilIdle()

            val expected =
                mapOf(
                    OutOfSyncOutcome.REMOVED to PlayerMessage.OutOfSyncRemoved,
                    OutOfSyncOutcome.REVERTING to PlayerMessage.OutOfSyncReverting,
                    OutOfSyncOutcome.NOTHING to PlayerMessage.OutOfSyncNothing,
                    OutOfSyncOutcome.FAILED to PlayerMessage.OutOfSyncFailed,
                )
            for ((outcome, message) in expected) {
                coEvery { releases.outOfSync(any()) } returns outcome
                model.reportOutOfSync()
                advanceUntilIdle()
                model.uiState.value.userMessage shouldBe message
                model.consumeMessage()
            }
            coVerify(exactly = 4) { releases.outOfSync(PlayerFixtures.ITEM_ID.toString()) }
        }

    @Test
    fun `a second tap while the first is in flight sends nothing`() =
        runTest(dispatcher) {
            releasesAvailable.value = true
            val answer = CompletableDeferred<OutOfSyncOutcome>()
            coEvery { releases.outOfSync(any()) } coAnswers { answer.await() }
            val model = viewModel()
            advanceUntilIdle()

            model.reportOutOfSync()
            advanceUntilIdle()
            model.reportOutOfSync()
            answer.complete(OutOfSyncOutcome.REMOVED)
            advanceUntilIdle()

            coVerify(exactly = 1) { releases.outOfSync(any()) }
        }

    @Test
    fun `a late answer about the item played before cannot make Out of sync act on it`() =
        runTest(dispatcher) {
            releasesAvailable.value = true
            val first = CompletableDeferred<AppResult<JellyfinItem>>()
            coEvery { repository.getItem(PlayerFixtures.ITEM_ID.toString()) } coAnswers { first.await() }
            coEvery { repository.getItem(NEXT.toString()) } returns
                AppResult.Success(JellyfinItem(id = NEXT.toString(), name = "Next", type = ItemType.MOVIE))
            coEvery { resolver.resolve(any()) } returns AppResult.Success(source.copy(itemId = NEXT))
            coEvery { releases.outOfSync(any()) } returns OutOfSyncOutcome.REMOVED
            val model = viewModel()
            runCurrent()

            model.loadItem(NEXT, 0L)
            advanceUntilIdle()
            // The first item's metadata answers only now, after the session moved on.
            first.complete(AppResult.Success(JellyfinItem(id = "a", name = "Arrival", type = ItemType.MOVIE)))
            advanceUntilIdle()

            model.uiState.value.title shouldBe "Next"
            model.reportOutOfSync()
            advanceUntilIdle()
            coVerify(exactly = 1) { releases.outOfSync(NEXT.toString()) }
            coVerify(exactly = 0) { releases.outOfSync(PlayerFixtures.ITEM_ID.toString()) }
        }

    @Test
    fun `the report is refused when the item offered is no longer the one playing`() =
        runTest(dispatcher) {
            releasesAvailable.value = true
            coEvery { resolver.resolve(any()) } returns AppResult.Success(source.copy(itemId = NEXT))
            val model = viewModel()
            advanceUntilIdle()

            // Offered for the route's item, but the session resolved another one.
            model.reportOutOfSync()
            advanceUntilIdle()
            coVerify(exactly = 0) { releases.outOfSync(any()) }
        }

    private companion object {
        val NEXT: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000d4")
    }
}
