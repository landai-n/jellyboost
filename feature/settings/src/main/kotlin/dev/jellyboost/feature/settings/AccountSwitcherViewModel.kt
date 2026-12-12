package dev.jellyboost.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.playback.ActivePlayback
import dev.jellyboost.core.common.playback.NowPlaying
import dev.jellyboost.core.network.SavedAccountsRepository
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SavedAccount
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.model.SwitchResult
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** A switch that would stop playback, waiting on the confirm-and-stop dialog. */
data class PendingSwitch(
    val serverId: UUID,
    val userId: UUID,
    val userName: String,
    /** Whose place the stop report saves, and where: the account being left. */
    val outgoingUserName: String,
    val outgoingServerName: String,
    val nowPlaying: NowPlaying,
)

/** An account the server refused: its row flips to needing a sign-in, with a banner saying why. */
data class RefusedSwitch(
    val serverId: UUID,
    val userId: UUID,
    val userName: String,
    val serverName: String,
)

data class AccountSwitcherUiState(
    val servers: List<SavedServer> = emptyList(),
    val switchingTo: UUID? = null,
    val pending: PendingSwitch? = null,
    val refused: RefusedSwitch? = null,
    val failed: Boolean = false,
) {
    val accountCount: Int get() = servers.sumOf { it.accounts.size }
}

sealed interface AccountSwitcherEvent {
    data object Switched : AccountSwitcherEvent

    data object AddServer : AccountSwitcherEvent

    /** The current account was tapped: there is nothing to switch to, so the sheet closes. */
    data object Closed : AccountSwitcherEvent

    data class SignIn(
        val serverId: String,
        val userName: String?,
    ) : AccountSwitcherEvent
}

/**
 * The switcher sheet's state, and the Account page's two summaries. A switch that would stop playback asks
 * first; a refused token turns into a sign-in for that user rather than an error.
 */
@HiltViewModel
class AccountSwitcherViewModel
    @Inject
    constructor(
        savedAccounts: SavedAccountsRepository,
        private val sessionRepository: SessionRepository,
        private val activePlayback: ActivePlayback,
    ) : ViewModel() {
        private val local = MutableStateFlow(AccountSwitcherUiState())

        private val events = Channel<AccountSwitcherEvent>(Channel.BUFFERED)
        val navigationEvents: Flow<AccountSwitcherEvent> = events.receiveAsFlow()

        val uiState: StateFlow<AccountSwitcherUiState> =
            combine(savedAccounts.observeSavedServers(), local) { servers, state -> state.copy(servers = servers) }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AccountSwitcherUiState())

        fun onAccountClick(
            server: SavedServer,
            account: SavedAccount,
        ) {
            val refusedHere = local.value.refused?.userId == account.userId
            when {
                local.value.switchingTo != null -> Unit
                account.isActive -> viewModelScope.launch { events.send(AccountSwitcherEvent.Closed) }
                !account.canSwitchDirectly || refusedHere -> signIn(server.id, account.name)
                else -> switchOrAsk(server, account)
            }
        }

        private fun switchOrAsk(
            server: SavedServer,
            account: SavedAccount,
        ) {
            val playing = activePlayback.current()
            val outgoing = sessionRepository.sessionState.value as? SessionState.LoggedIn
            if (playing != null && outgoing != null) {
                local.update {
                    it.copy(
                        pending =
                            PendingSwitch(
                                serverId = server.id,
                                userId = account.userId,
                                userName = account.name,
                                outgoingUserName = outgoing.userName,
                                outgoingServerName = outgoing.serverName,
                                nowPlaying = playing,
                            ),
                    )
                }
                return
            }
            switch(server, account.userId, account.name)
        }

        fun confirmPending() {
            val pending = local.value.pending ?: return
            local.update { it.copy(pending = null) }
            val server = uiState.value.servers.firstOrNull { it.id == pending.serverId } ?: return
            switch(server, pending.userId, pending.userName)
        }

        fun dismissPending() {
            local.update { it.copy(pending = null) }
        }

        /**
         * This view model outlives the sheet (it belongs to the Settings entry), so what the last opening
         * said — a refusal, a failure, a pending stop — is dropped when the sheet goes, not shown again on
         * the next one.
         */
        fun onSheetClosed() {
            local.update { it.copy(refused = null, failed = false, pending = null) }
        }

        fun addServer() {
            viewModelScope.launch { events.send(AccountSwitcherEvent.AddServer) }
        }

        fun signInAgain() {
            val refused = local.value.refused ?: return
            signIn(refused.serverId, refused.userName)
        }

        private fun switch(
            server: SavedServer,
            userId: UUID,
            userName: String,
        ) {
            local.update { it.copy(switchingTo = userId, refused = null, failed = false) }
            viewModelScope.launch {
                val result = sessionRepository.switchTo(server.id, userId)
                local.update { it.copy(switchingTo = null) }
                when (result) {
                    SwitchResult.Switched -> events.send(AccountSwitcherEvent.Switched)
                    SwitchResult.NeedsSignIn ->
                        local.update {
                            it.copy(refused = RefusedSwitch(server.id, userId, userName, server.name))
                        }
                    is SwitchResult.Failed -> local.update { it.copy(failed = true) }
                }
            }
        }

        private fun signIn(
            serverId: UUID,
            userName: String?,
        ) {
            viewModelScope.launch { events.send(AccountSwitcherEvent.SignIn(serverId.toString(), userName)) }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
