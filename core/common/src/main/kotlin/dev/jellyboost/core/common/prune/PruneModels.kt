package dev.jellyboost.core.common.prune

enum class LeavingKind { MOVIE, SEASON }

/**
 * A title announced as leaving the server because storage runs low, still waiting for its date.
 *
 * @property title the server's title in the account's metadata language; for a season it ends with the season
 *   ("The Show S02"), so [displayTitle] names the series instead.
 * @property canKeep the server lets this account press "Keep it" on this notice now.
 * @property canKeepForever the server lets this account keep it forever, and it is not kept forever yet.
 */
data class LeavingNotice(
    val id: String,
    val kind: LeavingKind,
    val itemId: String,
    val seriesId: String?,
    val title: String,
    val seriesName: String?,
    val seasonNumber: Int?,
    val pruneAtEpochMillis: Long,
    val canKeep: Boolean,
    val canKeepForever: Boolean,
) {
    val displayTitle: String
        get() = if (kind == LeavingKind.SEASON) seriesName ?: title else title
}

/** What the leaving surfaces can draw for the signed-in account. */
sealed interface LeavingState {
    /** Signed out, or not known yet whether the server is a Jellyboost one: draw nothing, keep what is drawn. */
    data object Unknown : LeavingState

    /** A stock server, or the routes answered 404 this session: draw nothing, and what is drawn leaves. */
    data object Absent : LeavingState

    /**
     * A Jellyboost server.
     *
     * @property canKeep this account may keep titles (the server decides again on every change).
     * @property notices pending only, soonest first; the last ones read this session while offline.
     * @property online whether a change could be sent now.
     * @property loaded the notices were read at least once this session.
     */
    data class Available(
        val canKeep: Boolean,
        val notices: List<LeavingNotice>,
        val online: Boolean,
        val loaded: Boolean,
    ) : LeavingState
}

/**
 * Where one title stands with "Keep forever". [itemId] is the title the flag lives on: an episode answers for its
 * season.
 *
 * @property inherited kept only through its series: released by releasing the series.
 * @property canChange this account may change it (not the title's state).
 * @property enabled whether automatic pruning is switched on at all; the toggle shows either way.
 */
data class KeepForeverState(
    val itemId: String,
    val kept: Boolean,
    val inherited: Boolean,
    val canChange: Boolean,
    val enabled: Boolean,
)

/**
 * A change's answer. [byThisCall] is `false` when the server found the change already made — by someone else, or
 * earlier — so an Undo would revert what this call did not do.
 */
data class PruneChange<out T>(
    val value: T,
    val byThisCall: Boolean,
)

data class KeepForeverFlag(
    val kept: Boolean,
    val inherited: Boolean,
)

/**
 * Many titles at once. [flags] is keyed by [PruneRules.normalizeId]; titles the account cannot see, episodes and
 * unknown ids are absent from it.
 */
data class KeepForeverStates(
    val canChange: Boolean,
    val enabled: Boolean,
    val flags: Map<String, KeepForeverFlag>,
) {
    fun flagOf(itemId: String): KeepForeverFlag? = flags[PruneRules.normalizeId(itemId)]
}

/** What the detail page draws for "Keep forever". */
enum class KeepForeverView { HIDDEN, TOGGLE, LABEL }

/** Which of the two batch entries apply to at least one selected title. */
data class KeepForeverOptions(
    val keep: Boolean,
    val release: Boolean,
) {
    val any: Boolean get() = keep || release

    companion object {
        val None = KeepForeverOptions(keep = false, release = false)
    }
}

/** How a failed keep or keep-forever change reads to the person who asked. */
enum class PruneFailure {
    /** The server's 409 (or the notice is gone): the title is no longer leaving. Retrying cannot help. */
    NO_LONGER_LEAVING,

    /** No answer, a 5xx, 408 or 429: retrying may help. */
    RETRYABLE,

    /** Any other refusal (403 and the other 4xx): retrying gets the same answer. */
    REFUSED,
}
