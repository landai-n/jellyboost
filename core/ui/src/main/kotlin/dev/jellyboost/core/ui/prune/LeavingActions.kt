package dev.jellyboost.core.ui.prune

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.prune.PruneFailure
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.common.prune.PruneRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What a keep or keep-forever tap ends in, worded by `pruneMessageText`. */
sealed interface PruneMessage {
    /**
     * "{title} will stay.", with Undo until [undoUntilMillis] (on [LeavingActions]' clock); no Undo when `null`:
     * the server found the title already kept, so an Undo would revert somebody else's keep.
     */
    data class Kept(
        val title: String,
        val noticeId: String,
        val undoUntilMillis: Long?,
    ) : PruneMessage

    /** "{title} will never be removed.", with an Undo that lets it go again, on the same terms as [Kept]. */
    data class KeptForever(
        val title: String,
        val itemId: String,
        val undoUntilMillis: Long?,
    ) : PruneMessage

    /** The server's 409: the notice is gone. No Retry: retrying cannot help. */
    data object NoLongerLeaving : PruneMessage

    data class KeepFailed(
        val title: String,
        val noticeId: String,
        val itemId: String,
        val retry: Boolean,
    ) : PruneMessage

    /** The account may not keep titles (the server said no). */
    data object KeepRefused : PruneMessage

    /** [keep] `false` is a failed release. */
    data class KeepForeverFailed(
        val title: String,
        val itemId: String,
        val keep: Boolean,
        val retry: Boolean,
    ) : PruneMessage

    data class UndoFailed(
        val title: String,
        val noticeId: String,
        val retry: Boolean,
    ) : PruneMessage

    data object UndoTooLate : PruneMessage

    data object OfflineKeep : PruneMessage

    data object OfflineKeepForever : PruneMessage

    data class BatchDone(
        val keep: Boolean,
        val changed: Int,
        val failed: Int,
    ) : PruneMessage
}

/** When the Undo of [this] ran out, or `null` when it has none to run out. */
private val PruneMessage.undoUntil: Long?
    get() =
        when (this) {
            is PruneMessage.Kept -> undoUntilMillis
            is PruneMessage.KeptForever -> undoUntilMillis
            else -> null
        }

/**
 * A message whose Undo window has passed: a snackbar cut short by leaving the screen must not come back later with
 * a fresh Undo. Dropped whole, so the confirmation is not announced a second time either.
 */
fun PruneMessage.isExpired(nowMillis: Long): Boolean = undoUntil?.let { nowMillis > it } == true

/** What is left of [this] message's Undo window, or `null` when it has no Undo. */
fun PruneMessage.undoRemainingMillis(nowMillis: Long): Long? = undoUntil?.let { (it - nowMillis).coerceAtLeast(0L) }

/**
 * The changes in flight. A title is busy — both of its buttons — while either its notice is being kept or its
 * keep-forever is changing: the two cancel each other on the server.
 */
data class LeavingBusy(
    val keeping: Set<String> = emptySet(),
    val changingForever: Set<String> = emptySet(),
    private val blocked: Set<String> = emptySet(),
) {
    fun isKeeping(noticeId: String): Boolean = noticeId in keeping

    fun isChangingForever(itemId: String): Boolean = PruneRules.normalizeId(itemId) in changingForever

    /** Either change in flight for this notice or its title. */
    fun isBusy(
        noticeId: String?,
        itemId: String,
    ): Boolean = (noticeId != null && noticeId in blocked) || PruneRules.normalizeId(itemId) in blocked

    internal fun claim(
        noticeId: String?,
        itemId: String,
        keeping: Boolean,
    ): LeavingBusy {
        val item = PruneRules.normalizeId(itemId)
        return LeavingBusy(
            keeping = if (keeping && noticeId != null) this.keeping + noticeId else this.keeping,
            changingForever = if (keeping) changingForever else changingForever + item,
            blocked = blocked + listOfNotNull(noticeId, item),
        )
    }

    internal fun release(
        noticeId: String?,
        itemId: String,
    ): LeavingBusy {
        val item = PruneRules.normalizeId(itemId)
        return LeavingBusy(
            keeping = keeping - setOfNotNull(noticeId),
            changingForever = changingForever - item,
            blocked = blocked - setOfNotNull(noticeId, item),
        )
    }
}

