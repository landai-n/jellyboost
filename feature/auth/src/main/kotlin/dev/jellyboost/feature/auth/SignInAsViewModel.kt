package dev.jellyboost.feature.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.SavedAccountsRepository
import dev.jellyboost.core.network.ServerDiscoveryRepository
import dev.jellyboost.core.ui.component.GhostPillButton
import dev.jellyboost.core.ui.component.PrimaryPillButton
import dev.jellyboost.core.ui.theme.Dimens
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import dev.jellyboost.core.ui.R as CoreUiR

/** [error] is `null` while the saved server is being checked. */
@Immutable
internal data class SignInAsUiState(
    val error: AuthErrorMessage? = null,
)

/**
 * Points the sign-in flow at a saved server, with the username filled in when a chip named one, then hands
 * over to the ordinary Login screen — the re-auth path of a saved account and "Sign in as someone else".
 *
 * The saved address is checked live first, through the same discovery a new server goes through: the stored
 * version is written at sign-in only, so it can neither prove a server too old nor clear one since upgraded.
 */
@HiltViewModel
internal class SignInAsViewModel
    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        private val savedAccounts: SavedAccountsRepository,
        private val serverDiscoveryRepository: ServerDiscoveryRepository,
        private val pendingServerStore: PendingServerStore,
    ) : ViewModel() {
        private val serverId: UUID? = savedStateHandle.get<String>(ARG_SERVER_ID)?.toUuidOrNull()
        private val userName: String? = savedStateHandle.get<String>(ARG_USER_NAME)

        private val outcomes = Channel<Boolean>(Channel.CONFLATED)

        /** `true` once Login can open on the server; `false` when the server is no longer saved. */
        val ready: Flow<Boolean> = outcomes.receiveAsFlow()

        private val mutableUiState = MutableStateFlow(SignInAsUiState())
        val uiState: StateFlow<SignInAsUiState> = mutableUiState.asStateFlow()

        private var check: Job? = null

        init {
            retry()
        }

        fun retry() {
            if (check?.isActive == true) return
            mutableUiState.value = SignInAsUiState()
            check = viewModelScope.launch { checkSavedServer() }
        }

        private suspend fun checkSavedServer() {
            val server = savedAccounts.observeSavedServers().first().firstOrNull { it.id == serverId }
            val address = server?.address
            if (server == null || address == null) {
                Timber.w("Sign-in asked for a server that is no longer saved")
                outcomes.send(false)
                return
            }
            when (val result = serverDiscoveryRepository.resolveServerAddress(address)) {
                is AppResult.Success -> {
                    val resolved = result.value
                    if (resolved.serverId != server.id) {
                        // Some other server now answers there; signing in would attach this account to it.
                        Timber.w("A saved server's address now answers as a different server")
                        mutableUiState.value = SignInAsUiState(error = AuthErrorMessage.CannotConnect)
                        return
                    }
                    pendingServerStore.set(resolved, prefilledUserName = userName)
                    outcomes.send(true)
                }

                is AppResult.Failure -> {
                    Timber.w("Could not check the saved server: %s", result.error)
                    mutableUiState.value = SignInAsUiState(error = AuthErrorMessage.from(result.error))
                }
            }
        }
    }

@Composable
fun SignInAsScreen(
    onReady: () -> Unit,
    onGone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: SignInAsViewModel = hiltViewModel()
    OnNavigationEvent(viewModel.ready) { ready -> if (ready) onReady() else onGone() }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    SignInAsContent(
        error = state.error,
        onRetry = viewModel::retry,
        onUseDifferentServer = onGone,
        modifier = modifier,
    )
}

@Composable
internal fun SignInAsContent(
    error: AuthErrorMessage?,
    onRetry: () -> Unit,
    onUseDifferentServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxSize().padding(Dimens.ScreenPadding),
        contentAlignment = Alignment.Center,
    ) {
        if (error == null) {
            val loading = stringResource(R.string.login_loading)
            CircularProgressIndicator(modifier = Modifier.semantics { contentDescription = loading })
        } else {
            Column(
                modifier = Modifier.widthIn(max = AuthContentMaxWidth).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AuthErrorBlock(message = error)
                PrimaryPillButton(
                    text = stringResource(CoreUiR.string.state_retry),
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
                GhostPillButton(
                    text = stringResource(R.string.login_change_server),
                    onClick = onUseDifferentServer,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
