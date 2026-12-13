package dev.jellyboost.core.common.prune

import dev.jellyboost.core.common.AppResult
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * "Leaving soon", "Keep it" and "Keep forever" — routes only a Jellyboost server answers. On a stock server
 * [leaving] is [LeavingState.Absent] and nothing here sends a request; while the server's kind is unknown it is
 * [LeavingState.Unknown] and nothing is sent either.
 *
 * Every change runs to its end on the application's scope, so a screen closing mid-request neither cancels it
 * nor loses the bookkeeping that follows it (the notices it changes).
 */
interface PruneRepository {
    val leaving: StateFlow<LeavingState>

    /**
     * Every keep-forever state a change answered with, whichever screen made it, so a page showing that title (or
     * a season of that series) can read it again.
     */
    val keepForeverChanges: SharedFlow<KeepForeverState>

    /** Reads the notices again, cutting short any retry wait. Ignored while nothing observes [leaving]. */
    fun refreshNotices()

    /** [refreshNotices], only when the last read is older than five minutes (a screen coming back). */
    fun refreshNoticesIfStale()

    /**
     * "Keep it": the title stays and the next candidate takes its place. On success the notice leaves [leaving] and
     * the notices are read again (the candidates the server names in its answer are not filtered for this account,
     * so only the read shows them); after any failure they are read again too.
     */
    suspend fun keep(noticeId: String): AppResult<PruneChange<Unit>>

    /** Undoes a recent keep; the notices are read again either way. */
    suspend fun undoKeep(noticeId: String): AppResult<Unit>

    /** `null` when there is nothing to show: not a Jellyboost server, or not a title the account can see. */
    suspend fun keepForeverState(itemId: String): AppResult<KeepForeverState?>

    /**
     * Keeps [itemId] forever ([keep]) or lets it go. After a success the notices it covers (the title, or a series'
     * seasons) leave [leaving] at once, the notices are read again, and the state is sent on [keepForeverChanges].
     */
    suspend fun setKeepForever(
        itemId: String,
        keep: Boolean,
    ): AppResult<PruneChange<KeepForeverState>>

    /**
     * Many titles at once, sent in requests of at most [PruneRules.MAX_BATCH] ids. `null` when not a Jellyboost
     * server; any chunk failing fails the whole read.
     */
    suspend fun keepForeverStates(itemIds: Collection<String>): AppResult<KeepForeverStates?>
}
