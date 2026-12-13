package dev.jellyboost.core.common.prune

import dev.jellyboost.core.common.AppResult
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

    /** Reads the notices again. Ignored while nothing observes [leaving]. */
    fun refreshNotices()

    /**
     * "Keep it": the title stays and the next candidate takes its place. On success the notice leaves [leaving] and
     * its replacements join; on a 409 or 404 the notices are read again.
     */
    suspend fun keep(noticeId: String): AppResult<Unit>

    /** Undoes a recent keep; the notices are read again either way. */
    suspend fun undoKeep(noticeId: String): AppResult<Unit>

    /** `null` when there is nothing to show: not a Jellyboost server, or not a title the account can see. */
    suspend fun keepForeverState(itemId: String): AppResult<KeepForeverState?>

    /** Keeps [itemId] forever ([keep]) or lets it go; the notices are read again after a success. */
    suspend fun setKeepForever(
        itemId: String,
        keep: Boolean,
    ): AppResult<KeepForeverState>

    /**
     * Many titles at once, sent in requests of at most [PruneRules.MAX_BATCH] ids. `null` when not a Jellyboost
     * server; any chunk failing fails the whole read.
     */
    suspend fun keepForeverStates(itemIds: Collection<String>): AppResult<KeepForeverStates?>
}
