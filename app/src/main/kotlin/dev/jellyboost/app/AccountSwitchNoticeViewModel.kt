package dev.jellyboost.app

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SessionState
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

@HiltViewModel
class AccountSwitchNoticeViewModel
    @Inject
    constructor(
        sessionRepository: SessionRepository,
    ) : ViewModel() {
        val notices: Flow<SessionState.LoggedIn> = sessionRepository.switched
    }

/**
 * Surface 5's "Now watching as <user> · <server>": the one place a switch says it happened, so the
 * Continue Watching that reloads under it reads as the new account's rather than as a glitch. At the
 * scaffold's level because the screen that asked for the switch is gone by the time it lands.
 */
@Composable
internal fun AccountSwitchNoticeEffect(snackbarHostState: SnackbarHostState) {
    val viewModel: AccountSwitchNoticeViewModel = hiltViewModel()
    val resources = LocalResources.current
    LaunchedEffect(viewModel, resources) {
        viewModel.notices.collect { notice ->
            snackbarHostState.showSnackbar(
                message = resources.getString(R.string.account_switch_notice, notice.userName, notice.serverName),
                duration = SnackbarDuration.Short,
            )
        }
    }
}
