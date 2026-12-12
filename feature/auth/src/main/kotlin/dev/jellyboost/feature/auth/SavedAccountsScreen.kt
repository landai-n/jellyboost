package dev.jellyboost.feature.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.jellyboost.core.network.model.SavedAccount
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.core.ui.component.AccountChip
import dev.jellyboost.core.ui.component.AccountChipState
import dev.jellyboost.core.ui.component.ErrorBanner
import dev.jellyboost.core.ui.component.GhostPillButton
import dev.jellyboost.core.ui.component.StopAndSwitchDialog
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.JellyfinTypeExtras
import java.util.UUID

/**
 * Surface 2 of the multi-server canvas: one saved server and the accounts that signed in to it on this
 * device. A chip with a held token switches straight to it; one without lands on sign-in for that
 * username; a long-press asks to remove it.
 */
@Composable
fun SavedAccountsScreen(
    onSwitched: () -> Unit,
    onSignIn: (serverId: String, userName: String?) -> Unit,
    onUseDifferentServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: SavedAccountsViewModel = hiltViewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    OnNavigationEvent(viewModel.navigationEvents) { event ->
        when (event) {
            SavedAccountsEvent.Switched -> onSwitched()
            is SavedAccountsEvent.SignIn -> onSignIn(event.serverId, event.userName)
            SavedAccountsEvent.ServerGone -> onUseDifferentServer()
        }
    }

    SavedAccountsContent(
        state = state,
        actions =
            remember(viewModel) {
                SavedAccountsActions(
                    onAccountClick = viewModel::onAccountClick,
                    onAccountLongPress = viewModel::onAccountLongPress,
                    onCancelRemoval = viewModel::cancelRemoval,
                    onSomeoneElse = viewModel::signInAsSomeoneElse,
                )
            },
        onUseDifferentServer = onUseDifferentServer,
        modifier = modifier,
    )

    state.pendingStop?.let { pending ->
        StopAndSwitchDialog(
            incomingName = pending.account.name,
            outgoingUserName = pending.outgoingUserName,
            outgoingServerName = pending.outgoingServerName,
            playingTitle = pending.playingTitle,
            onConfirm = viewModel::confirmStop,
            onDismiss = viewModel::dismissStop,
        )
    }
}

/** The screen's callbacks, built once so the chips can skip recomposition. */
internal class SavedAccountsActions(
    val onAccountClick: (SavedAccount) -> Unit,
    val onAccountLongPress: (SavedAccount) -> Unit,
    val onCancelRemoval: () -> Unit,
    val onSomeoneElse: () -> Unit,
)

@Composable
internal fun SavedAccountsContent(
    state: SavedAccountsUiState,
    actions: SavedAccountsActions,
    onUseDifferentServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AuthScreenScaffold(
        header = { compact -> SavedServerHeader(server = state.server, compact = compact) },
        modifier = modifier,
    ) {
        Text(
            text = stringResource(R.string.saved_accounts_caption).uppercase(LocalConfiguration.current.locales[0]),
            style = JellyfinTypeExtras.Eyebrow,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        if (state.failed) {
            ErrorBanner(
                message = stringResource(R.string.saved_accounts_switch_failed),
                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        val server = state.server
        server?.accounts?.forEach { account ->
            AccountChip(
                name = account.name,
                avatarUrl = server.avatarUrlOf(account),
                state = chipState(account, state.switchingTo, state.confirmingRemoval),
                detail = accountDetail(account, state.nowMillis),
                enabled = state.switchingTo == null || state.switchingTo == account.userId,
                onClick = { actions.onAccountClick(account) },
                onLongPress = { actions.onAccountLongPress(account) },
                // The accessibility action asks, as the long-press does; the confirming tap removes.
                onRemove = if (account.isActive) null else ({ actions.onAccountLongPress(account) }),
            )
        }
        if (state.confirmingRemoval != null) {
            TextButton(onClick = actions.onCancelRemoval, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.saved_accounts_keep))
            }
        }
        OrDivider()
        GhostPillButton(
            text = stringResource(R.string.saved_accounts_someone_else),
            onClick = actions.onSomeoneElse,
            enabled = state.switchingTo == null,
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(
            onClick = onUseDifferentServer,
            enabled = state.switchingTo == null,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) {
            Text(stringResource(R.string.saved_accounts_different_server))
        }
    }
}

internal fun chipState(
    account: SavedAccount,
    switchingTo: UUID?,
    confirmingRemoval: UUID?,
): AccountChipState =
    when {
        switchingTo == account.userId -> AccountChipState.SWITCHING
        confirmingRemoval == account.userId -> AccountChipState.CONFIRM_REMOVE
        !account.canSwitchDirectly && !account.isActive -> AccountChipState.NEEDS_SIGN_IN
        else -> AccountChipState.READY
    }

@Composable
internal fun accountDetail(
    account: SavedAccount,
    nowMillis: Long,
): String {
    val lastUsed = account.lastUsedAt
    return when {
        account.isActive -> stringResource(R.string.saved_accounts_current)
        lastUsed == null -> stringResource(R.string.saved_accounts_never_used)
        else -> stringResource(R.string.saved_accounts_last_used, relativeDay(lastUsed, nowMillis))
    }
}

@Composable
private fun SavedServerHeader(
    server: SavedServer?,
    compact: Boolean,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (compact) Alignment.Start else Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
    ) {
        JellyboostLogo(size = InlineLogoSize, contentDescription = null)
        Text(
            text = server?.name.orEmpty(),
            style = AuthHeadingStyle,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() },
        )
        val line =
            listOfNotNull(
                server?.address,
                server?.version?.let { stringResource(R.string.saved_accounts_version, it) },
            ).joinToString(" · ")
        if (line.isNotEmpty()) {
            Text(
                text = line,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun OrDivider() {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = Dimens.SpaceSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
    ) {
        HorizontalDivider(modifier = Modifier.weight(1f))
        Text(
            text = stringResource(R.string.saved_accounts_or),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(modifier = Modifier.weight(1f))
    }
}
