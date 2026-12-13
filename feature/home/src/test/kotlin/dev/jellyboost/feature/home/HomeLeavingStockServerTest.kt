package dev.jellyboost.feature.home

import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.data.JellyfinRepository
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Route area `Jellyboost/Prune` on Home, against an unmodified Jellyfin server (the repository reads
 * [LeavingState.Absent], as `PruneRepositoryStockServerTest` proves it does on a 404): no row, no message, and
 * nothing read for it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeLeavingStockServerTest {
    @Test
    fun `on a stock server home has no leaving row and asks for nothing`() =
        runTest {
            val prune =
                mockk<PruneRepository>(relaxed = true) {
                    every { leaving } returns MutableStateFlow(LeavingState.Absent)
                }
            val repository = mockk<JellyfinRepository>(relaxed = true)
            val home = HomeLeaving(prune, repository, backgroundScope).also { it.start() }
            runCurrent()

            home.row.value.cards
                .shouldBeEmpty()
            home.actions.message.value
                .shouldBeNull()
            coVerify(exactly = 0) { repository.getItem(any()) }
            coVerify(exactly = 0) { prune.keepForeverStates(any()) }
        }
}
