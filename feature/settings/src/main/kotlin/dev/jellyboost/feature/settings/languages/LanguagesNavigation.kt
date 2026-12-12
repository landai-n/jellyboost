package dev.jellyboost.feature.settings.languages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf

/** What the hosts of the Languages page hand in: where its two rows go. */
data class LanguagesNavigation(
    val onOpenLanguage: () -> Unit = {},
    val onOpenUnderstood: () -> Unit = {},
)

/**
 * A composition local for `AccountRoutes`' reason: only the Languages page reads it, and the default does nothing,
 * which is what the page sweeps, rendering bodies without a NavHost, get.
 */
internal val LocalLanguagesRoutes = staticCompositionLocalOf { LanguagesNavigation() }

@Composable
internal fun LanguagesRoutesScope(
    navigation: LanguagesNavigation,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalLanguagesRoutes provides navigation, content = content)
}
