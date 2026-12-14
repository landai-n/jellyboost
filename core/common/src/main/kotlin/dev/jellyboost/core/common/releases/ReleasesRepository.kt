package dev.jellyboost.core.common.releases

import dev.jellyboost.core.common.AppResult
import kotlinx.coroutines.flow.StateFlow

/**
 * "Better version" (the fork's Releases routes, and its search) and "Out of sync" — routes only a Jellyboost server
 * answers. Nothing here sends a request unless [available] reads `true` for the signed-in session; the search
 * routes (reading, starting and stopping a search) also send nothing in a distribution without acquisition
 * features.
 */
interface ReleasesRepository {
    /** The signed-in account's server is a Jellyboost one. `false` while unknown and on a stock server. */
    val available: StateFlow<Boolean>

    /**
     * What is known about [itemId]'s copies. `null` when there is nothing to show: not a Jellyboost server, an
     * account the server does not let search (401/403), an item it does not rank (404), or a grab service that is
     * not set up or down (503) — none of which is an error to the page.
     */
    suspend fun releases(itemId: String): AppResult<ReleasesItem?>

    /** Starts the search for a better version; the answer's item is the new state, at once. */
    suspend fun search(itemId: String): AppResult<ReleasesSearch>

    /** Stops the running searches; the files stay as they are. */
    suspend fun stopSearch(itemId: String): AppResult<Unit>

    /** "Out of sync": puts back what Jellyboost added to [itemId]'s file. Never fails: the outcome says how it went. */
    suspend fun outOfSync(itemId: String): OutOfSyncOutcome

    /**
     * The languages the signed-in person reads, as ISO 639-1 codes (`LanguageCodes.personLanguages`); empty when
     * none is set or they cannot be read now.
     */
    suspend fun personLanguages(): List<String>
}

/** The answer to starting a search: [item] already shows it running. */
data class ReleasesSearch(
    val item: ReleasesItem,
    val started: Int,
    val alreadyRunning: Int,
    val nothingBetter: Int,
)

/** What "Out of sync" did, in the words the snackbar uses. */
enum class OutOfSyncOutcome {
    /** Removed (or, on a server in dry-run, would have been). */
    REMOVED,

    /** The file from before is being put back; it takes a few minutes. */
    REVERTING,

    /** Jellyboost added nothing to this file (404, or nothing it could undo). */
    NOTHING,

    /** No answer, or one that says nothing; nothing is known to have changed. */
    FAILED,
}

/**
 * The tiers of a movie, episode, season or series, as the server ranks its copies (`ReleasesItem`, camelCase).
 *
 * @property source live, snapshot, measured or none.
 * @property ladder standard, or the dub language the title is in (french, else an ISO 639-1 code).
 * @property dubLanguages the grab service's dub languages, most important first; `null` from older servers.
 * @property subLanguages its subtitle languages, the first one required; `null` from older servers.
 * @property betterTiers tiers better than the worst one, best first.
 */
data class ReleasesItem(
    val itemId: String,
    val fileCount: Int,
    val source: String,
    val ladder: String,
    val ladderLanguage: String? = null,
    val dubLanguages: List<String>? = null,
    val subLanguages: List<String>? = null,
    val betterTiers: List<Int> = emptyList(),
    val summary: Summary,
    val preparing: Preparing? = null,
    val files: List<File> = emptyList(),
) {
    /** @property byTier files per tier, keys 1 to 6. */
    data class Summary(
        val known: Int = 0,
        val unknown: Int = 0,
        val worstTier: Int? = null,
        val canImprove: Boolean = false,
        val activeWalks: Int = 0,
        val byTier: Map<Int, Int> = emptyMap(),
    )

    /** The search has been asked for and is getting its files ready (restoring, or waiting for the grab service). */
    data class Preparing(
        val phase: String,
        val files: Int,
        val filesReady: Int,
    )

    /**
     * One title's file (a movie, or an episode of a season or series).
     *
     * @property effectiveTier the tier relative to what exists; 1 best, `null` unknown.
     * @property dubStatus yes, none or unknown.
     */
    data class File(
        val kind: String,
        val title: String? = null,
        val tier: Int? = null,
        val effectiveTier: Int? = null,
        val dubStatus: String? = null,
        val walk: Walk? = null,
    )

    /**
     * A search for one file.
     *
     * @property status queued, searching, downloading, verifying, importing, done, exhausted, cancelled; anything
     *   else is a failure.
     * @property progress 0 to 100 while downloading.
     */
    data class Walk(
        val id: Long,
        val status: String,
        val active: Boolean,
        val startTier: Int? = null,
        val currentTier: Int? = null,
        val progress: Double? = null,
    )
}
