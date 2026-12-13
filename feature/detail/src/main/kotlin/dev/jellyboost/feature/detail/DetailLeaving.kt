package dev.jellyboost.feature.detail

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.KeepForeverView
import dev.jellyboost.core.common.prune.LeavingKind
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneFailure
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.common.prune.PruneRules
import dev.jellyboost.core.ui.prune.LeavingActions
import dev.jellyboost.core.ui.prune.LeavingBusy
import dev.jellyboost.core.ui.prune.PruneMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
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
 * Jellyboost one. The toggle's state is read when the page opens, again when it comes back to the screen, after a
 * refresh, and whenever a change to this title (or to a season's series) is made from any screen; a transient
 * failure is retried with backoff. A tap reads the state first and changes nothing if it moved meanwhile.
 *
 * @param item the page's title, `null` until it is loaded.
 */
internal class DetailLeaving(
    private val prune: PruneRepository,
    private val item: Flow<JellyfinItem?>,
    private val scope: CoroutineScope,
    val actions: LeavingActions = LeavingActions(prune, scope),
) {
    private val forever = MutableStateFlow<KeepForeverState?>(null)

    private val reads = MutableStateFlow(0)

    private val verifying = MutableStateFlow(false)

    private var startedOnce = false

    private val subject =
        item
            .map { it?.let { Subject(it.id, it.type, it.seasonId, it.seriesId, it.name, it.seriesName) } }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, null)

    val ui: StateFlow<DetailLeavingUi> =
        combine(prune.leaving, subject, forever, actions.busy, verifying) { leaving, subject, forever, busy, verify ->
            uiOf(leaving, subject, forever, busy).let { if (verify) it.copy(foreverBusy = true) else it }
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
                    } else {
                        readWithRetry(subject.id)
                    }
                }
        }
        scope.launch {
            prune.keepForeverChanges.collect { changed ->
                val current = subject.value ?: return@collect
                when (PruneRules.normalizeId(changed.itemId)) {
                    PruneRules.normalizeId(current.id) -> forever.value = changed
                    current.seriesId?.let(PruneRules::normalizeId) -> reads.value++
                }
            }
        }
    }

    fun refresh() {
        prune.refreshNotices()
        reads.value++
    }

    /** The page coming back to the screen: what may have changed elsewhere meanwhile is read again. */
    fun onStart() {
        if (!startedOnce) {
            startedOnce = true
            return
        }
        prune.refreshNoticesIfStale()
        reads.value++
    }

    fun keep(noticeId: String) {
        val state = prune.leaving.value as? LeavingState.Available ?: return
        val notice = state.notices.firstOrNull { it.id == noticeId } ?: return
        actions.keep(noticeId, notice.itemId, notice.displayTitle, online = state.online)
    }

    /** From a panel line: keeps that line's title forever, said with Undo as on Home. */
    fun keepNoticeForever(noticeId: String) {
        val state = prune.leaving.value as? LeavingState.Available ?: return
        val notice = state.notices.firstOrNull { it.id == noticeId } ?: return
        actions.setKeepForever(
            notice.itemId,
            notice.displayTitle,
            keep = true,
            online = state.online,
            announce = true,
            noticeId = notice.id,
        )
    }

    /**
     * The toggle: reads the state first, so a change made elsewhere since the page drew it is shown rather than
     * undone; otherwise flips it, quietly (its new state is the answer).
     */
    fun toggleForever() {
        val subject = subject.value
        val shown = forever.value
        if (subject == null || shown == null) return
        val online = (prune.leaving.value as? LeavingState.Available)?.online ?: false
        when {
            !online -> actions.setKeepForever(subject.id, subject.title, !shown.kept, online = false, announce = false)
            actions.busy.value.isBusy(null, subject.id) -> Unit
            verifying.compareAndSet(expect = false, update = true) -> scope.launch { verifyThenFlip(subject, shown) }
        }
    }

    private suspend fun verifyThenFlip(
        subject: Subject,
        shown: KeepForeverState,
    ) {
        val read = prune.keepForeverState(subject.id)
        verifying.value = false
        when (read) {
            is AppResult.Success -> {
                val fresh = read.value
                forever.value = fresh
                val unchanged = fresh != null && fresh.kept == shown.kept && fresh.inherited == shown.inherited
                if (unchanged && PruneRules.keepForeverView(fresh) == KeepForeverView.TOGGLE) {
                    actions.setKeepForever(subject.id, subject.title, !shown.kept, online = true, announce = false)
                }
            }

            is AppResult.Failure -> {
                val retry = PruneRules.changeFailure(read.error) == PruneFailure.RETRYABLE
                actions.report(PruneMessage.KeepForeverFailed(subject.title, subject.id, !shown.kept, retry))
            }
        }
    }

    /** A transient failure is retried with backoff; a refusal or a 404 leaves the toggle away. */
    private suspend fun readWithRetry(itemId: String) {
        var backoff = INITIAL_BACKOFF_MS
        while (true) {
            when (val result = prune.keepForeverState(itemId)) {
                is AppResult.Success -> {
                    forever.value = result.value
                    return
                }

                is AppResult.Failure -> {
                    if (PruneRules.changeFailure(result.error) != PruneFailure.RETRYABLE) return
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
                }
            }
        }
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
            if (PruneRules.supportsKeepForever(subject.type)) {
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
                    busy = busy.isBusy(notice.id, notice.itemId),
                )
            }
        return DetailLeavingUi(
            title = if (subject.type == ItemType.SEASON) subject.name else subject.title,
            lines = lines,
            online = available.online,
            foreverView = view,
            kept = forever?.kept == true,
            inherited = forever?.inherited == true,
            foreverBusy = busy.isBusy(null, subject.id),
        )
    }

    private data class Subject(
        val id: String,
        val type: ItemType,
        val seasonId: String?,
        val seriesId: String?,
        val name: String,
        val seriesName: String?,
    ) {
        val title: String get() = if (type == ItemType.SEASON && seriesName != null) seriesName else name
    }

    private companion object {
        const val INITIAL_BACKOFF_MS = 2_000L
        const val MAX_BACKOFF_MS = 60_000L
    }
}

/**
 * Only a series' lines carry ∞: a movie's panel would repeat the toggle right above it (the canvas' choice), and
 * an episode's line is its season's, kept forever from the season's page.
 *
 * @property busy a keep or keep-forever of this line's title is in flight: both buttons wait.
 */
data class DetailLeavingLine(
    val noticeId: String,
    val seasonNumber: Int?,
    val pruneAtEpochMillis: Long,
    val showKeep: Boolean,
    val showKeepForever: Boolean,
    val keeping: Boolean,
    val keepingForever: Boolean,
    val busy: Boolean = keeping || keepingForever,
)

/**
 * @property title what the page's buttons name to assistive technology: the title ("Keep Night Shift forever"),
 *   or on a season page the season ("Keep Season 2 forever").
 */
data class DetailLeavingUi(
    val title: String = "",
    val lines: List<DetailLeavingLine> = emptyList(),
    val online: Boolean = true,
    val foreverView: KeepForeverView = KeepForeverView.HIDDEN,
    val kept: Boolean = false,
    val inherited: Boolean = false,
    val foreverBusy: Boolean = false,
)
