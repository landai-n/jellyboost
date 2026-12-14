package dev.jellyboost.player.report

import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.session.SessionGate
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * Pins each playback session to the identity it opened under. Leaving a session stops its playback
 * first, but a report already in flight, or a player that outlived its stop, could otherwise tick on
 * through a client re-pointed at the next account — writing one account's position into another's
 * resume state, on the server and in `user_data`.
 *
 * Keyed by item: the point a session commits to playing it ([PlaybackReporter.sessionOpened]) records who is
 * current, synchronously, and every later report for that item asks whether that is still so — its start, a
 * stop, and anything after the stop, until the item is opened again. An item never opened here is not refused —
 * there is nothing to compare against, and refusing would silence reports that predate the guard.
 */
internal class ReportSessionGuard(
    private val currentIdentity: () -> SessionIdentity?,
) {
    @Inject
    constructor(sessionGate: SessionGate) : this(sessionGate::currentIdentity)

    private val openedAs = ConcurrentHashMap<String, Opened>()

    private data class Opened(
        val identity: SessionIdentity?,
    )

    fun opened(key: String) {
        openedAs[key] = Opened(currentIdentity())
    }

    /** `false` once the session that opened [key] is no longer the current one. */
    fun stillCurrent(key: String): Boolean {
        val opened = openedAs[key] ?: return true
        return opened.identity == currentIdentity()
    }

    companion object {
        /** For reporters built without a session to compare against: nothing is ever refused. */
        val Unguarded = ReportSessionGuard { null }
    }
}
