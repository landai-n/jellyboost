package dev.jellyboost.feature.auth

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.playback.ActivePlayback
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
import timber.log.Timber
import java.time.Clock
import java.util.UUID
import javax.inject.Inject

internal data class SavedAccountsUiState(
    val server: SavedServer? = null,
    val isLoading: Boolean = true,
    /** The account a switch is running for; every other chip is disabled meanwhile. */
    val switchingTo: UUID? = null,
    /** The account whose chip is asking "Remove from this device?". */
    val confirmingRemoval: UUID? = null,
    val failed: Boolean = false,
    val nowMillis: Long = 0L,
    /** A switch waiting on "Playback will stop" — asked before anything is left. */
    val pendingStop: PendingStop? = null,
)

/** Who the user is becoming, and whose playback (on which server) the switch would stop. */
internal data class PendingStop(
    val account: SavedAccount,
    val outgoingUserName: String,
    val outgoingServerName: String,
    val playingTitle: String?,
)

internal sealed interface SavedAccountsEvent {
    data object Switched : SavedAccountsEvent

    data class SignIn(
        val serverId: String,
        val userName: String?,
    ) : SavedAccountsEvent

    /** The server is gone from this device (its last account was removed). */
    data object ServerGone : SavedAccountsEvent
}

/** One saved server's accounts on this device: the fast path, the re-auth path and forgetting. */
@HiltViewModel
internal class SavedAccountsViewModel
    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        private val savedAccounts: SavedAccountsRepository,
        private val sessionRepository: SessionRepository,
        private val clock: Clock,
        private val activePlayback: ActivePlayback,
    ) : ViewModel() {
        // Read by name, as the other detail screens do: `toRoute` needs a Bundle a unit test has not got.
        private val serverId: UUID? = savedStateHandle.get<String>(ARG_SERVER_ID)?.toUuidOrNull()

        private val local = MutableStateFlow(SavedAccountsUiState())

        private val events = Channel<SavedAccountsEvent>(Channel.BUFFERED)
        val navigationEvents: Flow<SavedAccountsEvent> = events.receiveAsFlow()

        val uiState: StateFlow<SavedAccountsUiState> =
            combine(savedAccounts.observeSavedServers(), local) { servers, state ->
                state.copy(
                    server = servers.firstOrNull { it.id == serverId },
                    isLoading = false,
                    nowMillis = clock.millis(),
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SavedAccountsUiState())

        fun onAccountClick(account: SavedAccount) {
            val state = local.value
            when {
                state.switchingTo != null -> Unit
                state.confirmingRemoval == account.userId -> remove(account)
                account.isActive -> {
                    local.update { it.copy(confirmingRemoval = null, failed = false) }
                    viewModelScope.launch { events.send(SavedAccountsEvent.Switched) }
                }
                !account.canSwitchDirectly -> {
                    local.update { it.copy(confirmingRemoval = null, failed = false) }
                    signIn(account.name)
                }
                else -> switchOrAsk(account)
            }
        }

        /** The switcher's rule, on this screen too: playing, it asks first. */
        private fun switchOrAsk(account: SavedAccount) {
            val playing = activePlayback.current()
            val outgoing = playing?.let { sessionRepository.sessionState.value as? SessionState.LoggedIn }
            if (playing == null || outgoing == null) {
                switch(account)
                return
            }
            local.update {
                it.copy(
                    confirmingRemoval = null,
                    failed = false,
                    pendingStop = PendingStop(account, outgoing.userName, outgoing.serverName, playing.title),
                )
            }
        }

        fun confirmStop() {
            val pending = local.value.pendingStop ?: return
            local.update { it.copy(pendingStop = null) }
            switch(pending.account)
        }

        fun dismissStop() {
            local.update { it.copy(pendingStop = null) }
        }

        private fun switch(account: SavedAccount) {
            local.update { it.copy(confirmingRemoval = null, failed = false, switchingTo = account.userId) }
            viewModelScope.launch {
                val result = sessionRepository.switchTo(account.serverId, account.userId)
                local.update { it.copy(switchingTo = null) }
                when (result) {
                    SwitchResult.Switched -> events.send(SavedAccountsEvent.Switched)
                    SwitchResult.NeedsSignIn -> signIn(account.name)
                    is SwitchResult.Failed -> local.update { it.copy(failed = true) }
                }
            }
        }

        fun onAccountLongPress(account: SavedAccount) {
            if (account.isActive || local.value.switchingTo != null) return
            local.update { it.copy(confirmingRemoval = account.userId) }
        }

        fun cancelRemoval() {
            local.update { it.copy(confirmingRemoval = null) }
        }

        fun remove(account: SavedAccount) {
            local.update { it.copy(confirmingRemoval = null) }
            viewModelScope.launch {
                val forgotten = savedAccounts.forgetAccount(account.serverId, account.userId)
                if (forgotten is AppResult.Failure) {
                    // Permanent for this attempt; the chip stays listed, which is the honest state.
                    Timber.w("Could not remove a saved account: %s", forgotten.error)
                    return@launch
                }
                val remaining =
                    uiState.value.server
                        ?.accounts
                        ?.count { it.userId != account.userId } ?: 0
                if (remaining == 0) events.send(SavedAccountsEvent.ServerGone)
            }
        }

        fun signInAsSomeoneElse() {
            signIn(userName = null)
        }

        private fun signIn(userName: String?) {
            val id = serverId ?: return
            viewModelScope.launch { events.send(SavedAccountsEvent.SignIn(id.toString(), userName)) }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
