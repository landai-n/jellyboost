package dev.jellyboost.feature.settings.languages

import androidx.compose.runtime.Immutable
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.network.languages.LanguagesState
import java.net.HttpURLConnection

/**
 * The Languages hub row and page. Absent (a `null` of this) on any server that is not a Jellyboost one.
 *
 * @property known whether the server's values have been read; offline they stay as last read.
 */
@Immutable
data class LanguagesUiState(
    val metadataLanguage: String? = null,
    val understoodLanguages: List<String> = emptyList(),
    val libraryLanguages: List<String> = emptyList(),
    val known: Boolean = false,
    val status: LanguagesStatus = LanguagesStatus.READY,
    val offer: TrackOfferUiState? = null,
)

enum class LanguagesStatus {
    READY,
    LOADING,
    LOAD_FAILED,

    /** Saved values stay known; nothing can be changed until the server is reachable. */
    OFFLINE,
}

/**
 * The question asked after a new metadata language was saved.
 *
 * @property language the two-letter code of the saved language, named at draw time.
 */
@Immutable
data class TrackOfferUiState(
    val language: String,
    val audio: Boolean,
    val subtitles: Boolean,
    val saving: Boolean = false,
    val failure: SaveFailure? = null,
)

enum class SaveFailure {
    /** No answer, 5xx, 408, 429: the same request may work later. */
    TRANSIENT,

    /** The server refused it (4xx): sending it again would get the same answer. */
    PERMANENT,
}

/**
 * How a failed save reads to the user. `null` for a 404: the routes are gone and the surface disappears, which is
 * the whole answer.
 */
internal fun AppError.saveFailure(): SaveFailure? =
    when (this) {
        is AppError.NotFound -> null
        is AppError.Network -> SaveFailure.TRANSIENT
        is AppError.Server ->
            if (statusCode.isTransientStatus()) SaveFailure.TRANSIENT else SaveFailure.PERMANENT

        is AppError.Unauthorized,
        is AppError.ServerResolution,
        is AppError.Storage,
        is AppError.Unknown,
        -> SaveFailure.PERMANENT
    }

private fun Int?.isTransientStatus(): Boolean =
    this == null ||
        this >= HttpURLConnection.HTTP_INTERNAL_ERROR ||
        this == HttpURLConnection.HTTP_CLIENT_TIMEOUT ||
        this == HTTP_TOO_MANY_REQUESTS

private const val HTTP_TOO_MANY_REQUESTS = 429

internal fun LanguagesState.toUiState(offer: TrackOfferUiState?): LanguagesUiState? =
    when (this) {
        LanguagesState.Absent, LanguagesState.Unknown -> null
        is LanguagesState.Available ->
            LanguagesUiState(
                metadataLanguage = settings?.metadataLanguage,
                understoodLanguages = settings?.understoodLanguages.orEmpty(),
                libraryLanguages = settings?.libraryLanguages.orEmpty(),
                known = settings != null,
                status =
                    when {
                        !online -> LanguagesStatus.OFFLINE
                        settings != null -> LanguagesStatus.READY
                        loadFailed -> LanguagesStatus.LOAD_FAILED
                        else -> LanguagesStatus.LOADING
                    },
                offer = offer,
            )
    }
