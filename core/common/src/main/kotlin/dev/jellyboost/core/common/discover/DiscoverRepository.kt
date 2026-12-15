package dev.jellyboost.core.common.discover

import dev.jellyboost.core.common.AppResult
import kotlinx.coroutines.flow.StateFlow

/**
 * The fork's Discover: what streams where, what the library has, and asking for what it does not. An acquisition
 * feature: nothing is ever sent in a distribution without acquisition features, nor while [meta] is `null`.
 *
 * Every read answers for the signed-in session only; one made while Discover is absent fails with
 * [dev.jellyboost.core.common.AppError.NotFound] without being sent.
 */
interface DiscoverRepository {
    /**
     * Discover as the server set it up for this account. `null` while it is absent: a distribution without
     * acquisition features, no session, a stock server, a Jellyboost server without Discover (404) or with Discover
     * not set up (503), offline, or before the first answer.
     */
    val meta: StateFlow<DiscoverMeta?>

    /** One page of a configured row; [type] `null` keeps both media types. */
    suspend fun row(
        rowId: String,
        page: Int,
        type: DiscoverMediaType?,
    ): AppResult<DiscoverPage>

    /** Downloads in progress, requests not downloading yet, and the status of every title that is not missing. */
    suspend fun live(): AppResult<DiscoverLive>

    /** A service's whole catalogue, [page] 1 to [MAX_CATALOG_PAGE]; [genre] `null` for every genre. */
    @Suppress("LongParameterList")
    suspend fun catalog(
        providerId: Int,
        type: DiscoverMediaType,
        sort: DiscoverSort,
        genre: Int?,
        page: Int,
    ): AppResult<DiscoverPage>

    /** Titles matching [query] (at most [MAX_QUERY_LENGTH] characters) on every service. */
    suspend fun search(
        query: String,
        type: DiscoverMediaType,
        page: Int,
    ): AppResult<DiscoverPage>

    suspend fun genres(type: DiscoverMediaType): AppResult<List<DiscoverGenre>>

    suspend fun details(
        type: DiscoverMediaType,
        tmdbId: Int,
    ): AppResult<DiscoverDetails>

    /** The title's trailer as a YouTube video id; `null` when the server knows none (it answers `{}`). */
    suspend fun trailer(
        type: DiscoverMediaType,
        tmdbId: Int,
    ): AppResult<String?>

    /**
     * "Recommended for you" from the account's own watch history. [owned] titles of the library (the home row),
     * else titles not in it (Discover); [type] `null` for both media types. One page.
     */
    suspend fun recommendations(
        type: DiscoverMediaType?,
        owned: Boolean,
    ): AppResult<DiscoverPage>

    /** Asks for a title; [seasons] `null` or empty asks for a series' every season, and is ignored for a movie. */
    suspend fun request(
        type: DiscoverMediaType,
        tmdbId: Int,
        seasons: List<Int>?,
    ): DiscoverRequestOutcome

    /** Searches again for a requested title not found yet; [seasons] as for [request]. */
    suspend fun searchAgain(
        type: DiscoverMediaType,
        tmdbId: Int,
        seasons: List<Int>?,
    ): DiscoverRequestOutcome

    companion object {
        const val MAX_CATALOG_PAGE = 500
        const val MAX_QUERY_LENGTH = 200
    }
}

sealed interface DiscoverRequestOutcome {
    data object Sent : DiscoverRequestOutcome

    /**
     * Not asked for. [serverMessage] is the server's own sentence when it gave one, shown as it is.
     *
     * @property transient trying again later may work (no answer, 5xx other than 503's "not set up").
     */
    data class Refused(
        val reason: DiscoverRefusal,
        val serverMessage: String?,
        val transient: Boolean,
    ) : DiscoverRequestOutcome
}

enum class DiscoverRefusal {
    /** 403: the account may not request titles. */
    NOT_ALLOWED,

    /** 409: already there, already asked for, or not waiting for a download. */
    CONFLICT,

    /** 503: requests are not set up on the server, or its grab service is down. */
    UNAVAILABLE,

    /** No answer, another 4xx or 5xx, or Discover absent. */
    FAILED,
}
