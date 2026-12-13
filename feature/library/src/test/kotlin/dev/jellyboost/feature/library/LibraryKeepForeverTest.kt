package dev.jellyboost.feature.library

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.prune.KeepForeverFlag
import dev.jellyboost.core.common.prune.KeepForeverOptions
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.KeepForeverStates
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneChange
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.common.selection.ItemSelection
import dev.jellyboost.core.ui.prune.PruneMessage
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryKeepForeverTest {
    private val leaving =
        MutableStateFlow<LeavingState>(
            LeavingState.Available(canKeep = true, notices = emptyList(), online = true, loaded = true),
        )
    private val prune =
        mockk<PruneRepository>(relaxed = true) {
            every { leaving } returns this@LibraryKeepForeverTest.leaving
        }
    private val selection = MutableStateFlow(ItemSelection())

    private val states =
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

    /** Past the selection's settle time; `advanceUntilIdle` does not run `backgroundScope` work, this does. */
    private fun TestScope.settle() {
        advanceTimeBy(1_000)
        runCurrent()
    }

    private fun TestScope.subject() = LibraryKeepForever(prune, selection, backgroundScope)

    @Test
    fun `each entry is offered only when it would change a selected title`() =
        runTest {
            coEvery { prune.keepForeverStates(any()) } returns AppResult.Success(states)
            val subject = subject()

            selection.value = ItemSelection(setOf("a"))
            settle()
            subject.options.value shouldBe KeepForeverOptions(keep = true, release = false)

            selection.value = ItemSelection(setOf("b", "c"))
            settle()
            subject.options.value shouldBe KeepForeverOptions(keep = false, release = true)

            selection.value = ItemSelection(setOf("c", "episode"))
            settle()
            subject.options.value shouldBe KeepForeverOptions.None
        }

    @Test
    fun `quick taps are read once they settle`() =
        runTest {
            coEvery { prune.keepForeverStates(any()) } returns AppResult.Success(states)
            subject()

            selection.value = ItemSelection(setOf("a"))
            selection.value = ItemSelection(setOf("a", "b"))
            selection.value = ItemSelection(setOf("a", "b", "c"))
            settle()

            coVerify(exactly = 1) { prune.keepForeverStates(any()) }
        }

    @Test
    fun `an account that may not change it gets neither entry`() =
        runTest {
            coEvery { prune.keepForeverStates(any()) } returns AppResult.Success(states.copy(canChange = false))
            val subject = subject()

            selection.value = ItemSelection(setOf("a", "b"))
            settle()

            subject.options.value shouldBe KeepForeverOptions.None
        }

    @Test
    fun `offline neither entry is offered and nothing is read`() =
        runTest {
            leaving.value = LeavingState.Available(canKeep = true, notices = emptyList(), online = false, loaded = true)
            val subject = subject()

            selection.value = ItemSelection(setOf("a"))
            settle()

            subject.options.value shouldBe KeepForeverOptions.None
            coVerify(exactly = 0) { prune.keepForeverStates(any()) }
        }

    @Test
    fun `running the entry changes the titles it applies to and reports the count`() =
        runTest {
            coEvery { prune.keepForeverStates(any()) } returns AppResult.Success(states)
            coEvery { prune.setKeepForever(any(), any()) } answers {
                AppResult.Success(PruneChange(KeepForeverState(firstArg(), secondArg(), false, true, true), true))
            }
            val subject = subject()

            subject.run(listOf("a", "b", "c"), keep = false)
            settle()

            coVerify(exactly = 1) { prune.setKeepForever("b", false) }
            coVerify(exactly = 0) { prune.setKeepForever("a", any()) }
            coVerify(exactly = 0) { prune.setKeepForever("c", any()) }
            subject.actions.message.value shouldBe PruneMessage.BatchDone(keep = false, changed = 1, failed = 0)
        }

    @Test
    fun `a batch refused by the server stops and says the account may not`() =
        runTest {
            val open = KeepForeverFlag(kept = false, inherited = false)
            coEvery { prune.keepForeverStates(any()) } returns
                AppResult.Success(states.copy(flags = mapOf("a" to open, "b" to open, "c" to open)))
            coEvery { prune.setKeepForever(any(), any()) } returns AppResult.Failure(AppError.Unauthorized())
            val subject = subject()

            subject.run(listOf("a", "b", "c"), keep = true)
            settle()

            coVerify(exactly = 1) { prune.setKeepForever(any(), any()) }
            subject.actions.message.value shouldBe PruneMessage.KeepRefused
        }
}
