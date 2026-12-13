package dev.jellyboost.core.ui.component

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.jellyboost.core.ui.theme.LocalAppChromePadding
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The `max` in [SnackbarBottomInset] is not a tie-break. On a wide layout the chrome is all at the
 * top and its bottom padding is zero, so reading only that put the snackbar under the gesture bar on
 * the test tablet; mid-navigation the chrome's bottom animates through values below the inset, which
 * would make the snackbar dip and jump back.
 *
 * @param minimumBottomInset a floor for a screen consuming no system insets that must still clear
 *   something it drew itself — the player's transport controls. Zero everywhere else.
 */
@Composable
fun JellyboostSnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    minimumBottomInset: Dp = 0.dp,
) {
    val navigationBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val chromePadding = LocalAppChromePadding.current
    SnackbarHost(
        hostState = hostState,
        modifier =
            modifier.padding(
                SnackbarBottomInset(
                    chromePadding = chromePadding,
                    navigationBarInset = navigationBarInset,
                    minimumInset = minimumBottomInset,
                ),
            ),
    ) { data -> PillSnackbar(snackbarData = data) }
}

/**
 * The read is deferred on purpose: [LocalAppChromePadding] animates every frame of a navigation, so
 * resolving it inside [calculateBottomPadding] keeps the per-frame invalidation in the layout phase
 * instead of recomposing the reading scope.
 */
@Stable
internal class SnackbarBottomInset(
    private val chromePadding: PaddingValues,
    private val navigationBarInset: Dp,
    private val minimumInset: Dp = 0.dp,
) : PaddingValues {
    override fun calculateBottomPadding(): Dp =
        maxOf(chromePadding.calculateBottomPadding(), navigationBarInset, minimumInset)

    override fun calculateTopPadding(): Dp = 0.dp

    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = 0.dp

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = 0.dp
}

/**
 * The effect must key on the message value, never its resolved string: two messages that share their
 * copy and arrive back to back (no `null` between) leave the key unchanged, so the second is never
 * shown *and never consumed*, and the non-null field wedges the screen's snackbar for good.
 */
@Composable
fun <T : Any> rememberOneShotSnackbar(
    message: T?,
    onShown: () -> Unit,
    text: @Composable (T) -> String,
): SnackbarHostState {
    val hostState = remember { SnackbarHostState() }
    val resolved = message?.let { text(it) }
    val currentOnShown by rememberUpdatedState(onShown)

    LaunchedEffect(oneShotSnackbarKey(message)) {
        if (resolved != null) {
            hostState.showSnackbar(resolved)
            currentOnShown()
        }
    }
    return hostState
}

/** Named rather than inlined so `OneShotSnackbarKeyTest` can replay Compose's restart semantics. */
internal fun oneShotSnackbarKey(message: Any?): Any? = message

/**
 * A snackbar's button. It stays [durationMillis], stretched to the system's accessibility timeout when that is
 * longer, so someone who needs more time to reach the button gets it.
 */
@Immutable
data class SnackbarButton(
    val label: String,
    val onAction: () -> Unit,
    val durationMillis: Long = ACTION_SNACKBAR_MILLIS,
)

/** How long an Undo or Retry stays on screen by default. */
const val ACTION_SNACKBAR_MILLIS = 10_000L

/**
 * [rememberOneShotSnackbar] for messages that may carry a button: [action] returns `null` for a plain message,
 * shown for the usual short time. [SnackbarButton.onAction] runs once, after the message has been consumed.
 * A message still unconsumed when the screen comes back (its snackbar was cut short) is shown again, unless
 * [isStale] says its time has passed: then it is consumed without being shown.
 */
@Composable
fun <T : Any> rememberActionSnackbar(
    message: T?,
    onShown: () -> Unit,
    action: @Composable (T) -> SnackbarButton?,
    isStale: (T) -> Boolean = { false },
    text: @Composable (T) -> String,
): SnackbarHostState {
    val hostState = remember { SnackbarHostState() }
    val resolved = message?.let { text(it) }
    val resolvedAction = message?.let { action(it) }
    val currentOnShown by rememberUpdatedState(onShown)
    val currentIsStale by rememberUpdatedState(isStale)
    val accessibility = LocalAccessibilityManager.current

    LaunchedEffect(oneShotSnackbarKey(message)) {
        if (resolved == null || message == null) return@LaunchedEffect
        if (currentIsStale(message)) {
            currentOnShown()
            return@LaunchedEffect
        }
        if (resolvedAction == null) {
            hostState.showSnackbar(resolved)
            currentOnShown()
            return@LaunchedEffect
        }
        val timeout =
            accessibility?.calculateRecommendedTimeoutMillis(
                originalTimeoutMillis = resolvedAction.durationMillis,
                containsIcons = false,
                containsText = true,
                containsControls = true,
            ) ?: resolvedAction.durationMillis
        val result =
            withTimeoutOrNull(timeout) {
                hostState.showSnackbar(
                    message = resolved,
                    actionLabel = resolvedAction.label,
                    duration = SnackbarDuration.Indefinite,
                )
            }
        currentOnShown()
        if (result == SnackbarResult.ActionPerformed) resolvedAction.onAction()
    }
    return hostState
}
