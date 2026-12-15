package dev.jellyboost.app

import androidx.compose.runtime.Composable
import androidx.navigation.NavDestination
import androidx.navigation.NavGraphBuilder
import dev.jellyboost.core.ui.discover.DiscoverSlots

/**
 * What the distribution adds for Discover. Each flavor's source set has one `FlavorDiscover` object: `oss` reaches
 * `:feature:discover` (its only route in); `play` has no module to reach, and draws, registers and asks nothing.
 */
internal interface DiscoverFlavor {
    /** The graph holds [dev.jellyboost.core.common.Routes.Discover]. */
    val available: Boolean

    /** The Discover tab: while the session has Discover, and while on it (so it does not vanish under the finger). */
    @Composable
    fun rememberTabShown(currentDestination: NavDestination?): Boolean

    fun NavGraphBuilder.register(onOpenItem: (jellyfinId: String) -> Unit)

    @Composable
    fun rememberSlots(
        onOpenDiscover: () -> Unit,
        onOpenItem: (jellyfinId: String) -> Unit,
    ): DiscoverSlots
}
