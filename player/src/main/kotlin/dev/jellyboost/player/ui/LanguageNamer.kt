package dev.jellyboost.player.ui

import android.icu.text.LocaleDisplayNames
import android.icu.util.ULocale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import java.util.Locale

/**
 * Names a language code in the interface language: "fr" → "French", "fr-CA" → "Canadian French" (dialect names,
 * which `java.util.Locale` cannot produce). A code ICU cannot name comes back as itself.
 */
internal class LanguageNamer(
    private val locale: Locale,
) {
    private val names =
        LocaleDisplayNames.getInstance(
            ULocale.forLocale(locale),
            LocaleDisplayNames.DialectHandling.DIALECT_NAMES,
        )

    fun name(code: String): String {
        val name = names.localeDisplayName(ULocale.forLanguageTag(code))
        if (name.isNullOrBlank() || name.equals(code, ignoreCase = true)) return code
        return name.replaceFirstChar { it.titlecase(locale) }
    }
}

@Composable
internal fun rememberLanguageNamer(): (String) -> String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { LanguageNamer(locale)::name }
}
