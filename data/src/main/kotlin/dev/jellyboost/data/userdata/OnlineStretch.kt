package dev.jellyboost.data.userdata

import dev.jellyboost.core.network.model.SessionIdentity
import java.time.Clock
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

/**
 * When the current uninterrupted stretch of one identity being the active session online began; none while
 * offline or signed out. It starts on every `OFFLINE → ONLINE` edge, on the first `ONLINE` a process sees, on
 * every change of the active session (another account, or the same one signed in again), and on any transport
 * failure. A stamp inside it was written by that identity, online, while it was the active session: a write
 * filed for another account (a download owner's) is never inside its own account's stretch.
 */
internal class OnlineStretch(
    private val clock: Clock,
) {
    private data class Start(
        val at: Instant,
        val identity: SessionIdentity,
    )

    private val start = AtomicReference<Start?>(null)

    fun onSession(
        online: Boolean,
        identity: SessionIdentity?,
    ) = start.set(if (online && identity != null) Start(clock.instant(), identity) else null)

    /** After a transport failure: nothing written before it is vouched for any more. */
    fun restart() {
        start.updateAndGet { current -> current?.copy(at = clock.instant()) }
    }

    /** Whether every one of [stamps] was written after [identity]'s current stretch began. */
    fun covers(
        identity: SessionIdentity,
        stamps: List<Instant?>,
    ): Boolean {
        val began = start.get()?.takeIf { it.identity == identity }?.at ?: return false
        return stamps.all { it?.isAfter(began) == true }
    }
}
