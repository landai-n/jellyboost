package dev.jellyboost.core.common.tracks

/**
 * One code per language, whatever a file or a setting spells it: kept rule for rule with the web fork's
 * `releases/tracks.ts` and `playback/trackMenu.ts`, so the server, the web and this app agree on what language a
 * track is in, and on which subtitles are forced.
 */
object LanguageCodes {
    /** "eng", "English", "fre" → "en", "en", "fr"; any other text lowercased; `null` for none or undetermined. */
    fun normalize(language: String?): String? {
        val key = language?.trim()?.lowercase().orEmpty()
        if (key.isEmpty() || key in UNKNOWN_LANGUAGES) return null
        return ALIASES[key] ?: key
    }

    /** "fre", "fr-CA", "French" → "fr"; "in" and "ind" → "id"; `null` for none or undetermined. */
    fun code(language: String?): String? {
        val code = normalize(language) ?: return null
        val base = code.split('-', '_').first()
        return ALIASES[base] ?: ISO_639_2[base] ?: base
    }

    /**
     * Flagged so, or titled so ("FR Forced", "Forcés"): it carries only the foreign lines, so it does not give the
     * file subtitles in its language.
     */
    fun isForcedSubtitle(
        isForced: Boolean,
        title: String?,
    ): Boolean = isForced || FORCED_TITLE.containsMatchIn(title.orEmpty())

    /** [languages] as codes, in order, each once, unknown ones dropped. */
    fun distinctCodes(languages: Iterable<String?>): List<String> = languages.mapNotNull(::code).distinct()

    /**
     * The languages a person reads: the languages they understand, else their audio preference, else their
     * subtitle preference, else their metadata language. Empty when none is set.
     */
    fun personLanguages(
        understood: List<String>?,
        audioPreference: String?,
        subtitlePreference: String?,
        metadataLanguage: String?,
    ): List<String> =
        sequenceOf(
            understood.orEmpty(),
            listOf(audioPreference),
            listOf(subtitlePreference),
            listOf(metadataLanguage),
        ).map(::distinctCodes).firstOrNull { it.isNotEmpty() }.orEmpty()

    private val UNKNOWN_LANGUAGES = setOf("und", "unknown", "mul", "zxx")

    private val FORCED_TITLE = Regex("forc", RegexOption.IGNORE_CASE)

    private val ALIASES =
        mapOf(
            "en" to "en",
            "eng" to "en",
            "english" to "en",
            "fr" to "fr",
            "fre" to "fr",
            "fra" to "fr",
            "french" to "fr",
            "fr-fr" to "fr",
            "fr-ca" to "fr",
            "fr-be" to "fr",
            "vff" to "fr",
            "vfq" to "fr",
            "de" to "de",
            "ger" to "de",
            "deu" to "de",
            "german" to "de",
            "es" to "es",
            "spa" to "es",
            "spanish" to "es",
            "it" to "it",
            "ita" to "it",
            "italian" to "it",
            "ja" to "ja",
            "jpn" to "ja",
            "japanese" to "ja",
            "ko" to "ko",
            "kor" to "ko",
            "korean" to "ko",
            // "in" is the withdrawn ISO 639-1 code some older files still carry.
            "id" to "id",
            "in" to "id",
            "ind" to "id",
            "indonesian" to "id",
            "bahasa indonesia" to "id",
        )

    private val ISO_639_2 =
        mapOf(
            "eng" to "en",
            "fre" to "fr",
            "fra" to "fr",
            "ger" to "de",
            "deu" to "de",
            "spa" to "es",
            "ita" to "it",
            "jpn" to "ja",
            "kor" to "ko",
            "por" to "pt",
            "dut" to "nl",
            "nld" to "nl",
            "chi" to "zh",
            "zho" to "zh",
            "rus" to "ru",
            "rum" to "ro",
            "ron" to "ro",
            "tha" to "th",
            "hin" to "hi",
            "swe" to "sv",
            "dan" to "da",
            "nor" to "no",
            "nob" to "nb",
            "fin" to "fi",
            "pol" to "pl",
            "tur" to "tr",
            "ara" to "ar",
            "heb" to "he",
            "gre" to "el",
            "ell" to "el",
            "cze" to "cs",
            "ces" to "cs",
            "hun" to "hu",
            "ukr" to "uk",
            "vie" to "vi",
            "ind" to "id",
            "per" to "fa",
            "fas" to "fa",
            "ice" to "is",
            "isl" to "is",
            "may" to "ms",
            "msa" to "ms",
        )
}
