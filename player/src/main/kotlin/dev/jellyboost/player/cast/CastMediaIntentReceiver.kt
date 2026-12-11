package dev.jellyboost.player.cast

import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.Session
import com.google.android.gms.cast.framework.media.MediaIntentReceiver
import timber.log.Timber

/**
 * Every action the Cast notification sends, plus the media buttons the framework routes here when its
 * media session is not the active one. Named by [JellyboostCastOptionsProvider] and the manifest.
 *
 * The framework's own receiver already ends the session on "Stop casting"; this subclass adds two
 * things. Each action is logged, so a notification button that does nothing can be told apart from one
 * that never reached the app. And a **stop** media key ends the session the way "Stop casting" does:
 * the framework only toggles playback on a media key and swallows every other one, so a system surface
 * that maps its ✕ to stop would otherwise do nothing at all.
 */
class CastMediaIntentReceiver : MediaIntentReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        Timber.i("Cast notification action received: %s", intent.action)
        super.onReceive(context, intent)
    }

    override fun onReceiveActionMediaButton(
        session: Session,
        intent: Intent,
    ) {
        val key = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        if (key != null && isStopCastingKey(key.keyCode, key.action)) {
            Timber.i("Stop key on the Cast session; stopping casting")
            CastContext.getSharedInstance()?.sessionManager?.endCurrentSession(true)
            return
        }
        super.onReceiveActionMediaButton(session, intent)
    }
}

/** Key-down only: one press is one stop. */
internal fun isStopCastingKey(
    keyCode: Int,
    action: Int,
): Boolean =
    action == KeyEvent.ACTION_DOWN &&
        (keyCode == KeyEvent.KEYCODE_MEDIA_STOP || keyCode == KeyEvent.KEYCODE_MEDIA_CLOSE)
