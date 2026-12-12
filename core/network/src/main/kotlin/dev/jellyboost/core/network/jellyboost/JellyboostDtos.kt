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
