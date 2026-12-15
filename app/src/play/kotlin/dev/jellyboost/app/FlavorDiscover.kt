package dev.jellyboost.app

import androidx.compose.runtime.Composable
import androidx.navigation.NavDestination
import androidx.navigation.NavGraphBuilder
import dev.jellyboost.core.ui.discover.DiscoverSlots
import dev.jellyboost.core.ui.discover.NoDiscoverSlots

/** `play`: no Discover. No tab, no destination, and slots that draw nothing. */
internal object FlavorDiscover : DiscoverFlavor {
    override val available: Boolean = false

    @Composable
    override fun rememberTabShown(currentDestination: NavDestination?): Boolean = false

    override fun NavGraphBuilder.register(onOpenItem: (jellyfinId: String) -> Unit) = Unit

    @Composable
    override fun rememberSlots(
        onOpenDiscover: () -> Unit,
        onOpenItem: (jellyfinId: String) -> Unit,
    ): DiscoverSlots = NoDiscoverSlots
}
