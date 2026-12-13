package dev.jellyboost.core.ui.prune

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.PruneFailure
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.common.prune.PruneRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What a keep or keep-forever tap ends in, worded by `pruneMessageText`. */
sealed interface PruneMessage {
    /** "{title} will stay." with Undo. */
    data class Kept(
        val title: String,
        val noticeId: String,
    ) : PruneMessage

    /** "{title} will never be removed." with Undo, which lets it go again. */
    data class KeptForever(
        val title: String,
        val itemId: String,
    ) : PruneMessage

    /** The server's 409: the notice is gone. No Retry: retrying cannot help. */
    data object NoLongerLeaving : PruneMessage

    data class KeepFailed(
        val title: String,
        val noticeId: String,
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

/** The changes in flight: notices being kept, and titles (normalized ids) whose keep-forever is changing. */
data class LeavingBusy(
    val keeping: Set<String> = emptySet(),
    val changingForever: Set<String> = emptySet(),
) {
    fun isKeeping(noticeId: String): Boolean = noticeId in keeping

    fun isChangingForever(itemId: String): Boolean = PruneRules.normalizeId(itemId) in changingForever
}

/**
 * The keep and keep-forever taps of a screen, shared by Home, the detail page and batch selection: one change per
 * title at a time, offline taps answered with why nothing happens, and every failure classified — "no longer
 * leaving" (never retried), retryable (with Retry) or refused (no Retry).
 *
 * The requests themselves outlive [scope] (the repository runs them on the application's scope); only the
 * message is lost when the screen goes away first.
 */
class LeavingActions(
    private val prune: PruneRepository,
    private val scope: CoroutineScope,
) {
    private val mutableBusy = MutableStateFlow(LeavingBusy())
    val busy: StateFlow<LeavingBusy> = mutableBusy.asStateFlow()

    private val mutableMessage = MutableStateFlow<PruneMessage?>(null)
    val message: StateFlow<PruneMessage?> = mutableMessage.asStateFlow()

    private val mutableForeverChanges =
        MutableSharedFlow<KeepForeverState>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Every keep-forever state a change here was answered with. */
    val foreverChanges: SharedFlow<KeepForeverState> = mutableForeverChanges.asSharedFlow()

    fun consumeMessage() {
        mutableMessage.value = null
    }

    fun keep(
        noticeId: String,
        title: String,
        online: Boolean,
    ) {
        if (!online) return say(PruneMessage.OfflineKeep)
        if (!claim(keeping = noticeId)) return
        scope.launch {
            val result = prune.keep(noticeId)
            mutableBusy.update { it.copy(keeping = it.keeping - noticeId) }
            say(
                when (result) {
                    is AppResult.Success -> PruneMessage.Kept(title, noticeId)
                    is AppResult.Failure ->
                        when (PruneRules.keepFailure(result.error)) {
                            PruneFailure.NO_LONGER_LEAVING -> PruneMessage.NoLongerLeaving
                            PruneFailure.RETRYABLE -> PruneMessage.KeepFailed(title, noticeId, retry = true)
                            PruneFailure.REFUSED ->
                                refusal(
                                    result.error,
                                    PruneMessage.KeepFailed(title, noticeId, false),
                                )
                        }
                },
            )
        }
    }

    /**
     * @param announce whether success says so with Undo (a card); the detail toggle shows its new state instead.
     */
    fun setKeepForever(
        itemId: String,
        title: String,
        keep: Boolean,
        online: Boolean,
        announce: Boolean,
    ) {
        if (!online) return say(PruneMessage.OfflineKeepForever)
        val key = PruneRules.normalizeId(itemId)
        if (!claim(forever = key)) return
        scope.launch {
            val result = prune.setKeepForever(itemId, keep)
            mutableBusy.update { it.copy(changingForever = it.changingForever - key) }
            when (result) {
                is AppResult.Success -> {
                    mutableForeverChanges.tryEmit(result.value)
                    if (announce && keep) say(PruneMessage.KeptForever(title, itemId))
                }

                is AppResult.Failure -> {
                    val retry = PruneRules.changeFailure(result.error) == PruneFailure.RETRYABLE
                    val failed = PruneMessage.KeepForeverFailed(title, itemId, keep, retry)
                    say(if (retry) failed else refusal(result.error, failed))
                }
            }
        }
    }

    /** Keeps (or lets go) every title among [itemIds] the change applies to, one after the other. */
    fun setKeepForeverMany(
        itemIds: Collection<String>,
        keep: Boolean,
        online: Boolean,
    ) {
        if (!online) return say(PruneMessage.OfflineKeepForever)
        scope.launch {
            val states = (prune.keepForeverStates(itemIds) as? AppResult.Success)?.value
            if (states == null) {
                say(PruneMessage.BatchDone(keep, changed = 0, failed = itemIds.size))
                return@launch
            }
            var changed = 0
            var failed = 0
            for (id in PruneRules.batchTargets(states, itemIds, keep)) {
                when (val result = prune.setKeepForever(id, keep)) {
                    is AppResult.Success -> {
                        changed++
                        mutableForeverChanges.tryEmit(result.value)
                    }

                    is AppResult.Failure -> failed++
                }
            }
            say(PruneMessage.BatchDone(keep, changed, failed))
        }
    }

    /** The snackbar button of [message]: Undo or Retry. */
    fun onAction(message: PruneMessage) {
        when (message) {
            is PruneMessage.Kept -> undo(message.title, message.noticeId)
            is PruneMessage.KeptForever ->
                setKeepForever(message.itemId, message.title, keep = false, online = true, announce = false)

            is PruneMessage.KeepFailed -> keep(message.noticeId, message.title, online = true)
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
                        else ->
                            PruneMessage.UndoFailed(
                                title,
                                noticeId,
                                retry = PruneRules.changeFailure(error) == PruneFailure.RETRYABLE,
                            )
                    },
                )
            }
        }
    }

    private fun claim(
        keeping: String? = null,
        forever: String? = null,
    ): Boolean {
        var claimed = false
        mutableBusy.update { current ->
            claimed =
                (keeping == null || keeping !in current.keeping) &&
                (forever == null || forever !in current.changingForever)
            if (!claimed) {
                current
            } else {
                LeavingBusy(
                    keeping = keeping?.let { current.keeping + it } ?: current.keeping,
                    changingForever = forever?.let { current.changingForever + it } ?: current.changingForever,
                )
            }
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

    private companion object {
        const val HTTP_CONFLICT = 409
    }
}
