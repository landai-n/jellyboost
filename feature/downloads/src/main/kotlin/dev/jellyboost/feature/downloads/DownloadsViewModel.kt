package dev.jellyboost.feature.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.DefaultDispatcher
import dev.jellyboost.data.downloads.DownloadProvenanceRepository
import dev.jellyboost.data.downloads.DownloadRepository
import dev.jellyboost.data.downloads.model.DownloadItem
import dev.jellyboost.data.downloads.model.DownloadKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.Clock
import javax.inject.Inject

/**
 * Holds no download state of its own: everything visible is a projection of three Room/DataStore
 * flows, which is what makes the screen correct across a process death mid-transfer with no
 * save/restore code.
 *
 * [projection] and [local] must stay separate flows so the projection can be **stopped**: shared
 * with [SharingStarted.WhileSubscribed], leaving the screen unsubscribes from the download list and
 * the storage walk. A collector launched in `init` would keep both running from the first visit
 * until process death — the tab switch that "leaves" this screen saves rather than pops it.
 *
 * The projection runs on [DefaultDispatcher]: the grouping, sorting and `lowercase()` in
 * [toSections] must not run on `Main.immediate` at two-to-six emissions a second for a whole
 * transfer.
 */
@HiltViewModel
class DownloadsViewModel
    @Inject
    constructor(
        private val downloads: DownloadRepository,
        private val provenance: DownloadProvenanceRepository,
        private val clock: Clock,
        @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val local = MutableStateFlow(LocalState())

        val uiState: StateFlow<DownloadsUiState> =
            combine(projection(), local, DownloadsProjection::toUiState)
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                    initialValue = DownloadsUiState(),
                )

        /**
         * The tracker, ratchet and cache are built **inside** the flow, once per subscription: all
         * three derive from successive emissions, and one carried over from a subscription that
         * ended minutes ago would measure against a stale timestamp.
         */
        private fun projection(): Flow<DownloadsProjection> =
            flow {
                val speedTracker = DownloadSpeedTracker()
                val progressRatchet = DownloadProgressRatchet()
                val groupCache = DownloadGroupCache()
                emitAll(
                    combine(
                        downloads.observeDownloads(),
                        downloads.observeStorage(),
                        downloads.wifiOnly,
                        downloads.onMeteredNetwork,
                        provenance.observe(),
                    ) { rows, storage, wifiOnly, onMeteredNetwork, servers ->
                        val items = servers.annotate(rows)
                        val queue = items.toQueue()
                        DownloadsProjection(
                            downloaded = groupCache.sections(items),
                            queue = queue,
                            speeds = speedTracker.update(items, clock.millis()),
                            // The queue subset, not the whole table: nothing else reads the ratchet.
                            progress = progressRatchet.update(queue),
                            storage = storage,
                            wifiOnly = wifiOnly,
                            onMeteredNetwork = onMeteredNetwork,
                        )
                    },
                )
            }
                // Load-bearing: `isLoading` starts `true` and only a first emission clears it, so an
                // upstream throw (a corrupt dto blob raising `SQLiteBlobTooBigException`) would
                // otherwise leave a spinner that never stops. A collapsed flow cannot recover, so
                // the state says so permanently.
                .catch { error ->
                    Timber.e(error, "The downloads projection failed; showing the error state")
                    emit(DownloadsProjection(loadFailed = true))
                }.flowOn(defaultDispatcher)

        fun selectTab(tab: DownloadsTab) {
            local.update { it.copy(selectedTab = tab) }
        }

        /**
         * A key whose group is gone stays in the set: nothing reads it, and pruning would need the
         * projection, which is exactly what this state must outlive.
         */
        fun toggleGroup(key: String) {
            local.update { state ->
                val expanded = state.expandedGroups
                state.copy(
                    expandedGroups = if (key in expanded) expanded - key else expanded + key,
                )
            }
        }

        fun setWifiOnly(enabled: Boolean) {
            viewModelScope.launch { downloads.setWifiOnly(enabled) }
        }

        // The five row actions must keep taking **ids**, not a `DownloadItem`: a row parameter would
        // force `QueueRowActions` to take one too, and it is unstable and rebuilt on every progress
        // tick. The server id travels with the item id because the list is every server's, and the
        // repository acts on exactly the row it is named.

        fun pause(
            serverId: String,
            itemId: String,
        ) {
            viewModelScope.launch {
                report(downloads.pause(DownloadKey(serverId, itemId)), DownloadsMessage.ActionFailed)
            }
        }

        fun resume(
            serverId: String,
            itemId: String,
        ) {
            viewModelScope.launch {
                report(downloads.resume(DownloadKey(serverId, itemId)), DownloadsMessage.ActionFailed)
            }
        }

        /** Backs *Cancel* in the queue and *Delete* in the downloaded list alike. */
        fun delete(
            serverId: String,
            itemId: String,
        ) {
            viewModelScope.launch {
                report(downloads.delete(DownloadKey(serverId, itemId)), DownloadsMessage.DeleteFailed)
            }
        }

        /**
         * Transcodes are skipped, not paused: the server ignores `Range` on a file it is still
         * producing, so pausing one discards the transfer. Shares [DownloadItem.isPauseTarget] with
         * the per-row button so the two cannot drift apart.
         */
        fun pauseAll() {
            val state = uiState.value
            val targets = state.pauseAllTargets
            if (targets.isEmpty()) return
            val stillTranscoding = state.unpausableCount

            viewModelScope.launch {
                val result = downloads.pauseAll(targets.map { it.key })
                val message =
                    when {
                        result is AppResult.Failure -> DownloadsMessage.ActionFailed
                        stillTranscoding > 0 ->
                            DownloadsMessage.PausedKeepingTranscodes(
                                pausedCount = targets.size,
                                transcodingCount = stillTranscoding,
                            )

                        else -> null
                    }
                if (message != null) local.update { it.copy(userMessage = message) }
            }
        }

        /** Silent on success: the rows themselves change to *Waiting* under the user's finger. */
        fun resumeAll() {
            val targets = uiState.value.resumeAllTargets
            if (targets.isEmpty()) return

            viewModelScope.launch {
                report(downloads.resumeAll(targets.map { it.key }), DownloadsMessage.ActionFailed)
            }
        }

        fun requestCancelAll() {
            if (uiState.value.queue.isEmpty()) return
            local.update { it.copy(showCancelAllConfirmation = true) }
        }

        fun dismissCancelAll() {
            local.update { it.copy(showCancelAllConfirmation = false) }
        }

        /**
         * **Finished downloads are never touched** — not by a filter here, but by construction:
         * `toQueue()` excludes `DOWNLOADED` rows, so no row in this list is a completed file.
         */
        fun confirmCancelAll() {
            val targets = uiState.value.queue
            local.update { it.copy(showCancelAllConfirmation = false) }
            if (targets.isEmpty()) return

            viewModelScope.launch {
                report(downloads.deleteRows(targets.map { it.key }), DownloadsMessage.DeleteFailed)
            }
        }

        fun moveUp(
            serverId: String,
            itemId: String,
        ) {
            move(DownloadKey(serverId, itemId), forward = false)
        }

        fun moveDown(
            serverId: String,
            itemId: String,
        ) {
            move(DownloadKey(serverId, itemId), forward = true)
        }

        /**
         * Up and down mean *within the row's own kind*, because that is the only movement the
         * sectioned queue can show: swapping with a neighbour of another kind leaves the row exactly
         * where it was drawn and reorders another section instead. No same-kind neighbour in that
         * direction is therefore a no-op, not a clamped move.
         *
         * The neighbour travels to the repository as a **key**, never as its index here. This list is
         * every unfinished row; the one the repository renumbers holds only the rows the engine can
         * pick up, so a failed row anywhere above the target makes the same integer name two
         * different rows — which silently turned a move into a no-op, and a no-op into a move.
         */
        private fun move(
            row: DownloadKey,
            forward: Boolean,
        ) {
            val queue = uiState.value.queue
            val index = queue.indexOfFirst { it.key == row }
            if (index < 0) return
            val kind = queue[index].kind
            val neighbours = if (forward) (index + 1)..queue.lastIndex else (index - 1) downTo 0
            val target = neighbours.firstOrNull { queue[it].kind == kind } ?: return

            viewModelScope.launch {
                report(downloads.move(row, queue[target].key), DownloadsMessage.ActionFailed)
            }
        }

        fun consumeMessage() {
            local.update { it.copy(userMessage = null) }
        }

        private fun report(
            result: AppResult<*>,
            message: DownloadsMessage,
        ) {
            if (result is AppResult.Failure) {
                local.update { it.copy(userMessage = message) }
            }
        }

        internal companion object {
            /** Long enough to cover a rotation and a there-and-back navigation without restarting. */
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
