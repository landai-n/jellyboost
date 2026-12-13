package dev.jellyboost.feature.library

import dev.jellyboost.core.common.prune.KeepForeverOptions
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.common.selection.ItemSelection
import io.kotest.matchers.shouldBe
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Route area `Jellyboost/Prune` in the library's selection bar, against an unmodified Jellyfin server (the
 * repository reads [LeavingState.Absent]): the menu has no keep-forever entry and nothing is read for one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryKeepForeverStockServerTest {
    @Test
    fun `on a stock server the selection menu offers no keep-forever entry`() =
        runTest {
            val prune =
                mockk<PruneRepository>(relaxed = true) {
                    every { leaving } returns MutableStateFlow(LeavingState.Absent)
                }
            val selection = MutableStateFlow(ItemSelection(setOf("a", "b")))
            val subject = LibraryKeepForever(prune, selection, backgroundScope)
            // Past the selection's settle time; background work runs only on runCurrent.
            advanceTimeBy(1_000)
            runCurrent()

            subject.options.value shouldBe KeepForeverOptions.None
            coVerify(exactly = 0) { prune.keepForeverStates(any()) }
            coVerify(exactly = 0) { prune.setKeepForever(any(), any()) }
        }
}
