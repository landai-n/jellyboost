package dev.jellyboost.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.jellyboost.core.network.model.SavedAccount
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.core.ui.component.AccountChip
import dev.jellyboost.core.ui.component.AccountChipState
import dev.jellyboost.core.ui.component.ConfirmDialog
import dev.jellyboost.core.ui.component.ErrorBanner
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.JellyfinTypeExtras
import java.util.UUID

private val SheetTabletWidth = 480.dp
private val SheetModalMinWidth = 840.dp

/**
 * Surface 3: every saved account on this device, grouped by server, the current one marked. A bottom
 * sheet on a phone, a centred 480dp modal on a tablet (canvas: account-switcher-sheet).
 */
@Composable
fun AccountSwitcherHost(
    state: AccountSwitcherUiState,
    onDismiss: () -> Unit,
    onAccountClick: (SavedServer, SavedAccount) -> Unit,
    onSignInAgain: () -> Unit,
    onAddServer: () -> Unit,
    onConfirmStop: () -> Unit,
    onDismissStop: () -> Unit,
) {
    BoxWithConstraints {
        if (maxWidth >= SheetModalMinWidth) {
            Dialog(onDismissRequest = onDismiss) {
                Surface(
                    shape = RoundedCornerShape(Dimens.CardCornerRadius),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.widthIn(max = SheetTabletWidth),
                ) {
                    SwitcherBody(state, onAccountClick, onSignInAgain, onAddServer)
                }
            }
        } else {
            SwitcherSheet(onDismiss = onDismiss) {
                SwitcherBody(state, onAccountClick, onSignInAgain, onAddServer)
            }
        }
    }

    state.pending?.let { pending ->
        StopAndSwitchDialog(pending = pending, onConfirm = onConfirmStop, onDismiss = onDismissStop)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwitcherSheet(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        content()
    }
}

@Composable
internal fun SwitcherBody(
    state: AccountSwitcherUiState,
    onAccountClick: (SavedServer, SavedAccount) -> Unit,
    onSignInAgain: () -> Unit,
    onAddServer: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(Dimens.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
    ) {
        Text(
            text = stringResource(R.string.switcher_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )
        state.refused?.let { refused ->
            ErrorBanner(
                message = stringResource(R.string.switcher_refused, refused.serverName, refused.userName),
                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (state.failed) {
            ErrorBanner(
                message = stringResource(R.string.switcher_failed),
                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        state.servers.forEach { server ->
            Text(
                text = server.name.uppercase(LocalConfiguration.current.locales[0]),
                style = JellyfinTypeExtras.Eyebrow,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
            )
            server.accounts.forEach { account ->
                SwitcherAccountChip(
                    server = server,
                    account = account,
                    switchingTo = state.switchingTo,
                    refused = state.refused?.userId == account.userId,
                    onClick = onAccountClick,
                    onSignInAgain = onSignInAgain,
                )
            }
        }
        AddServerRow(onClick = onAddServer, enabled = state.switchingTo == null)
        Text(
            text = stringResource(R.string.switcher_footer),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SwitcherAccountChip(
    server: SavedServer,
    account: SavedAccount,
    switchingTo: UUID?,
    refused: Boolean,
    onClick: (SavedServer, SavedAccount) -> Unit,
    onSignInAgain: () -> Unit,
) {
    val chipState =
        when {
            switchingTo == account.userId -> AccountChipState.SWITCHING
            refused || (!account.canSwitchDirectly && !account.isActive) -> AccountChipState.NEEDS_SIGN_IN
            else -> AccountChipState.READY
        }
    AccountChip(
        name = account.name,
        avatarUrl = server.avatarUrlOf(account),
        state = chipState,
        detail =
            stringResource(if (account.isActive) R.string.switcher_current else R.string.switcher_ready),
        enabled = switchingTo == null || switchingTo == account.userId,
        onClick = { if (refused) onSignInAgain() else onClick(server, account) },
        trailing =
            when {
                account.isActive -> ({ CurrentPill() })
                refused -> ({ SignInPill() })
                else -> null
            },
    )
}

@Composable
private fun CurrentPill() {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.onSurface) {
        Text(
            text = stringResource(R.string.switcher_current_pill),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.padding(horizontal = Dimens.SpaceMedium, vertical = Dimens.SpaceExtraSmall),
        )
    }
}

@Composable
private fun SignInPill() {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primary) {
        Text(
            text = stringResource(R.string.switcher_sign_in),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.padding(horizontal = Dimens.SpaceMedium, vertical = Dimens.SpaceExtraSmall),
        )
    }
}

@Composable
private fun AddServerRow(
    onClick: () -> Unit,
    enabled: Boolean,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(vertical = Dimens.SpaceSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
    ) {
        Icon(imageVector = Icons.Filled.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(
            text = stringResource(R.string.switcher_add_server),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** Surface 5's confirm-and-stop: the stop report saves the outgoing account's place before the switch. */
@Composable
private fun StopAndSwitchDialog(
    pending: PendingSwitch,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = pending.nowPlaying.title
    ConfirmDialog(
        title = stringResource(R.string.switcher_stop_title, pending.userName),
        text =
            if (title != null) {
                stringResource(
                    R.string.switcher_stop_body_titled,
                    pending.outgoingUserName,
                    title,
                    pending.outgoingServerName,
                )
            } else {
                stringResource(R.string.switcher_stop_body, pending.outgoingUserName, pending.outgoingServerName)
            },
        confirmLabel = stringResource(R.string.switcher_stop_confirm),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}
