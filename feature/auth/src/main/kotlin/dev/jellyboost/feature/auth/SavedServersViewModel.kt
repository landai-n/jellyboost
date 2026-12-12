package dev.jellyboost.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.SavedAccountsRepository
import dev.jellyboost.core.network.model.DiscoveredServer
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.data.downloads.DownloadRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.Clock
import javax.inject.Inject

internal data class SavedServersUiState(
    val servers: List<SavedServer> = emptyList(),
    /** The server the forget dialog is asking about. */
    val forgetting: SavedServer? = null,
    val nowMillis: Long = 0L,
    /** A forget that could not be written; the server stays listed. */
    val forgetFailed: Boolean = false,
)

/**
 * Server Setup's saved section. The discovered list stays [ServerSetupViewModel]'s; the two meet only in
 * [mergeSavedAndDiscovered], so a saved server that is also broadcasting is one card.
 */
@HiltViewModel
internal class SavedServersViewModel
    @Inject
    constructor(
        private val savedAccounts: SavedAccountsRepository,
        private val downloads: DownloadRepository,
        private val clock: Clock,
    ) : ViewModel() {
        private val local = MutableStateFlow(SavedServersUiState())

        val uiState: StateFlow<SavedServersUiState> =
            combine(savedAccounts.observeSavedServers(), local) { servers, state ->
                state.copy(servers = servers, nowMillis = clock.millis())
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SavedServersUiState())

        fun requestForget(server: SavedServer) {
            if (server.isActive) return
            local.update { it.copy(forgetting = server, forgetFailed = false) }
        }

        fun cancelForget() {
            local.update { it.copy(forgetting = null) }
        }

        /** Downloads go first, while the server's row still names them; then the server and its sign-ins. */
        fun confirmForget(deleteDownloads: Boolean) {
            val server = local.value.forgetting ?: return
            local.update { it.copy(forgetting = null) }
            viewModelScope.launch {
                if (deleteDownloads) {
                    val serverId = server.id.toString()
                    val rows =
                        downloads
                            .observeDownloads()
                            .first()
                            .filter { it.serverId == serverId }
                            .map { it.key }
                    val deleted = if (rows.isEmpty()) AppResult.Success(0L) else downloads.deleteRows(rows)
                    if (deleted is AppResult.Failure) {
                        Timber.w("Could not delete the forgotten server's downloads: %s", deleted.error)
                    }
                }
                val forgotten = savedAccounts.forgetServer(server.id)
                if (forgotten is AppResult.Failure) local.update { it.copy(forgetFailed = true) }
            }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }

/** Saved servers each marked with whether they are broadcasting; discovered servers minus the saved ones. */
internal fun mergeSavedAndDiscovered(
    saved: List<SavedServer>,
    discovered: List<DiscoveredServer>,
    nowMillis: Long,
): Pair<List<SavedServerCard>, List<DiscoveredServer>> {
    val broadcasting = discovered.mapTo(mutableSetOf()) { it.id }
    val savedIds = saved.mapTo(mutableSetOf()) { it.id }
    return saved.map { SavedServerCard(server = it, onNetwork = it.id in broadcasting, nowMillis = nowMillis) } to
        discovered.filterNot { it.id in savedIds }
}
