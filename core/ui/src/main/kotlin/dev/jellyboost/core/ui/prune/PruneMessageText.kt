package dev.jellyboost.core.ui.prune

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.jellyboost.core.ui.R
import dev.jellyboost.core.ui.component.SnackbarButton

@Composable
fun pruneMessageText(message: PruneMessage): String =
    when (message) {
        is PruneMessage.Kept -> stringResource(R.string.prune_kept, message.title)
        is PruneMessage.KeptForever -> stringResource(R.string.prune_kept_forever_done, message.title)
        PruneMessage.NoLongerLeaving -> stringResource(R.string.prune_no_longer_leaving)
        is PruneMessage.KeepFailed -> stringResource(R.string.prune_keep_failed)
        PruneMessage.KeepRefused -> stringResource(R.string.prune_keep_refused)
        is PruneMessage.KeepForeverFailed ->
            stringResource(if (message.keep) R.string.prune_keep_forever_failed else R.string.prune_release_failed)

        is PruneMessage.UndoFailed -> stringResource(R.string.prune_undo_failed)
        PruneMessage.UndoTooLate -> stringResource(R.string.prune_undo_too_late)
        PruneMessage.OfflineKeep -> stringResource(R.string.prune_offline_keep)
        PruneMessage.OfflineKeepForever -> stringResource(R.string.prune_offline_keep_forever)
        is PruneMessage.BatchDone -> batchText(message)
    }

/** Undo after a keep (only for what is left of its window), Retry only where retrying can help, nothing otherwise. */
@Composable
fun pruneMessageButton(
    message: PruneMessage,
    onAction: (PruneMessage) -> Unit,
    nowMillis: Long,
): SnackbarButton? {
    val undoLeft = message.undoRemainingMillis(nowMillis)
    if (undoLeft != null) {
        return SnackbarButton(
            label = stringResource(R.string.prune_action_undo),
            onAction = { onAction(message) },
            durationMillis = undoLeft,
        )
    }
    val label =
        when {
            message is PruneMessage.KeepFailed && message.retry -> stringResource(R.string.state_retry)
            message is PruneMessage.KeepForeverFailed && message.retry -> stringResource(R.string.state_retry)
            message is PruneMessage.UndoFailed && message.retry -> stringResource(R.string.state_retry)
            else -> null
        }
    return label?.let { SnackbarButton(label = it, onAction = { onAction(message) }) }
}

@Composable
private fun batchText(message: PruneMessage.BatchDone): String {
    val done =
        if (message.keep) {
            pluralStringResource(R.plurals.prune_batch_kept_forever, message.changed, message.changed)
        } else {
            pluralStringResource(R.plurals.prune_batch_released, message.changed, message.changed)
        }
    if (message.failed == 0) return done
    val failed = pluralStringResource(R.plurals.prune_batch_failed, message.failed, message.failed)
    return if (message.changed == 0) failed else "$done $failed"
}
