package dev.jellyboost.player.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.ui.component.GlassIconSize
import dev.jellyboost.core.ui.component.GlassIconTint
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.GlassDefaults
import dev.jellyboost.core.ui.theme.glassSurface
import dev.jellyboost.player.R
import dev.jellyboost.player.cast.CastAvailability
import dev.jellyboost.player.cast.CastDeviceState
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * **Nothing is drawn, and no Play services class is touched, while [CastDeviceState.Unavailable]
 * holds** — the guard that lets the Play build ship to devices without them, and the whole of the
 * `oss` build, where it holds for good. Every GMS type sits in the `play` flavor's
 * [MediaRouteButtonHost], which such a device never calls.
 *
 * Every other state draws the same button, [CastDeviceState.NoDevices] included: it is one of a
 * cluster of equal-sized actions, and a button that comes and goes with what happens to be on the
 * network leaves a hole in that cluster. Tapping it with nothing discovered opens the chooser, which
 * says so itself. This also removes the old chicken-and-egg risk outright — an attached
 * `MediaRouteButton` is what registers the `MediaRouter` callback requesting route discovery, and it
 * is now attached unconditionally.
 *
 * @param size diameter of the glass circle; [modifier] carries the frame around it.
 * @param tint and [borderColor] travel with [surfaceTint]: drawn over the film frame this glyph is
 *   on something dark in both schemes, so it stops following the page's ink the way its neighbours
 *   in the player's top bar already do. Over page chrome the defaults are correct.
 */
@Composable
fun CastRouteButton(
    modifier: Modifier = Modifier,
    glassContainer: Boolean = false,
    size: Dp = Dimens.PillHeightSmall,
    surfaceTint: Color = GlassDefaults.Fill,
    tint: Color = GlassIconTint,
    borderColor: Color = GlassDefaults.Hairline,
) {
    val viewModel: CastRouteButtonViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()

    if (state == CastDeviceState.Unavailable) return
    // The connected name reuses the sentence the casting backdrop draws, so both say the same thing.
    val connected = state as? CastDeviceState.Connected
    val description =
        if (connected == null) {
            stringResource(R.string.player_cast)
        } else {
            stringResource(
                R.string.player_casting_to,
                connected.deviceName ?: stringResource(R.string.player_cast_device_unnamed),
            )
        }

    if (!glassContainer) {
        MediaRouteButtonHost(description = description, modifier = modifier.size(CastButtonSize))
        return
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Box(
            modifier =
                Modifier
                    .size(size)
                    .glassSurface(shape = CircleShape, borderColor = borderColor, tint = surfaceTint),
            contentAlignment = Alignment.Center,
        ) {
            // The framework drawable obeys neither GlassIconSize nor GlassIconTint; description
            // null — the native button above carries the spoken sentence and the tap.
            Icon(
                imageVector = if (connected != null) Icons.Filled.CastConnected else Icons.Filled.Cast,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(GlassIconSize),
            )
            MediaRouteButtonHost(
                description = description,
                drawNative = false,
                modifier = Modifier.size(size),
            )
        }
    }
}

/** A bare cast button (no glass circle): Material's 48dp minimum touch target. */
private val CastButtonSize: Dp = Dimens.MinTouchTarget

/**
 * A view over the `@Singleton` [CastAvailability]: the button appears in several bars with different
 * ViewModel-store owners, and every one of them must observe the same singleton's flow.
 */
@HiltViewModel
internal class CastRouteButtonViewModel
    @Inject
    constructor(
        castAvailability: CastAvailability,
    ) : ViewModel() {
        val state: StateFlow<CastDeviceState> = castAvailability.state
    }
