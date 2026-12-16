package dev.jellyboost.core.ui.discover

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

/**
 * Where Discover (an acquisition feature, `oss` and `full` only — DECISIONS 2026-12-14, 2026-12-16) draws inside
 * screens every distribution shares. `:app` provides the implementation from `:feature:discover` in those flavors;
 * everywhere else, the `play` build included, [NoDiscoverSlots] draws nothing and asks nothing. No shared module
 * names Discover's own code.
 */
@Stable
interface DiscoverSlots {
    /** Home's row of service tiles ("Discover ›"); a tile opens the Discover destination on that service. */
    @Composable
    fun HomeTiles(modifier: Modifier)

    /** Search's "Not in your library" and "Request other seasons" rows for [query]; may sit in a lazy item. */
    @Composable
    fun SearchRows(
        query: String,
        modifier: Modifier,
    )

    /**
     * The title sheet those rows open. Drawn by the screen itself, outside any lazy list: a sheet inside a lazy item
     * would be dismissed whenever the item left the viewport and pop back when it returned.
     */
    @Composable
    fun SearchSheet()
}

/** Draws nothing: the `play` build, previews, and any screen outside the app's own host. */
object NoDiscoverSlots : DiscoverSlots {
    @Composable
    override fun HomeTiles(modifier: Modifier) = Unit

    @Composable
    override fun SearchRows(
        query: String,
        modifier: Modifier,
    ) = Unit

    @Composable
    override fun SearchSheet() = Unit
}

val LocalDiscoverSlots = staticCompositionLocalOf<DiscoverSlots> { NoDiscoverSlots }
