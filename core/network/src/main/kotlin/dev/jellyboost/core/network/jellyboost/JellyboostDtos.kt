package dev.jellyboost.core.network.jellyboost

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
