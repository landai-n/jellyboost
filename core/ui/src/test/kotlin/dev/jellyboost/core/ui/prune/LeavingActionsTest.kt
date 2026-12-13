package dev.jellyboost.core.ui.prune

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.prune.KeepForeverFlag
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.KeepForeverStates
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneRepository
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LeavingActionsTest {
    private val prune = FakePruneRepository()

    private fun TestScope.actions() = LeavingActions(prune, backgroundScope)

    // ---- keep ----------------------------------------------------------------------------------------

    @Test
    fun `offline a keep sends nothing and says why`() =
        runTest {
            val actions = actions()

            actions.keep(NOTICE, TITLE, online = false)
            runCurrent()

            prune.calls.shouldContainExactly(emptyList())
            actions.message.value shouldBe PruneMessage.OfflineKeep
        }

    @Test
    fun `a keep is busy while in flight, sent once however often tapped, and says the title will stay`() =
        runTest {
            val gate = CompletableDeferred<AppResult<Unit>>()
            prune.keepAnswer = { gate.await() }
            val actions = actions()

            actions.keep(NOTICE, TITLE, online = true)
            actions.keep(NOTICE, TITLE, online = true)
            runCurrent()
            actions.busy.value.isKeeping(NOTICE) shouldBe true

            gate.complete(AppResult.Success(Unit))
            runCurrent()

            prune.calls shouldContainExactly listOf("keep $NOTICE")
            actions.busy.value.isKeeping(NOTICE) shouldBe false
            actions.message.value shouldBe PruneMessage.Kept(TITLE, NOTICE)
        }

    @Test
    fun `keep failures are classified`() =
        runTest {
            val actions = actions()

            suspend fun outcome(error: AppError): PruneMessage? {
                prune.keepAnswer = { AppResult.Failure(error) }
                actions.keep(NOTICE, TITLE, online = true)
                runCurrent()
                return actions.message.value.also { actions.consumeMessage() }
            }

            outcome(AppError.Server(statusCode = 409)) shouldBe PruneMessage.NoLongerLeaving
            outcome(AppError.NotFound(id = "")) shouldBe PruneMessage.NoLongerLeaving
            outcome(AppError.Network(IOException())) shouldBe PruneMessage.KeepFailed(TITLE, NOTICE, retry = true)
            outcome(AppError.Server(statusCode = 503)) shouldBe PruneMessage.KeepFailed(TITLE, NOTICE, retry = true)
            outcome(AppError.Unauthorized()) shouldBe PruneMessage.KeepRefused
            outcome(AppError.Server(statusCode = 400)) shouldBe PruneMessage.KeepFailed(TITLE, NOTICE, retry = false)
        }

    @Test
    fun `undo after a keep undoes it, and its failures are told apart`() =
        runTest {
            val actions = actions()

            actions.onAction(PruneMessage.Kept(TITLE, NOTICE))
            runCurrent()
            prune.calls shouldContainExactly listOf("undo $NOTICE")
            actions.message.value.shouldBeNull()

            prune.undoAnswer = { AppResult.Failure(AppError.Server(statusCode = 409)) }
            actions.onAction(PruneMessage.Kept(TITLE, NOTICE))
            runCurrent()
            actions.message.value shouldBe PruneMessage.UndoTooLate

            prune.undoAnswer = { AppResult.Failure(AppError.Network()) }
            actions.onAction(PruneMessage.Kept(TITLE, NOTICE))
            runCurrent()
            actions.message.value shouldBe PruneMessage.UndoFailed(TITLE, NOTICE, retry = true)
        }

    @Test
    fun `retry sends the keep again`() =
        runTest {
            val actions = actions()

            actions.onAction(PruneMessage.KeepFailed(TITLE, NOTICE, retry = true))
            runCurrent()

            prune.calls shouldContainExactly listOf("keep $NOTICE")
        }

    // ---- keep forever --------------------------------------------------------------------------------

    @Test
    fun `keep forever from a card says so with Undo, and Undo lets the title go`() =
        runTest {
            val actions = actions()
            val changes = mutableListOf<KeepForeverState>()
            backgroundScope.launch { actions.foreverChanges.collect { changes += it } }

            actions.setKeepForever(ITEM, TITLE, keep = true, online = true, announce = true)
            runCurrent()
            actions.message.value shouldBe PruneMessage.KeptForever(TITLE, ITEM)

            actions.onAction(PruneMessage.KeptForever(TITLE, ITEM))
            runCurrent()

            prune.calls shouldContainExactly listOf("forever $ITEM true", "forever $ITEM false")
            changes.map { it.kept } shouldContainExactly listOf(true, false)
        }

    @Test
    fun `the detail toggle changes quietly, and offline says why`() =
        runTest {
            val actions = actions()

            actions.setKeepForever(ITEM, TITLE, keep = true, online = true, announce = false)
            runCurrent()
            actions.message.value.shouldBeNull()

            actions.setKeepForever(ITEM, TITLE, keep = true, online = false, announce = false)
            actions.message.value shouldBe PruneMessage.OfflineKeepForever
            prune.calls shouldContainExactly listOf("forever $ITEM true")
        }

    @Test
    fun `keep-forever failures offer Retry only when it can help`() =
        runTest {
            val actions = actions()

            prune.foreverAnswer = { _, _ -> AppResult.Failure(AppError.Network()) }
            actions.setKeepForever(ITEM, TITLE, keep = false, online = true, announce = false)
            runCurrent()
            actions.message.value shouldBe PruneMessage.KeepForeverFailed(TITLE, ITEM, keep = false, retry = true)

            prune.foreverAnswer = { _, _ -> AppResult.Failure(AppError.Server(statusCode = 409)) }
            actions.setKeepForever(ITEM, TITLE, keep = true, online = true, announce = false)
            runCurrent()
            actions.message.value shouldBe PruneMessage.KeepForeverFailed(TITLE, ITEM, keep = true, retry = false)

            prune.foreverAnswer = { _, _ -> AppResult.Failure(AppError.Unauthorized()) }
            actions.setKeepForever(ITEM, TITLE, keep = true, online = true, announce = false)
            runCurrent()
            actions.message.value shouldBe PruneMessage.KeepRefused
        }

    @Test
    fun `a batch changes only the titles it applies to and counts what failed`() =
        runTest {
            prune.states =
                KeepForeverStates(
                    canChange = true,
                    enabled = true,
                    flags =
                        mapOf(
                            "a" to KeepForeverFlag(kept = false, inherited = false),
                            "b" to KeepForeverFlag(kept = false, inherited = false),
                            "c" to KeepForeverFlag(kept = true, inherited = false),
                            "d" to KeepForeverFlag(kept = true, inherited = true),
                        ),
                )
            prune.foreverAnswer = { id, keep ->
                if (id == "b") AppResult.Failure(AppError.Network()) else AppResult.Success(state(id, keep))
            }
            val actions = actions()

            actions.setKeepForeverMany(listOf("a", "b", "c", "d", "e"), keep = true, online = true)
            runCurrent()

            prune.calls shouldContainExactlyInAnyOrder listOf("states 5", "forever a true", "forever b true")
            actions.message.value shouldBe PruneMessage.BatchDone(keep = true, changed = 1, failed = 1)
        }

    @Test
    fun `a batch whose states cannot be read changes nothing`() =
        runTest {
            prune.states = null
            val actions = actions()

            actions.setKeepForeverMany(listOf("a", "b"), keep = false, online = true)
            runCurrent()

            actions.message.value shouldBe PruneMessage.BatchDone(keep = false, changed = 0, failed = 2)
        }

    private companion object {
        const val NOTICE = "0000000000000000000000000000a001"
        const val ITEM = "0000000000000000000000000000b001"
        const val TITLE = "Paper Harbour"

        fun state(
            id: String,
            keep: Boolean,
        ) = KeepForeverState(id, kept = keep, inherited = false, canChange = true, enabled = true)
    }
}

