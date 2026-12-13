package dev.jellyboost.feature.library

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.prune.KeepForeverOptions
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.common.prune.PruneRules
import dev.jellyboost.core.common.selection.ItemSelection
import dev.jellyboost.core.ui.prune.LeavingActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * "Keep forever" and "Stop keeping forever" in the selection bar's menu, each offered only when it would change
 * at least one selected title. The selection's states are read after the taps settle, in chunks of at most
 * [PruneRules.MAX_BATCH] ids; offline, or on a stock server, neither entry is offered.
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
internal class LibraryKeepForever(
    private val prune: PruneRepository,
    selection: Flow<ItemSelection>,
    scope: CoroutineScope,
) {
    val actions = LeavingActions(prune, scope)

    private val reachable: Flow<Boolean> =
        prune.leaving.map { it is LeavingState.Available && it.online }.distinctUntilChanged()

    val options: StateFlow<KeepForeverOptions> =
        combine(reachable, selection.map { it.ids }.distinctUntilChanged()) { reachable, ids -> reachable to ids }
            .debounce(SETTLE_MILLIS)
            .flatMapLatest { (reachable, ids) ->
                if (!reachable || ids.isEmpty()) {
                    flowOf(KeepForeverOptions.None)
                } else {
                    flow {
                        val states = (prune.keepForeverStates(ids) as? AppResult.Success)?.value
                        emit(PruneRules.options(states, ids))
                    }
                }
            }.distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, KeepForeverOptions.None)

    fun run(
        ids: Collection<String>,
        keep: Boolean,
    ) {
        val online = (prune.leaving.value as? LeavingState.Available)?.online ?: false
        actions.setKeepForeverMany(ids, keep, online)
    }

    private companion object {
        const val SETTLE_MILLIS = 300L
    }
}
