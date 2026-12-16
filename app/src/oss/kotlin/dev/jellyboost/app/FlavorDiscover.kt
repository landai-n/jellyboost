package dev.jellyboost.app

import androidx.compose.runtime.Composable
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import dev.jellyboost.core.common.Routes
import dev.jellyboost.core.ui.discover.DiscoverSlots
import dev.jellyboost.feature.discover.discoverDestination
import dev.jellyboost.feature.discover.rememberDiscoverAvailable
import dev.jellyboost.feature.discover.rememberDiscoverSlots

/** `oss` and `full`: Discover, from `:feature:discover`. */
internal object FlavorDiscover : DiscoverFlavor {
    override val available: Boolean = true

    @Composable
    override fun rememberTabShown(currentDestination: NavDestination?): Boolean =
        rememberDiscoverAvailable() || currentDestination?.hasRoute<Routes.Discover>() == true

    override fun NavGraphBuilder.register(onOpenItem: (jellyfinId: String) -> Unit) = discoverDestination(onOpenItem)

    @Composable
    override fun rememberSlots(
        onOpenDiscover: () -> Unit,
        onOpenItem: (jellyfinId: String) -> Unit,
    ): DiscoverSlots = rememberDiscoverSlots(onOpenDiscover = onOpenDiscover, onOpenItem = onOpenItem)
}
