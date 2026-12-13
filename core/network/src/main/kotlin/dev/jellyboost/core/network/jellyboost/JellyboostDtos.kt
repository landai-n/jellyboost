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
