package dev.jellyboost.core.network

import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.model.ServerVersion

/**
 * The SDK's own floor, the same one discovery scores against: below it, every response carrying
 * `MediaStreams` fails to decode.
 *
 * A missing or unparseable version counts as supported — missing data must not lock a user out of
 * their own server.
 */
internal fun isSupportedServerVersion(version: String?): Boolean {
    val parsed = version?.let(ServerVersion::fromString) ?: return true
    return parsed >= Jellyfin.minimumVersion
}

/** `major.minor`, as user copy names it. */
internal val minimumServerVersionLabel: String =
    Jellyfin.minimumVersion.let { "${it.major}.${it.minor}" }
