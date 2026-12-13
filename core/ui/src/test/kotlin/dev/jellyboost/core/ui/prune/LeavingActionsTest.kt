package dev.jellyboost.core.ui.prune

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.prune.KeepForeverFlag
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.KeepForeverStates
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneChange
import dev.jellyboost.core.common.prune.PruneRepository
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LeavingActionsTest {
    private val prune = FakePruneRepository()

    private var clock = 1_000L

    private fun TestScope.actions() = LeavingActions(prune, backgroundScope) { clock }

    private val undoUntil get() = clock + LeavingActions.UNDO_WINDOW_MILLIS

    // ---- keep ----------------------------------------------------------------------------------------

    @Test
    fun `offline a keep sends nothing and says why`() =
        runTest {
            val actions = actions()

            actions.keep(NOTICE, ITEM, TITLE, online = false)
            runCurrent()

            prune.calls.shouldContainExactly(emptyList())
            actions.message.value shouldBe PruneMessage.OfflineKeep
        }

    @Test
    fun `a keep is busy while in flight, sent once however often tapped, and says the title will stay`() =
        runTest {
            val gate = CompletableDeferred<AppResult<PruneChange<Unit>>>()
            prune.keepAnswer = { gate.await() }
            val actions = actions()

            actions.keep(NOTICE, ITEM, TITLE, online = true)
            actions.keep(NOTICE, ITEM, TITLE, online = true)
            runCurrent()
            actions.busy.value.isKeeping(NOTICE) shouldBe true

            gate.complete(AppResult.Success(PruneChange(Unit, byThisCall = true)))
            runCurrent()

            prune.calls shouldContainExactly listOf("keep $NOTICE")
            actions.busy.value.isKeeping(NOTICE) shouldBe false
            actions.message.value shouldBe PruneMessage.Kept(TITLE, NOTICE, undoUntil)
        }

    @Test
    fun `a keep and a keep forever of the same title wait for each other, from either side`() =
        runTest {
            val keepGate = CompletableDeferred<AppResult<PruneChange<Unit>>>()
            prune.keepAnswer = { keepGate.await() }
            val actions = actions()

            actions.keep(NOTICE, ITEM, TITLE, online = true)
            actions.setKeepForever(ITEM, TITLE, keep = true, online = true, announce = true, noticeId = NOTICE)
            runCurrent()
            actions.busy.value.isBusy(NOTICE, ITEM) shouldBe true
            prune.calls shouldContainExactly listOf("keep $NOTICE")

            keepGate.complete(AppResult.Success(PruneChange(Unit, byThisCall = true)))
            runCurrent()
            actions.busy.value.isBusy(NOTICE, ITEM) shouldBe false

            val foreverGate = CompletableDeferred<Unit>()
            prune.foreverGate = foreverGate
            actions.setKeepForever(ITEM, TITLE, keep = true, online = true, announce = true, noticeId = NOTICE)
            actions.keep(NOTICE, ITEM, TITLE, online = true)
            runCurrent()
            actions.busy.value.isBusy(NOTICE, ITEM) shouldBe true
            foreverGate.complete(Unit)
            runCurrent()

            prune.calls shouldContainExactly listOf("keep $NOTICE", "forever $ITEM true")
            actions.busy.value.isBusy(NOTICE, ITEM) shouldBe false
        }

    @Test
    fun `a keep the server found already made offers no Undo`() =
        runTest {
            prune.keepAnswer = { AppResult.Success(PruneChange(Unit, byThisCall = false)) }
            val actions = actions()

            actions.keep(NOTICE, ITEM, TITLE, online = true)
            runCurrent()

            actions.message.value shouldBe PruneMessage.Kept(TITLE, NOTICE, undoUntilMillis = null)
        }

    @Test
    fun `keep failures are classified`() =
        runTest {
            val actions = actions()

            suspend fun outcome(error: AppError): PruneMessage? {
                prune.keepAnswer = { AppResult.Failure(error) }
                actions.keep(NOTICE, ITEM, TITLE, online = true)
                runCurrent()
                return actions.message.value.also { actions.consumeMessage() }
            }

            fun failed(retry: Boolean) = PruneMessage.KeepFailed(TITLE, NOTICE, ITEM, retry)

            outcome(AppError.Server(statusCode = 409)) shouldBe PruneMessage.NoLongerLeaving
            outcome(AppError.NotFound(id = "")) shouldBe PruneMessage.NoLongerLeaving
            outcome(AppError.Network(IOException())) shouldBe failed(retry = true)
            outcome(AppError.Server(statusCode = 503)) shouldBe failed(retry = true)
            outcome(AppError.Unauthorized()) shouldBe PruneMessage.KeepRefused
            outcome(AppError.Server(statusCode = 400)) shouldBe failed(retry = false)
        }

    @Test
    fun `undo after a keep undoes it, and its failures are told apart`() =
        runTest {
            val actions = actions()
            val kept = PruneMessage.Kept(TITLE, NOTICE, undoUntil)

            actions.onAction(kept)
            runCurrent()
            prune.calls shouldContainExactly listOf("undo $NOTICE")
            actions.message.value.shouldBeNull()

            prune.undoAnswer = { AppResult.Failure(AppError.Server(statusCode = 409)) }
            actions.onAction(kept)
            runCurrent()
            actions.message.value shouldBe PruneMessage.UndoTooLate

            prune.undoAnswer = { AppResult.Failure(AppError.Network()) }
            actions.onAction(kept)
            runCurrent()
            actions.message.value shouldBe PruneMessage.UndoFailed(TITLE, NOTICE, retry = true)

            prune.undoAnswer = { AppResult.Failure(AppError.Unauthorized()) }
            actions.onAction(kept)
            runCurrent()
            actions.message.value shouldBe PruneMessage.KeepRefused
        }

    @Test
    fun `retry sends the keep again`() =
        runTest {
            val actions = actions()

            actions.onAction(PruneMessage.KeepFailed(TITLE, NOTICE, ITEM, retry = true))
            runCurrent()

            prune.calls shouldContainExactly listOf("keep $NOTICE")
        }

    // ---- the Undo window -----------------------------------------------------------------------------

    @Test
    fun `an Undo is offered for its window only, and a message past it is stale`() {
        val kept = PruneMessage.Kept(TITLE, NOTICE, undoUntilMillis = 11_000L)

        kept.undoRemainingMillis(nowMillis = 1_000L) shouldBe 10_000L
        kept.undoRemainingMillis(nowMillis = 8_000L) shouldBe 3_000L
        kept.isExpired(nowMillis = 11_000L) shouldBe false
        kept.isExpired(nowMillis = 11_001L) shouldBe true
        PruneMessage.KeptForever(TITLE, ITEM, undoUntilMillis = 11_000L).isExpired(nowMillis = 20_000L) shouldBe true
    }

    @Test
    fun `a message without an Undo never goes stale and has no window`() {
        val already = PruneMessage.Kept(TITLE, NOTICE, undoUntilMillis = null)

        already.isExpired(nowMillis = Long.MAX_VALUE) shouldBe false
        already.undoRemainingMillis(nowMillis = 0L).shouldBeNull()
        PruneMessage.NoLongerLeaving.isExpired(nowMillis = Long.MAX_VALUE) shouldBe false
    }

    // ---- keep forever --------------------------------------------------------------------------------

    @Test
    fun `keep forever from a card says so with Undo, and Undo lets the title go`() =
        runTest {
            val actions = actions()

            actions.setKeepForever(ITEM, TITLE, keep = true, online = true, announce = true)
            runCurrent()
            val kept = PruneMessage.KeptForever(TITLE, ITEM, undoUntil)
            actions.message.value shouldBe kept

            actions.onAction(kept)
            runCurrent()

            prune.calls shouldContainExactly listOf("forever $ITEM true", "forever $ITEM false")
        }

    @Test
    fun `a keep forever the server found already made offers no Undo`() =
        runTest {
            prune.foreverByThisCall = false
            val actions = actions()

            actions.setKeepForever(ITEM, TITLE, keep = true, online = true, announce = true)
            runCurrent()

            actions.message.value shouldBe PruneMessage.KeptForever(TITLE, ITEM, undoUntilMillis = null)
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

    // ---- batch ---------------------------------------------------------------------------------------

    @Test
    fun `a batch changes only the titles it applies to and counts what failed`() =
        runTest {
            prune.states = changeable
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

    @Test
    fun `a refused batch stops at the first refusal and says the account may not`() =
        runTest {
            prune.states = changeable
            prune.foreverAnswer = { _, _ -> AppResult.Failure(AppError.Unauthorized()) }
            val actions = actions()

            actions.setKeepForeverMany(listOf("a", "b"), keep = true, online = true)
            runCurrent()

            prune.calls shouldContainExactly listOf("states 2", "forever a true")
            actions.message.value shouldBe PruneMessage.KeepRefused
        }

    @Test
    fun `a batch the account may not change, or whose read is refused, sends no change`() =
        runTest {
            val actions = actions()

            prune.states = changeable.copy(canChange = false)
            actions.setKeepForeverMany(listOf("a", "b"), keep = true, online = true)
            runCurrent()
            actions.message.value shouldBe PruneMessage.KeepRefused
            actions.consumeMessage()

            prune.statesAnswer = { AppResult.Failure(AppError.Unauthorized()) }
            actions.setKeepForeverMany(listOf("a", "b"), keep = true, online = true)
            runCurrent()
            actions.message.value shouldBe PruneMessage.KeepRefused

            prune.calls shouldContainExactly listOf("states 2", "states 2")
        }

    private companion object {
        const val NOTICE = "0000000000000000000000000000a001"
        const val ITEM = "0000000000000000000000000000b001"
        const val TITLE = "Paper Harbour"

        val changeable =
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

        fun state(
            id: String,
            keep: Boolean,
        ) = KeepForeverState(id, kept = keep, inherited = false, canChange = true, enabled = true)
    }
}

/** Answers from lambdas; [calls] records what was asked, in order. */
internal class FakePruneRepository : PruneRepository {
    val calls = mutableListOf<String>()
    var keepAnswer: suspend () -> AppResult<PruneChange<Unit>> = { AppResult.Success(PruneChange(Unit, true)) }
    var undoAnswer: suspend () -> AppResult<Unit> = { AppResult.Success(Unit) }
    var foreverAnswer: (String, Boolean) -> AppResult<KeepForeverState> = { id, keep ->
        AppResult.Success(KeepForeverState(id, kept = keep, inherited = false, canChange = true, enabled = true))
    }
    var foreverByThisCall = true
    var foreverGate: CompletableDeferred<Unit>? = null
    var states: KeepForeverStates? = null
    var statesAnswer: (() -> AppResult<KeepForeverStates?>)? = null
    var foreverState: KeepForeverState? = null
    val leavingState = MutableStateFlow<LeavingState>(LeavingState.Unknown)

    override val leaving: StateFlow<LeavingState> = leavingState

    override val keepForeverChanges: SharedFlow<KeepForeverState> = MutableSharedFlow()

    override fun refreshNotices() {
        calls += "refresh"
    }

    override fun refreshNoticesIfStale() {
        calls += "refresh if stale"
    }

    override suspend fun keep(noticeId: String): AppResult<PruneChange<Unit>> {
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
    ): AppResult<PruneChange<KeepForeverState>> {
        calls += "forever $itemId $keep"
        foreverGate?.await()
        return when (val answer = foreverAnswer(itemId, keep)) {
            is AppResult.Success -> AppResult.Success(PruneChange(answer.value, foreverByThisCall))
            is AppResult.Failure -> answer
        }
    }

    override suspend fun keepForeverStates(itemIds: Collection<String>): AppResult<KeepForeverStates?> {
        calls += "states ${itemIds.size}"
        return statesAnswer?.invoke() ?: AppResult.Success(states)
    }
}