/** Answers from lambdas; [calls] records what was asked, in order. */
internal class FakePruneRepository : PruneRepository {
    val calls = mutableListOf<String>()
    var keepAnswer: suspend () -> AppResult<Unit> = { AppResult.Success(Unit) }
    var undoAnswer: suspend () -> AppResult<Unit> = { AppResult.Success(Unit) }
    var foreverAnswer: (String, Boolean) -> AppResult<KeepForeverState> = { id, keep ->
        AppResult.Success(KeepForeverState(id, kept = keep, inherited = false, canChange = true, enabled = true))
    }
    var states: KeepForeverStates? = null
    var foreverState: KeepForeverState? = null
    val leavingState = MutableStateFlow<LeavingState>(LeavingState.Unknown)

    override val leaving: StateFlow<LeavingState> = leavingState

    override fun refreshNotices() {
        calls += "refresh"
    }

    override suspend fun keep(noticeId: String): AppResult<Unit> {
        calls += "keep $noticeId"
        return keepAnswer()
    }

    override suspend fun undoKeep(noticeId: String): AppResult<Unit> {
        calls += "undo $noticeId"
        return undoAnswer()
    }

    override suspend fun keepForeverState(itemId: String): AppResult<KeepForeverState?> {
        calls += "state $itemId"
        return AppResult.Success(foreverState)
    }

    override suspend fun setKeepForever(
        itemId: String,
        keep: Boolean,
    ): AppResult<KeepForeverState> {
        calls += "forever $itemId $keep"
        return foreverAnswer(itemId, keep)
    }

    override suspend fun keepForeverStates(itemIds: Collection<String>): AppResult<KeepForeverStates?> {
        calls += "states ${itemIds.size}"
        return AppResult.Success(states)
    }
}
