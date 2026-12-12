package dev.jellyboost.feature.auth

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.network.SavedAccountsRepository
import dev.jellyboost.core.network.model.ResolvedServer
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject

/**
 * Points the sign-in flow at a saved server, with the username filled in when a chip named one, then hands
 * over to the ordinary Login screen — the re-auth path of a saved account and "Sign in as someone else".
 * Nothing is fetched here: the address is the one the account last used.
 */
@HiltViewModel
internal class SignInAsViewModel
    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        private val savedAccounts: SavedAccountsRepository,
        private val pendingServerStore: PendingServerStore,
    ) : ViewModel() {
        private val serverId: UUID? = savedStateHandle.get<String>(ARG_SERVER_ID)?.toUuidOrNull()
        private val userName: String? = savedStateHandle.get<String>(ARG_USER_NAME)

        private val outcomes = Channel<Boolean>(Channel.CONFLATED)

        /** `true` once Login can open on the server; `false` when the server is no longer saved. */
        val ready: Flow<Boolean> = outcomes.receiveAsFlow()

        init {
            viewModelScope.launch {
                val server = savedAccounts.observeSavedServers().first().firstOrNull { it.id == serverId }
                val address = server?.address
                if (server == null || address == null) {
                    Timber.w("Sign-in asked for a server that is no longer saved")
                    outcomes.send(false)
                    return@launch
                }
                pendingServerStore.set(
                    ResolvedServer(
                        serverId = server.id,
                        name = server.name,
                        version = server.version,
                        address = address,
                    ),
                    prefilledUserName = userName,
                )
                outcomes.send(true)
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
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}
