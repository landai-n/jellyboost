package dev.jellyboost.core.common.prune

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.model.ItemType

/** The rules the Jellyboost web client applies to notices and "Keep forever", shared by every surface here. */
@Suppress("TooManyFunctions")
object PruneRules {
    /** The most titles one batched read asks about; the server refuses more. */
    const val MAX_BATCH = 500

    private const val DAY_MILLIS = 86_400_000L
    private const val SLACK_MILLIS = 60_000L
    private const val HTTP_CONFLICT = 409
    private const val HTTP_CLIENT_TIMEOUT = 408
    private const val HTTP_TOO_MANY_REQUESTS = 429
    private const val HTTP_SERVER_ERROR = 500

    /** Whole days until [pruneAtEpochMillis], rounded up with a minute of slack: 0 is today, 1 is tomorrow. */
    fun daysLeft(
        pruneAtEpochMillis: Long,
        nowEpochMillis: Long,
    ): Int {
        val remaining = pruneAtEpochMillis - nowEpochMillis - SLACK_MILLIS
        if (remaining <= 0) return 0
        return ((remaining + DAY_MILLIS - 1) / DAY_MILLIS).toInt()
    }

    /** Soonest first, then by title. */
    fun sortedBySoonest(notices: List<LeavingNotice>): List<LeavingNotice> =
        notices.sortedWith(compareBy<LeavingNotice> { it.pruneAtEpochMillis }.thenBy { it.displayTitle })

    /**
     * The notices a detail page shows: a movie or a season its own, an episode its season's, a series those of its
     * seasons, soonest first. Nothing for any other kind.
     */
    fun noticesForItem(
        itemId: String,
        type: ItemType,
        seasonId: String?,
        notices: List<LeavingNotice>,
    ): List<LeavingNotice> {
        val id = normalizeId(itemId)
        return when (type) {
            ItemType.MOVIE, ItemType.SEASON -> notices.filter { normalizeId(it.itemId) == id }
            ItemType.EPISODE -> {
                val season = seasonId?.let(::normalizeId) ?: return emptyList()
                notices.filter { normalizeId(it.itemId) == season }
            }
            ItemType.SERIES -> sortedBySoonest(notices.filter { it.seriesId?.let(::normalizeId) == id })
            else -> emptyList()
        }
    }

    fun canKeep(
        notice: LeavingNotice,
        userMayKeep: Boolean,
    ): Boolean = userMayKeep && notice.canKeep

    fun canKeepForever(
        notice: LeavingNotice,
        userMayKeep: Boolean,
    ): Boolean = userMayKeep && notice.canKeepForever

    /**
     * A toggle for people who may change it, a read-only label for everybody else when the title is kept, nothing
     * when there is no answer or nothing to say. A season kept through its series only reads, whoever looks: it is
     * released with the series. Pruning being switched off changes nothing here.
     */
    fun keepForeverView(state: KeepForeverState?): KeepForeverView =
        when {
            state == null -> KeepForeverView.HIDDEN
            state.canChange && !(state.kept && state.inherited) -> KeepForeverView.TOGGLE
            state.kept -> KeepForeverView.LABEL
            else -> KeepForeverView.HIDDEN
        }

    /** Never an episode: it follows its season. */
    fun supportsKeepForever(type: ItemType): Boolean =
        type == ItemType.MOVIE || type == ItemType.SERIES || type == ItemType.SEASON

    /** The same 32 lowercase hex digits whatever the spelling of the id. */
    fun normalizeId(id: String): String = id.replace("-", "").lowercase()

    /** Which batch entries apply to at least one of [itemIds]; none when the account may not change them. */
    fun options(
        states: KeepForeverStates?,
        itemIds: Collection<String>,
    ): KeepForeverOptions {
        if (states == null || !states.canChange) return KeepForeverOptions.None
        val changeable = itemIds.mapNotNull(states::flagOf).filterNot { it.inherited }
        return KeepForeverOptions(keep = changeable.any { !it.kept }, release = changeable.any { it.kept })
    }

    /** The titles among [itemIds] a batch keep (or release) would change: known, not inherited, not there yet. */
    fun batchTargets(
        states: KeepForeverStates,
        itemIds: Collection<String>,
        keep: Boolean,
    ): List<String> =
        itemIds.filter { id ->
            val flag = states.flagOf(id)
            flag != null && !flag.inherited && flag.kept != keep
        }

    /** A failed "Keep it": a 409 or a vanished notice is "no longer leaving"; otherwise as [changeFailure]. */
    fun keepFailure(error: AppError): PruneFailure =
        when {
            error is AppError.NotFound -> PruneFailure.NO_LONGER_LEAVING
            error is AppError.Server && error.statusCode == HTTP_CONFLICT -> PruneFailure.NO_LONGER_LEAVING
            else -> changeFailure(error)
        }

    /** A failed change: retrying helps only when the server did not answer, or answered that it could not now. */
    fun changeFailure(error: AppError): PruneFailure =
        when (error) {
            is AppError.Network -> PruneFailure.RETRYABLE
            is AppError.Server -> if (error.statusCode.isTransient()) PruneFailure.RETRYABLE else PruneFailure.REFUSED
            else -> PruneFailure.REFUSED
        }

    private fun Int?.isTransient(): Boolean =
        this == null ||
            this >= HTTP_SERVER_ERROR ||
            this == HTTP_CLIENT_TIMEOUT ||
            this == HTTP_TOO_MANY_REQUESTS
}
