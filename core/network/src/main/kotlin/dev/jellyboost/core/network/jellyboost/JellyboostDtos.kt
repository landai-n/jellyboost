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

/** `GET /Jellyboost/Languages/Users/{userId}`. [metadataLanguage] `null` means "the library's language". */
@Serializable
internal data class JellyboostUserLanguagesDto(
    val metadataLanguage: String? = null,
    val understoodLanguages: List<String> = emptyList(),
    val libraryLanguages: List<String> = emptyList(),
)
