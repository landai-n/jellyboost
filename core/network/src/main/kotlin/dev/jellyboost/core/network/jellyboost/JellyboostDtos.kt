package dev.jellyboost.core.network.jellyboost

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Unknown keys are ignored so a server that grows a field does not break the app; a missing optional field
 * takes its default.
 */
internal val JellyboostJson: Json =
    Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

/**
 * `GET /Jellyboost/Languages/Users/{userId}`. [metadataLanguage] `null` means "the library's language".
 *
 * The two lists have no default: the fork always sends both, and the capability probe relies on a body
 * without them failing to decode, so that a proxy's `{}` is never taken for the fork.
 */
@Serializable
internal data class JellyboostUserLanguagesDto(
    val metadataLanguage: String? = null,
    val understoodLanguages: List<String>,
    val libraryLanguages: List<String>,
)

/**
 * `POST /Jellyboost/Languages/Users/{userId}`, PascalCase like jellyfin-web sends it. [metadataLanguage] `null`
 * goes out as an explicit `null`: the library's language.
 */
@Serializable
internal data class JellyboostUserLanguagesUpdateDto(
    @SerialName("MetadataLanguage") val metadataLanguage: String?,
    @SerialName("UnderstoodLanguages") val understoodLanguages: List<String>,
)

/** Request bodies only: unlike [JellyboostJson] it writes nulls. */
internal val JellyboostRequestJson: Json = Json { explicitNulls = true }

/**
 * A notice of `GET /Jellyboost/Prune/Notices` and the keep routes. [pruneAt] is the server's UTC timestamp, with or
 * without its `Z` (a `DateTime` of unspecified kind is written without one).
 */
@Serializable
internal data class JellyboostPruneNoticeDto(
    val id: String,
    val kind: String,
    val itemId: String,
    val seriesId: String? = null,
    val title: String,
    val seriesName: String? = null,
    val seasonNumber: Int? = null,
    val pruneAt: String,
    val state: String,
    val canKeep: Boolean = false,
    val canKeepForever: Boolean = false,
    val resolvedAt: String? = null,
    val resolvedByName: String? = null,
)

@Serializable
internal data class JellyboostPruneNoticesDto(
    val canKeep: Boolean = false,
    val notices: List<JellyboostPruneNoticeDto> = emptyList(),
)

@Serializable
internal data class JellyboostPruneKeepResultDto(
    val kept: JellyboostPruneNoticeDto,
    val replacements: List<JellyboostPruneNoticeDto> = emptyList(),
)

/** `…/Prune/KeepForever/{itemId}` (GET, POST, DELETE). */
@Serializable
internal data class JellyboostPruneKeepForeverStateDto(
    val itemId: String,
    val enabled: Boolean = false,
    val kept: Boolean = false,
    val inherited: Boolean = false,
    val canChange: Boolean = false,
    val keptAt: String? = null,
    val keptByName: String? = null,
)

@Serializable
internal data class JellyboostPruneKeepForeverFlagDto(
    val kept: Boolean = false,
    val inherited: Boolean = false,
)

/** `POST …/Prune/KeepForever/States`: [kept] is keyed by 32 lowercase hex digits. */
@Serializable
internal data class JellyboostPruneKeepForeverStatesDto(
    val canChange: Boolean = false,
    val enabled: Boolean = false,
    val kept: Map<String, JellyboostPruneKeepForeverFlagDto> = emptyMap(),
)

@Serializable
internal data class JellyboostPruneKeepForeverStatesRequestDto(
    @SerialName("ItemIds") val itemIds: List<String>,
)

/** `GET /Jellyboost/Releases/{itemId}` and the item a search answers with. */
@Serializable
internal data class JellyboostReleasesItemDto(
    val itemId: String,
    val fileCount: Int = 0,
    val archivedCount: Int = 0,
    val source: String = "none",
    val ladder: String = "standard",
    val ladderLanguage: String? = null,
    val dubLanguages: List<String>? = null,
    val subLanguages: List<String>? = null,
    val betterTiers: List<Int> = emptyList(),
    val summary: JellyboostReleasesSummaryDto = JellyboostReleasesSummaryDto(),
    val preparing: JellyboostReleasesPreparingDto? = null,
    val items: List<JellyboostReleasesTierDto> = emptyList(),
)

