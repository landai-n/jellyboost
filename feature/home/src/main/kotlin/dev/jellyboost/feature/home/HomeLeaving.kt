package dev.jellyboost.feature.home

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.prune.LeavingKind
import dev.jellyboost.core.common.prune.LeavingNotice
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.common.prune.PruneRules
import dev.jellyboost.core.ui.component.LeavingCardModel
import dev.jellyboost.core.ui.prune.LeavingActions
import dev.jellyboost.core.ui.prune.LeavingBusy
import dev.jellyboost.data.JellyfinRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The "Leaving Jellyboost soon" row: present only while at least one notice is pending, soonest first. Each card's
 * artwork and year come from the title itself, read once per title; a season's poster falls back to its series'.
 */
internal class HomeLeaving(
    private val prune: PruneRepository,
    private val repository: JellyfinRepository,
    private val scope: CoroutineScope,
) {
    val actions = LeavingActions(prune, scope)

    private val items = MutableStateFlow<Map<String, JellyfinItem>>(emptyMap())

    private val requested = mutableSetOf<String>()

    val row: StateFlow<HomeLeavingRow> =
        combine(prune.leaving, items, actions.busy) { leaving, known, busy -> rowOf(leaving, known, busy) }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, HomeLeavingRow())

    fun start() {
        scope.launch {
            prune.leaving
                .map { (it as? LeavingState.Available)?.notices.orEmpty().map(LeavingNotice::itemId) }
                .distinctUntilChanged()
                .collect(::fetchMissing)
        }
    }

    fun refresh() = prune.refreshNotices()

    fun keep(card: LeavingCardModel) = actions.keep(card.noticeId, card.title, online = card.online)

    fun keepForever(card: LeavingCardModel) =
        actions.setKeepForever(card.itemId, card.title, keep = true, online = card.online, announce = true)

    /** The title the card opens: the one read for it, or enough of it to route to its page. */
    fun itemFor(card: LeavingCardModel): JellyfinItem =
        items.value[card.itemId]
            ?: JellyfinItem(
                id = card.itemId,
                name = card.title,
                type = if (card.isSeason) ItemType.SEASON else ItemType.MOVIE,
            )

    /** A failed read is asked again only when the title leaves the row and comes back. */
    private suspend fun fetchMissing(itemIds: List<String>) {
        requested.retainAll(itemIds.toSet())
        val missing = itemIds.filter { requested.add(it) }
        if (missing.isEmpty()) return
        val fetched =
            missing
                .map { id -> scope.async { id to repository.getItem(id) } }
                .awaitAll()
                .mapNotNull { (id, result) -> (result as? AppResult.Success)?.value?.let { id to it } }
        if (fetched.isNotEmpty()) items.update { it + fetched }
    }

    private fun rowOf(
        leaving: LeavingState,
        known: Map<String, JellyfinItem>,
        busy: LeavingBusy,
    ): HomeLeavingRow {
        val available = leaving as? LeavingState.Available ?: return HomeLeavingRow()
        return HomeLeavingRow(
            cards =
                available.notices.map { notice ->
                    val item = known[notice.itemId]
                    LeavingCardModel(
                        noticeId = notice.id,
                        itemId = notice.itemId,
                        title = notice.displayTitle,
                        isSeason = notice.kind == LeavingKind.SEASON,
                        seasonNumber = notice.seasonNumber ?: item?.indexNumber,
                        year = item?.productionYear,
                        imageUrl = item?.primaryImageUrl,
                        pruneAtEpochMillis = notice.pruneAtEpochMillis,
                        showKeep = PruneRules.canKeep(notice, available.canKeep),
                        showKeepForever = PruneRules.canKeepForever(notice, available.canKeep),
                        keeping = busy.isKeeping(notice.id),
                        keepingForever = busy.isChangingForever(notice.itemId),
                        online = available.online,
                    )
                },
        )
    }
}

/** Empty when there is no row to draw: a stock server, nothing leaving, or not known yet. */
data class HomeLeavingRow(
    val cards: List<LeavingCardModel> = emptyList(),
)
