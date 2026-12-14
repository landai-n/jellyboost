package dev.jellyboost.player.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Draws nothing: the `oss` build has no Cast stack, and `CastRouteButton` returns before reaching
 * this while its state is unavailable, which in this flavor is always. Kept so `src/main/` compiles
 * against one signature in both flavors.
 */
@Suppress("UnusedParameter")
@Composable
internal fun MediaRouteButtonHost(
    description: String,
    modifier: Modifier = Modifier,
    drawNative: Boolean = true,
) = Unit
