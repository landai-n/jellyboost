package dev.jellyboost.player.cast

import android.content.Context
import android.content.Intent

/**
 * The contract between `CastNotificationActivity` (`play` only) and the activity it opens. Public
 * because `:app`'s `MainActivity` is the reader; kept here so the two halves cannot drift. In `oss`
 * nothing sends [ACTION_OPEN_CASTING_PLAYER].
 */
object CastNotificationIntents {
    /** "Open the player for whatever this app is casting" — or Home, if that turns out to be nothing. */
    const val ACTION_OPEN_CASTING_PLAYER = "dev.jellyboost.player.cast.action.OPEN_CASTING_PLAYER"

    /**
     * `true` only for a fresh delivery: an activity recreated from Recents is handed the intent its
     * task was started with, and a notification tap from an earlier session must not be replayed then.
     */
    fun opensCastingPlayer(
        action: String?,
        flags: Int,
    ): Boolean = action == ACTION_OPEN_CASTING_PLAYER && (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

    /**
     * Ordinary flags, never `CLEAR_TASK`: `NEW_TASK` finds the app's existing task and brings it
     * forward as it was, and `SINGLE_TOP` hands the request to the `MainActivity` already on top of it
     * (`onNewIntent`) rather than stacking a second one. With no task left, it starts one.
     */
    internal fun forLauncher(context: Context): Intent? {
        val component = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component
        return component?.let {
            Intent(ACTION_OPEN_CASTING_PLAYER)
                .setComponent(it)
                .addFlags(LAUNCH_FLAGS)
        }
    }

    /** `internal` so a test can pin that `CLEAR_TASK` is not among them. */
    internal const val LAUNCH_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
}
