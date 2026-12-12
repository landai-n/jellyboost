package dev.jellyboost.core.network.model

import java.util.UUID

/**
 * Who the device is signed in as: one account on one server. Everything stored locally that is not shared
 * by the whole device is keyed by this, and everything about to be sent to a server is checked against it.
 *
 * [generation] counts sessions within the process and is part of equality on purpose: a job that captured
 * account A, saw the session move to B and back to A, compares unequal to the A it started under, so the
 * A → B → A switch during one in-flight request fails every identity check rather than passing them all.
 * Room keys use [serverId] and [userId] only; [isSameAccountAs] is the generation-blind comparison.
 */
data class SessionIdentity(
    val serverId: UUID,
    val userId: UUID,
    val generation: Long = 0L,
) {
    fun isSameAccountAs(other: SessionIdentity?): Boolean =
        other != null && other.serverId == serverId && other.userId == userId
}

val SessionState.identity: SessionIdentity?
    get() =
        (this as? SessionState.LoggedIn)?.let {
            SessionIdentity(serverId = it.serverId, userId = it.userId, generation = it.generation)
        }
