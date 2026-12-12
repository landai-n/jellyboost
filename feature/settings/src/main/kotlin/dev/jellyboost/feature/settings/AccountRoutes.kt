package dev.jellyboost.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.SwitchAccount
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.jellyboost.core.ui.component.AccountAvatar
import dev.jellyboost.core.ui.theme.Dimens
import kotlinx.coroutines.flow.Flow

/**
 * Where the Account page's switching rows lead. A composition local rather than one more parameter on
 * every page body: only the Account page reads it, and the default does nothing — which is what the
 * instrumented page sweeps, rendering bodies without a NavHost, get.
 */
internal data class AccountRoutes(
    val onOpenSwitcher: () -> Unit = {},
    val onManageServers: () -> Unit = {},
)

internal val LocalAccountRoutes = staticCompositionLocalOf { AccountRoutes() }

/**
 * What the screens hosting the Account page hand in: where a switch, a sign-in and "Add another server"
 * go. All default to nothing so a host that cannot switch (a test) need not say so.
 */
data class AccountNavigation(
    val onSwitched: () -> Unit = {},
    val onSignIn: (serverId: String, userName: String?) -> Unit = { _, _ -> },
    val onManageServers: () -> Unit = {},
)

/**
 * Provides [LocalAccountRoutes] to [content] and hosts the switcher it opens. The open flag is saveable,
 * so a rotation keeps the sheet up; the switch it runs lives in the view model, outside it.
 */
@Composable
internal fun AccountSwitcherScope(
    navigation: AccountNavigation,
    content: @Composable () -> Unit,
) {
    var switcherOpen by rememberSaveable { mutableStateOf(false) }
    val routes =
        remember(navigation) {
            AccountRoutes(onOpenSwitcher = { switcherOpen = true }, onManageServers = navigation.onManageServers)
        }
    CompositionLocalProvider(LocalAccountRoutes provides routes) { content() }

    if (switcherOpen) {
        val viewModel: AccountSwitcherViewModel = hiltViewModel()
        val state by viewModel.uiState.collectAsStateWithLifecycle()
        OnSwitcherEvent(viewModel.navigationEvents) { event ->
            viewModel.onSheetClosed()
            switcherOpen = false
            when (event) {
                AccountSwitcherEvent.Switched -> navigation.onSwitched()
                AccountSwitcherEvent.AddServer -> navigation.onManageServers()
                AccountSwitcherEvent.Closed -> Unit
                is AccountSwitcherEvent.SignIn -> navigation.onSignIn(event.serverId, event.userName)
            }
        }
        AccountSwitcherHost(
            state = state,
            // A running switch cannot be abandoned half-way; the sheet stays until it answers.
            onDismiss = {
                if (state.switchingTo == null) {
                    viewModel.onSheetClosed()
                    switcherOpen = false
                }
            },
            onAccountClick = viewModel::onAccountClick,
            onSignInAgain = viewModel::signInAgain,
            onAddServer = viewModel::addServer,
            onConfirmStop = viewModel::confirmPending,
            onDismissStop = viewModel::dismissPending,
        )
    }
}

@Composable
private fun <T> OnSwitcherEvent(
    flow: Flow<T>,
    onEvent: (T) -> Unit,
) {
    val current by rememberUpdatedState(onEvent)
    LaunchedEffect(flow) { flow.collect { current(it) } }
}

/** Avatar, name, "server · address": one merged sentence, not a control. */
@Composable
internal fun AccountIdentityRow(account: AccountInfo) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = SettingsRowMinHeight)
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = Dimens.ScreenPadding, vertical = Dimens.SpaceMedium),
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccountAvatar(name = account.userName, url = null)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = account.userName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = listOfNotNull(account.serverName, account.serverAddress).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun AccountSwitchingRows(account: AccountInfo) {
    val routes = LocalAccountRoutes.current
    val servers = account.savedServerNames.size.coerceAtLeast(1)
    SettingsCategoryRow(
        icon = Icons.Outlined.SwitchAccount,
        title = stringResource(R.string.settings_switch_account),
        summary =
            stringResource(
                R.string.settings_switch_account_summary,
                pluralStringResource(
                    R.plurals.settings_account_count,
                    account.savedAccountCount,
                    account.savedAccountCount,
                ),
                pluralStringResource(R.plurals.settings_server_count, servers, servers),
            ),
        onClick = routes.onOpenSwitcher,
    )
    SettingsRowSeparator()
    SettingsCategoryRow(
        icon = Icons.Outlined.Dns,
        title = stringResource(R.string.settings_manage_servers),
        summary = account.savedServerNames.ifEmpty { listOf(account.serverName) }.joinToString(", "),
        onClick = routes.onManageServers,
    )
}