/** [byTier] is keyed "1" to "6". */
@Serializable
internal data class JellyboostReleasesSummaryDto(
    val known: Int = 0,
    val unknown: Int = 0,
    val worstTier: Int? = null,
    val canImprove: Boolean = false,
    val activeWalks: Int = 0,
    val byTier: Map<String, Int> = emptyMap(),
)

@Serializable
internal data class JellyboostReleasesPreparingDto(
    val phase: String = "",
    val files: Int = 0,
    val filesReady: Int = 0,
)

@Serializable
internal data class JellyboostReleasesTierDto(
    val kind: String = "",
    val title: String? = null,
    val tier: Int? = null,
    val effectiveTier: Int? = null,
    val dubStatus: String? = null,
    val walk: JellyboostReleasesWalkDto? = null,
)

@Serializable
internal data class JellyboostReleasesWalkDto(
    val id: Long = 0,
    val status: String = "",
    val active: Boolean = false,
    val startTier: Int? = null,
    val currentTier: Int? = null,
    val progress: Double? = null,
)

/** `POST /Jellyboost/Releases/{itemId}/Search`. */
@Serializable
internal data class JellyboostReleasesSearchDto(
    val started: Int = 0,
    val alreadyRunning: Int = 0,
    val nothingBetter: Int = 0,
    val item: JellyboostReleasesItemDto,
)

/** `DELETE /Jellyboost/Releases/{itemId}/Search`. */
@Serializable
internal data class JellyboostReleasesCancelDto(
    val cancelled: Int = 0,
)

/** `POST /Jellyboost/Releases/{itemId}/OutOfSync`: each thing put back, [status] reverted, reverting or dry-run. */
@Serializable
internal data class JellyboostReleasesRevertDto(
    val reverted: List<JellyboostReleasesRevertedDto>? = null,
)

@Serializable
internal data class JellyboostReleasesRevertedDto(
    val kind: String = "",
    val language: String? = null,
    val status: String = "",
)

/** `GET /Jellyboost/Discover/Missing/{itemId}`. */
@Serializable
internal data class JellyboostMissingDto(
    val canRequest: Boolean = false,
    val episodesKnown: Boolean = false,
    val seasons: List<JellyboostMissingSeasonDto> = emptyList(),
)

@Serializable
internal data class JellyboostMissingSeasonDto(
    val seasonNumber: Int,
    val name: String? = null,
    val episodeCount: Int = 0,
    val missingCount: Int = 0,
    val state: String = "",
    val progress: Double? = null,
    val episodes: List<JellyboostMissingEpisodeDto>? = null,
)

/** [airDate] is an ISO date (`2025-10-08`), `null` when TMDB has none. */
@Serializable
internal data class JellyboostMissingEpisodeDto(
    val season: Int,
    val episode: Int,
    val name: String? = null,
    val airDate: String? = null,
    val state: String = "",
    val progress: Double? = null,
)

/** `POST /Jellyboost/Discover/Missing/{itemId}/Request`, camelCase as the server's own property names. */
@Serializable
internal data class JellyboostMissingRequestDto(
    val seasons: List<Int>,
    val episodes: List<JellyboostMissingEpisodeRefDto>,
)

@Serializable
internal data class JellyboostMissingEpisodeRefDto(
    val season: Int,
    val episode: Int,
)

/** The `{message}` answer of the Discover routes. */
@Serializable
internal data class JellyboostMessageDto(
    val message: String? = null,
)

/** `GET /Jellyboost/Discover/Rows`: the configured rows, the services, the home options and the caller's rights. */
@Serializable
internal data class JellyboostDiscoverRowsDto(
    val rows: List<JellyboostDiscoverRowDto> = emptyList(),
    val services: List<JellyboostDiscoverServiceDto> = emptyList(),
    val home: JellyboostDiscoverHomeDto = JellyboostDiscoverHomeDto(),
    val canRequest: Boolean = false,
    val recommendations: Boolean = false,
)

/** [kind] `top10`, `new`, `recent` or `popular`; [mediaType] `all`, `movie` or `tv`. */
@Serializable
internal data class JellyboostDiscoverRowDto(
    val id: String,
    val kind: String = "",
    val providerId: Int = 0,
    val providerName: String = "",
    val mediaType: String = "all",
)

/** [logoPath] is a TMDB image path (`/abc.png`). */
@Serializable
internal data class JellyboostDiscoverServiceDto(
    val providerId: Int,
    val name: String = "",
    val logoPath: String? = null,
)

