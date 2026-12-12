package dev.jellyboost.feature.settings.languages

import androidx.compose.runtime.Immutable
import dev.jellyboost.core.network.languages.LanguageCulture
import java.text.Collator
import java.util.Locale

/**
 * One language a picker offers.
 *
 * @property code the two-letter code the languages settings store.
 * @property threeLetterCode ISO 639-2, what the stock audio and subtitle preferences hold; `null` when the
 *   server does not know one.
 * @property name in the device's language.
 */
@Immutable
internal data class LanguageOption(
    val code: String,
    val threeLetterCode: String?,
    val name: String,
)

/**
 * One option per two-letter language (the server lists some once per region; the first listing wins), named in
 * [locale] and sorted by that name the way [locale] sorts.
 */
internal fun languageOptions(
    cultures: List<LanguageCulture>,
    locale: Locale,
): List<LanguageOption> {
    val collator = Collator.getInstance(locale)
    return cultures
        .distinctBy { it.twoLetterCode.lowercase() }
        .map { culture ->
            LanguageOption(
                code = culture.twoLetterCode,
                threeLetterCode = culture.threeLetterCode,
                name = languageName(culture.twoLetterCode, locale, fallback = culture.displayName),
            )
        }.sortedWith(compareBy(collator) { it.name })
}

/**
 * [code]'s language named in [locale] and capitalised the way [locale] capitalises, so "français" heads a list
 * as "Français". A code the device cannot name comes back as [fallback] (the server's English name), else as
 * itself. A region (`pt-BR`) is ignored: the settings store languages, not dialects.
 */
internal fun languageName(
    code: String,
    locale: Locale,
    fallback: String? = null,
): String {
    val base = baseLanguage(code)
    val name = Locale.forLanguageTag(base).getDisplayLanguage(locale)
    if (name.isBlank() || name.equals(base, ignoreCase = true)) return fallback ?: code
    return name.replaceFirstChar { it.titlecase(locale) }
}

/** The two-letter language of a tag: `fr-CA`, `pt_BR`, `EN` → `fr`, `pt`, `en`. */
internal fun baseLanguage(tag: String): String = tag.substringBefore('-').substringBefore('_').lowercase()

/** Whether [option] matches what was typed in "Find a language": its name or its code, ignoring case. */
internal fun LanguageOption.matches(
    filter: String,
    locale: Locale,
): Boolean {
    val wanted = filter.trim()
    if (wanted.isEmpty()) return true
    return name.lowercase(locale).contains(wanted.lowercase(locale)) || code.equals(wanted, ignoreCase = true)
}
