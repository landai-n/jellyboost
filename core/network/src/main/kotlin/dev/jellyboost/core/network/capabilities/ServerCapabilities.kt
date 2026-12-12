package dev.jellyboost.core.network.capabilities

import dev.jellyboost.core.network.model.SessionIdentity

internal enum class ServerKind {
    /** Never answered for this account and nothing remembered: every fork-only surface stays hidden. */
    UNKNOWN,

    /** The probe got a 404: an unmodified Jellyfin server. */
    STOCK,

    /** The probe got a 200 with the fork's body. */
    JELLYBOOST,
}

/**
 * What the signed-in account's server can do beyond stock Jellyfin, for [identity] only.
 *
 * [confirmed] is `true` once this session (this [SessionIdentity.generation]) got a definite answer; until
 * then [kind] is the value last confirmed for the same server and user, or [ServerKind.UNKNOWN].
 *
 * Per-feature flags join here as fields, each learned from that feature's own first call (404 absent,
 * 503 not configured on the server) and reset with the session like [kind]; no feature has one yet.
 */
internal data class ServerCapabilities(
    val identity: SessionIdentity?,
    val kind: ServerKind,
    val confirmed: Boolean,
) {
    val isJellyboost: Boolean get() = kind == ServerKind.JELLYBOOST

    companion object {
        val NoSession = ServerCapabilities(identity = null, kind = ServerKind.UNKNOWN, confirmed = false)
    }
}
