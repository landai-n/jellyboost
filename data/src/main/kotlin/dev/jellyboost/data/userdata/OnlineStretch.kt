package dev.jellyboost.data.userdata

import dev.jellyboost.core.network.model.SessionIdentity
import java.time.Clock
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

/**
 * When the sender's current uninterrupted online stretch began, and for whom; none while offline. It starts on
 * every `OFFLINE → ONLINE` edge and on the first `ONLINE` a process sees, and again when a run is for another
 * identity than the stretch's last run, or fails to reach the server. The first run of a stretch claims it.
 */
internal class OnlineStretch(
    private val clock: Clock,
) {
    private data class Start(
        val at: Instant,
        val identity: SessionIdentity?,
    )

    private val start = AtomicReference<Start?>(null)

    fun onConnectivity(online: Boolean) = start.set(if (online) Start(clock.instant(), identity = null) else null)

    /** After a transport failure: nothing written before it is vouched for any more. */
    fun restart() {
        start.updateAndGet { current -> current?.copy(at = clock.instant()) }
    }

    fun restartUnlessFor(identity: SessionIdentity) {
        start.updateAndGet { current ->
            when (current?.identity) {
                null -> current?.copy(identity = identity)
                identity -> current
                else -> Start(clock.instant(), identity)
            }
        }
    }

    /** Whether every one of [stamps] was written after the stretch began. */
    fun covers(stamps: List<Instant?>): Boolean {
        val began = start.get()?.at ?: return false
        return stamps.all { it?.isAfter(began) == true }
    }
}
