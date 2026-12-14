package dev.jellyboost.player.cast

import android.app.Activity
import android.os.Bundle
import timber.log.Timber

/**
 * The Cast notification's tap target, and nothing else: it starts the app's launcher activity with
 * [CastNotificationIntents.ACTION_OPEN_CASTING_PLAYER] and finishes, drawing nothing.
 *
 * It exists because of how the framework fires that notification's content intent: with
 * `NEW_TASK | CLEAR_TASK | TASK_ON_HOME`, read off a real device. Aimed at `MainActivity` directly,
 * `CLEAR_TASK` wiped the app's whole back stack — the player screen the user was on included — and
 * landed on Home with the television still playing. This activity has its **own task affinity** in
 * the manifest, so the only task that flag can clear is this activity's own; `noHistory` and
 * `excludeFromRecents` keep that task out of sight.
 *
 * Lives in `:player`, which cannot name `:app`'s classes: the launcher activity is resolved at runtime
 * ([CastNotificationIntents.forLauncher]), and [JellyboostCastOptionsProvider] names this class.
 */
class CastNotificationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launch = CastNotificationIntents.forLauncher(this)
        if (launch == null) {
            Timber.w("No launcher activity to open from the Cast notification")
        } else {
            startActivity(launch)
        }
        // Before `onResume`, always: the manifest gives this a `NoDisplay` theme, which requires it.
        finish()
    }
}