/**
 * The keep and keep-forever taps of a screen, shared by Home, the detail page and batch selection: one change per
 * title at a time (a keep and a keep-forever of the same title included), offline taps answered with why nothing
 * happens, and every failure classified — "no longer leaving" (never retried), retryable (with Retry) or refused
 * (no Retry, and a batch stops).
 *
 * The requests themselves outlive [scope] (the repository runs them on the application's scope). The message stays
 * with the ViewModel; an Undo is offered for [UNDO_WINDOW_MILLIS] after the change, and not again after that.
 *
 * @param nowMillis a monotonic clock, for the Undo window.
 */
class LeavingActions(
    private val prune: PruneRepository,
    private val scope: CoroutineScope,
    private val nowMillis: () -> Long = ::monotonicMillis,
) {
    private val mutableBusy = MutableStateFlow(LeavingBusy())
    val busy: StateFlow<LeavingBusy> = mutableBusy.asStateFlow()

    private val mutableMessage = MutableStateFlow<PruneMessage?>(null)
    val message: StateFlow<PruneMessage?> = mutableMessage.asStateFlow()

    fun consumeMessage() {
        mutableMessage.value = null
    }

    fun now(): Long = nowMillis()

    /** For a caller that decided the outcome itself (the detail toggle's re-read failing). */
    fun report(message: PruneMessage) = say(message)

    fun keep(
        noticeId: String,
        itemId: String,
        title: String,
        online: Boolean,
    ) {
        if (!online) return say(PruneMessage.OfflineKeep)
        if (!claim(noticeId, itemId, keeping = true)) return
        scope.launch {
            val result = prune.keep(noticeId)
            mutableBusy.update { it.release(noticeId, itemId) }
            say(
                when (result) {
                    is AppResult.Success ->
                        PruneMessage.Kept(title, noticeId, undoUntil(result.value.byThisCall))

                    is AppResult.Failure ->
                        when (PruneRules.keepFailure(result.error)) {
                            PruneFailure.NO_LONGER_LEAVING -> PruneMessage.NoLongerLeaving
                            PruneFailure.RETRYABLE -> PruneMessage.KeepFailed(title, noticeId, itemId, retry = true)
                            PruneFailure.REFUSED ->
                                refusal(result.error, PruneMessage.KeepFailed(title, noticeId, itemId, retry = false))
                        }
                },
            )
        }
    }

    /**
     * @param noticeId the notice the tap came from (a card or panel line), so the keep beside it waits too.
     * @param announce whether success says so with Undo (a card); the detail toggle shows its new state instead.
     */
    @Suppress("LongParameterList")
    fun setKeepForever(
        itemId: String,
        title: String,
        keep: Boolean,
        online: Boolean,
        announce: Boolean,
        noticeId: String? = null,
    ) {
        if (!online) return say(PruneMessage.OfflineKeepForever)
        if (!claim(noticeId, itemId, keeping = false)) return
        scope.launch {
            val result = prune.setKeepForever(itemId, keep)
            mutableBusy.update { it.release(noticeId, itemId) }
            when (result) {
                is AppResult.Success -> {
                    if (announce && keep) {
                        say(PruneMessage.KeptForever(title, itemId, undoUntil(result.value.byThisCall)))
                    }
                }

                is AppResult.Failure -> {
                    val retry = PruneRules.changeFailure(result.error) == PruneFailure.RETRYABLE
                    val failed = PruneMessage.KeepForeverFailed(title, itemId, keep, retry)
                    say(if (retry) failed else refusal(result.error, failed))
                }
            }
        }
    }

    /**
     * Keeps (or lets go) every title among [itemIds] the change applies to, one after the other. A refusal (the
     * account may not change it) stops the batch at once and says so.
     */
    fun setKeepForeverMany(
        itemIds: Collection<String>,
        keep: Boolean,
        online: Boolean,
    ) {
        if (!online) return say(PruneMessage.OfflineKeepForever)
        scope.launch { say(runBatch(itemIds, keep)) }
    }

    private suspend fun runBatch(
        itemIds: Collection<String>,
        keep: Boolean,
    ): PruneMessage {
        val nothing = PruneMessage.BatchDone(keep, changed = 0, failed = itemIds.size)
        return when (val read = prune.keepForeverStates(itemIds)) {
            is AppResult.Failure -> refusal(read.error, nothing)
            is AppResult.Success -> {
                val states = read.value
                when {
                    states == null -> nothing
                    !states.canChange -> PruneMessage.KeepRefused
                    else -> changeAll(PruneRules.batchTargets(states, itemIds, keep), keep)
                }
            }
        }
    }

    /** Stops at the first refusal: the account's right, not one title's. */
    private suspend fun changeAll(
        targets: List<String>,
        keep: Boolean,
    ): PruneMessage {
        var changed = 0
        var failed = 0
        for (id in targets) {
            when (val result = prune.setKeepForever(id, keep)) {
                is AppResult.Success -> changed++
                is AppResult.Failure -> {
                    if (result.error is AppError.Unauthorized) return PruneMessage.KeepRefused
                    failed++
                }
            }
        }
        return PruneMessage.BatchDone(keep, changed, failed)
    }

    /** The snackbar button of [message]: Undo or Retry. */
    fun onAction(message: PruneMessage) {
        when (message) {
            is PruneMessage.Kept -> undo(message.title, message.noticeId)
            is PruneMessage.KeptForever ->
                setKeepForever(message.itemId, message.title, keep = false, online = true, announce = false)

            is PruneMessage.KeepFailed -> keep(message.noticeId, message.itemId, message.title, online = true)
            is PruneMessage.KeepForeverFailed ->
                setKeepForever(message.itemId, message.title, message.keep, online = true, announce = true)

            is PruneMessage.UndoFailed -> undo(message.title, message.noticeId)
            else -> Unit
        }
    }

    private fun undo(
        title: String,
        noticeId: String,
    ) {
        scope.launch {
            val result = prune.undoKeep(noticeId)
            if (result is AppResult.Failure) {
                val error = result.error
                say(
                    when {
                        error is AppError.Server && error.statusCode == HTTP_CONFLICT -> PruneMessage.UndoTooLate
                        else -> {
                            val retry = PruneRules.changeFailure(error) == PruneFailure.RETRYABLE
                            refusal(error, PruneMessage.UndoFailed(title, noticeId, retry))
                        }
                    },
                )
            }
        }
    }

    private fun undoUntil(byThisCall: Boolean): Long? = if (byThisCall) nowMillis() + UNDO_WINDOW_MILLIS else null

    private fun claim(
        noticeId: String?,
        itemId: String,
        keeping: Boolean,
    ): Boolean {
        var claimed = false
        mutableBusy.update { current ->
            claimed = !current.isBusy(noticeId, itemId)
            if (claimed) current.claim(noticeId, itemId, keeping) else current
        }
        return claimed
    }

    private fun say(message: PruneMessage) {
        mutableMessage.value = message
    }

    /** A 401/403 is the account's right, not this title: said as such. */
    private fun refusal(
        error: AppError,
        otherwise: PruneMessage,
    ): PruneMessage = if (error is AppError.Unauthorized) PruneMessage.KeepRefused else otherwise

    companion object {
        /** How long an Undo is offered: the snackbar's own time, not the server's (a day). */
        const val UNDO_WINDOW_MILLIS = 10_000L

        private const val HTTP_CONFLICT = 409
        private const val NANOS_PER_MILLI = 1_000_000L

        private fun monotonicMillis(): Long = System.nanoTime() / NANOS_PER_MILLI
    }
}
