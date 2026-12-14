package dev.jellyboost.player.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.jellyboost.core.ui.component.ConfirmDialog
import dev.jellyboost.player.R

/** Asks before the server takes back the subtitles or dub it added: the title will not get that one again. */
@Composable
internal fun OutOfSyncDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    ConfirmDialog(
        title = stringResource(R.string.player_out_of_sync),
        text = stringResource(R.string.player_out_of_sync_text),
        confirmLabel = stringResource(R.string.player_out_of_sync_confirm),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}
