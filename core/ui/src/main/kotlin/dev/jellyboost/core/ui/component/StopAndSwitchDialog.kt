package dev.jellyboost.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.jellyboost.core.ui.R

/**
 * What every way of becoming another account asks while something plays: the switcher, a saved
 * server's accounts and a sign-in over the active account. One component, so the three can never word
 * the consequence differently.
 *
 * The body names whose place is saved, and where — the outgoing account, on its own server.
 *
 * @param incomingName who the user is becoming.
 * @param playingTitle what is playing, when the player knows it.
 */
@Composable
fun StopAndSwitchDialog(
    incomingName: String,
    outgoingUserName: String,
    outgoingServerName: String,
    playingTitle: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    ConfirmDialog(
        title = stringResource(R.string.stop_and_switch_title, incomingName),
        text =
            if (playingTitle != null) {
                stringResource(R.string.stop_and_switch_body_titled, outgoingUserName, playingTitle, outgoingServerName)
            } else {
                stringResource(R.string.stop_and_switch_body, outgoingUserName, outgoingServerName)
            },
        confirmLabel = stringResource(R.string.stop_and_switch_confirm),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}
