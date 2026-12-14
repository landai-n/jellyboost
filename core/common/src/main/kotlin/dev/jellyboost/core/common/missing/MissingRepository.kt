package dev.jellyboost.core.common.missing

import dev.jellyboost.core.common.AppResult
import kotlinx.coroutines.flow.StateFlow
import java.time.LocalDate

/**
 * The seasons and episodes of a library series that Jellyfin does not have (the fork's Discover Missing routes),
 * and asking for them. Nothing is sent unless [available] reads `true` for the signed-in session; a request is
 * never sent in a distribution without acquisition features.
 */
interface MissingRepository {
    /** The signed-in account's server is a Jellyboost one. `false` while unknown and on a stock server. */
    val available: StateFlow<Boolean>

    /**
     * Where [itemId] (a series, or a season) stands. `null` when there is nothing to show: not a Jellyboost server,
     * or an answer of 401, 404, 502 or 503.
     */
    suspend fun missing(itemId: String): AppResult<MissingInfo?>

    /** Asks for whole [seasons] and single [episodes] of [itemId]. */
    suspend fun request(
        itemId: String,
        seasons: List<Int>,
        episodes: List<MissingInfo.EpisodeRef>,
    ): MissingRequestOutcome
}

/**
 * @property canRequest this account may ask for titles.
 * @property episodesKnown the grab service knows the episodes; else only whole seasons can be asked for.
 */
data class MissingInfo(
    val canRequest: Boolean,
    val episodesKnown: Boolean,
    val seasons: List<Season>,
) {
    /**
     * @property missingCount aired episodes that can be asked for.
     * @property progress 0 to 1 while downloading.
     * @property episodes only for a season asked about, and only when [episodesKnown].
     */
    data class Season(
        val seasonNumber: Int,
        val name: String?,
        val episodeCount: Int,
        val missingCount: Int,
        val state: MissingState,
        val progress: Float?,
        val episodes: List<Episode>?,
    )

    data class Episode(
        val season: Int,
        val episode: Int,
        val name: String?,
        val airDate: LocalDate?,
        val state: MissingState,
        val progress: Float?,
    )

    data class EpisodeRef(
        val season: Int,
        val episode: Int,
    )
}

/** Where a season or an episode stands next to what Jellyfin has. A state this app does not know reads [AVAILABLE]. */
enum class MissingState {
    AVAILABLE,
    PARTIAL,
    MISSING,
    UPCOMING,
    REQUESTED,
    DOWNLOADING,
}

sealed interface MissingRequestOutcome {
    data object Sent : MissingRequestOutcome

    /**
     * Not asked for. [message] is the server's own sentence when it gave one (403, 409); [transient] when trying
     * again later may work (no answer, 502, 503), rather than a refusal that will stand.
     */
    data class Refused(
        val message: String?,
        val transient: Boolean,
    ) : MissingRequestOutcome
}
