package dev.jellyboost.feature.detail

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.KeepForeverView
import dev.jellyboost.core.common.prune.LeavingKind
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.common.prune.PruneRules
import dev.jellyboost.core.ui.prune.LeavingActions
import dev.jellyboost.core.ui.prune.LeavingBusy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The detail page's leaving panel and keep-forever toggle. Both stay away until the server is known to be a
 * Jellyboost one; the toggle is read once per title, again after a refresh, and replaced by the answer to every
 * change made from here.
 *
 * @param item the page's title, `null` until it is loaded.
 */
internal class DetailLeaving(
    private val prune: PruneRepository,
    private val item: Flow<JellyfinItem?>,
    private val scope: CoroutineScope,
) {
    val actions = LeavingActions(prune, scope)

    private val forever = MutableStateFlow<KeepForeverState?>(null)

    private val reads = MutableStateFlow(0)

    private val subject =
        item
            .map { it?.let { Subject(it.id, it.type, it.seasonId, it.name, it.seriesName) } }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, null)

    val ui: StateFlow<DetailLeavingUi> =
        combine(prune.leaving, subject, forever, actions.busy) { leaving, subject, forever, busy ->
            uiOf(leaving, subject, forever, busy)
        }.distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, DetailLeavingUi())

    fun start() {
        scope.launch {
            combine(
                prune.leaving.map { it is LeavingState.Available }.distinctUntilChanged(),
                subject,
                reads,
            ) { available, subject, _ -> subject?.takeIf { available && PruneRules.supportsKeepForever(it.type) } }
                .collectLatest { subject ->
                    if (subject == null) {
                        forever.value = null
                        return@collectLatest
                    }
                    val result = prune.keepForeverState(subject.id)
                    if (result is AppResult.Success) forever.value = result.value
                }
        }
        scope.launch {
            actions.foreverChanges.collect { changed ->
                val current = subject.value ?: return@collect
                if (PruneRules.normalizeId(changed.itemId) == PruneRules.normalizeId(current.id)) {
                    forever.value = changed
                }
            }
        }
    }

    fun refresh() {
        prune.refreshNotices()
        reads.value++
    }

    fun keep(noticeId: String) {
        val state = prune.leaving.value as? LeavingState.Available ?: return
        val notice = state.notices.firstOrNull { it.id == noticeId } ?: return
        actions.keep(noticeId, notice.displayTitle, online = state.online)
    }

    /** From a panel line: keeps that line's title forever, said with Undo as on Home. */
    fun keepNoticeForever(noticeId: String) {
        val state = prune.leaving.value as? LeavingState.Available ?: return
        val notice = state.notices.firstOrNull { it.id == noticeId } ?: return
        actions.setKeepForever(notice.itemId, notice.displayTitle, keep = true, online = state.online, announce = true)
    }

    /** The toggle: quiet on success, its new state is the answer. */
    fun toggleForever() {
        val subject = subject.value ?: return
        val current = forever.value ?: return
        val online = (prune.leaving.value as? LeavingState.Available)?.online ?: false
        actions.setKeepForever(subject.id, subject.title, keep = !current.kept, online = online, announce = false)
    }

    private fun uiOf(
        leaving: LeavingState,
        subject: Subject?,
        forever: KeepForeverState?,
        busy: LeavingBusy,
    ): DetailLeavingUi {
        val available = leaving as? LeavingState.Available
        if (available == null || subject == null) return DetailLeavingUi()
        val view =
            if (PruneRules.supportsKeepForever(
                    subject.type,
                )
            ) {
                PruneRules.keepForeverView(forever)
            } else {
                KeepForeverView.HIDDEN
            }
        val lines =
            PruneRules.noticesForItem(subject.id, subject.type, subject.seasonId, available.notices).map { notice ->
                DetailLeavingLine(
                    noticeId = notice.id,
                    seasonNumber = notice.seasonNumber.takeIf { notice.kind == LeavingKind.SEASON },
                    pruneAtEpochMillis = notice.pruneAtEpochMillis,
                    showKeep = PruneRules.canKeep(notice, available.canKeep),
                    showKeepForever =
                        subject.type == ItemType.SERIES && PruneRules.canKeepForever(notice, available.canKeep),
                    keeping = busy.isKeeping(notice.id),
                    keepingForever = busy.isChangingForever(notice.itemId),
                )
            }
        return DetailLeavingUi(
            lines = lines,
            online = available.online,
            foreverView = view,
            kept = forever?.kept == true,
            inherited = forever?.inherited == true,
            foreverBusy = busy.isChangingForever(subject.id),
        )
    }

    private data class Subject(
        val id: String,
        val type: ItemType,
        val seasonId: String?,
        val name: String,
        val seriesName: String?,
    ) {
        val title: String get() = if (type == ItemType.SEASON && seriesName != null) seriesName else name
    }
}

/**
 * Only a series' lines carry ∞: a movie's panel would repeat the toggle right above it (the canvas' choice), and
 * an episode's line is its season's, kept forever from the season's page.
 */
data class DetailLeavingLine(
    val noticeId: String,
    val seasonNumber: Int?,
    val pruneAtEpochMillis: Long,
    val showKeep: Boolean,
    val showKeepForever: Boolean,
    val keeping: Boolean,
    val keepingForever: Boolean,
)

data class DetailLeavingUi(
    val lines: List<DetailLeavingLine> = emptyList(),
    val online: Boolean = true,
    val foreverView: KeepForeverView = KeepForeverView.HIDDEN,
    val kept: Boolean = false,
    val inherited: Boolean = false,
    val foreverBusy: Boolean = false,
)