/** [position] `-1` is after every home section, `N` after section N. */
@Serializable
internal data class JellyboostDiscoverHomeDto(
    val show: Boolean = false,
    val position: Int = -1,
    val recommendations: Boolean = false,
)

/** A page of titles: a row, the catalogue, a search, the recommendations. [week] is an ISO date on a Top 10. */
@Serializable
internal data class JellyboostDiscoverPageDto(
    val items: List<JellyboostDiscoverItemDto> = emptyList(),
    val page: Int = 1,
    val totalPages: Int = 1,
    val week: String? = null,
)

/** One TMDB title. [jellyfinId] and [posterImageTag] only when the library has it; [status] absent reads missing. */
@Serializable
internal data class JellyboostDiscoverItemDto(
    val tmdbId: Int,
    val mediaType: String,
    val title: String = "",
    val year: Int? = null,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val overview: String? = null,
    val voteAverage: Double? = null,
    val popularity: Double = 0.0,
    val rank: Int? = null,
    val status: String = "missing",
    val jellyfinId: String? = null,
    val posterImageTag: String? = null,
    val download: JellyboostDiscoverDownloadDto? = null,
    val request: JellyboostDiscoverRequestInfoDto? = null,
    val because: String? = null,
    val becauseFavorite: Boolean = false,
)

/** Every download of a title summed up, with the downloads themselves in [entries]. [eta] is a UTC timestamp. */
@Serializable
internal data class JellyboostDiscoverDownloadDto(
    val title: String? = null,
    val status: String = "queued",
    val progress: Double = 0.0,
    val size: Long = 0,
    val sizeLeft: Long = 0,
    val eta: String? = null,
    val seasons: List<Int> = emptyList(),
    val episodes: Int = 0,
    val entries: List<JellyboostDiscoverDownloadEntryDto> = emptyList(),
)

@Serializable
internal data class JellyboostDiscoverDownloadEntryDto(
    val title: String? = null,
    val status: String = "queued",
    val progress: Double = 0.0,
    val size: Long = 0,
    val sizeLeft: Long = 0,
    val eta: String? = null,
    val seasons: List<Int> = emptyList(),
    val episodes: Int = 0,
)

/** [state] `unreleased`, `searching` or `notFound`; [requestedAt] a UTC timestamp. */
@Serializable
internal data class JellyboostDiscoverRequestInfoDto(
    val state: String = "searching",
    val requestedAt: String? = null,
    val requestedBy: String? = null,
    val seasons: List<Int> = emptyList(),
)

/** `GET /Jellyboost/Discover/Live`: [statuses] maps `available`/`partial`/`requested` to `movie:123` keys. */
@Serializable
internal data class JellyboostLiveDiscoverDto(
    val downloads: List<JellyboostDiscoverItemDto> = emptyList(),
    val requests: List<JellyboostDiscoverItemDto> = emptyList(),
    val statuses: Map<String, List<String>> = emptyMap(),
)

@Serializable
internal data class JellyboostDiscoverGenreDto(
    val id: Int,
    val name: String = "",
)

/** `GET /Jellyboost/Discover/Details/{type}/{tmdbId}`. [runtime] in minutes; [seasons] never holds season 0. */
@Serializable
internal data class JellyboostDiscoverDetailsDto(
    val item: JellyboostDiscoverItemDto,
    val tagline: String? = null,
    val genres: List<String> = emptyList(),
    val runtime: Int? = null,
    val providers: List<String> = emptyList(),
    val seasons: List<JellyboostDiscoverSeasonDto> = emptyList(),
)

@Serializable
internal data class JellyboostDiscoverSeasonDto(
    val seasonNumber: Int,
    val name: String? = null,
    val episodeCount: Int = 0,
    val status: String = "missing",
)

/** `POST …/Discover/Request` and `POST …/Discover/Search`; [seasons] `null` asks for every season. */
@Serializable
internal data class JellyboostDiscoverRequestDto(
    val mediaType: String,
    val tmdbId: Int,
    val seasons: List<Int>?,
)

/** `GET /Jellyboost/Discover/Trailer/{type}/{tmdbId}`: `{}` when TMDB knows no trailer for the title. */
@Serializable
internal data class JellyboostDiscoverTrailerDto(
    val youTubeId: String? = null,
)
