package dev.jellyboost.core.network.languages

/**
 * One account's languages as its server holds them.
 *
 * @property metadataLanguage `null` for the library's own language.
 * @property understoodLanguages in the order they were ticked.
 * @property libraryLanguages the languages the libraries (and the server) were set up in; read only.
 */
data class UserLanguageSettings(
    val metadataLanguage: String?,
    val understoodLanguages: List<String>,
    val libraryLanguages: List<String>,
)

/** What the languages settings can draw for the signed-in account. */
sealed interface LanguagesState {
    /**
     * Signed out, or not known yet whether the server is a Jellyboost one: nothing to draw, but a surface already
     * on screen stays, since the answer may still be yes.
     */
    data object Unknown : LanguagesState

    /**
     * A stock server, or the routes answered 404 this session: nothing to draw, nothing went wrong, and a surface
     * on screen leaves.
     */
    data object Absent : LanguagesState

    /**
     * A Jellyboost server.
     *
     * @property settings `null` until the first read answers; kept while offline.
     * @property online whether a change could be sent now.
     * @property loadFailed the read was refused for good this session (not a network failure, which is retried).
     */
    data class Available(
        val settings: UserLanguageSettings?,
        val online: Boolean,
        val loadFailed: Boolean = false,
    ) : LanguagesState
}

/**
 * A language the server knows (`/Localization/Cultures`). The server lists some languages more than once (one
 * per region); [twoLetterCode] is what the languages settings store.
 *
 * @property threeLetterCode ISO 639-2 (`fre`): what the stock audio and subtitle preferences hold.
 */
data class LanguageCulture(
    val twoLetterCode: String,
    val threeLetterCode: String?,
    val displayName: String,
)

/**
 * The stock audio and subtitle language preferences of the account (ISO 639-2 codes); `null` or blank is "none".
 */
data class TrackLanguagePreferences(
    val audio: String?,
    val subtitles: String?,
)
