package dev.jellyboost.player.ui

import android.view.ContextThemeWrapper
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.framework.CastButtonFactory
import dev.jellyboost.player.R

/**
 * The only place in the app's UI that names a Cast type.
 *
 * The [ContextThemeWrapper] is not optional: `MediaRouteButton` resolves AppCompat and MediaRouter
 * attributes from its context, and this app's window theme is a bare frame around Compose.
 * `CastButtonFactory` requires an initialised `CastContext`, which the caller's guard guarantees.
 *
 * The visibility is set by us on every update: the bare view does not manage its own (that is
 * `MediaRouteActionProvider` behaviour), and it starts hidden on some MediaRouter versions.
 *
 * @param description set in `update`, not `factory`: it changes with the session.
 * @param drawNative `false` hides the framework drawable with `alpha`, **never** `INVISIBLE` or
 *   conditional composition — an `INVISIBLE` view is out of hit-testing, and this view must keep
 *   the tap: it is what owns the chooser/controller dialogs and the route-discovery registration.
 */
@Composable
internal fun MediaRouteButtonHost(
    description: String,
    modifier: Modifier = Modifier,
    drawNative: Boolean = true,
) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            val themed = ContextThemeWrapper(context, R.style.Theme_Jellyboost_Cast)
            MediaRouteButton(themed).apply {
                CastButtonFactory.setUpMediaRouteButton(themed, this)
            }
        },
        update = { view ->
            view.contentDescription = description
            view.visibility = View.VISIBLE
            view.alpha = if (drawNative) 1f else 0f
        },
    )
}
