package dev.jellyboost.core.network.model

import java.util.UUID

/**
 * Who the device is signed in as: one account on one server. Everything stored locally that is not shared
 * by the whole device is keyed by this, and everything about to be sent to a server is checked against it.
 */
data class SessionIdentity(
    val serverId: UUID,
    val userId: UUID,
)

val SessionState.identity: SessionIdentity?
    get() = (this as? SessionState.LoggedIn)?.let { SessionIdentity(serverId = it.serverId, userId = it.userId) }
