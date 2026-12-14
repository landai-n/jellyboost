package dev.jellyboost.app

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Upgrade
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.connectivity.ServerProbeResult
import dev.jellyboost.core.ui.R as CoreUiR

/**
 * What the chrome says about a non-[ConnectionState.ONLINE] connection: the reason, and the one thing
 * the user can do about it. A plain enum rather than a `when` inside the composable, so the mapping
 * is unit-testable.
 */
internal enum class ConnectionStatus(
    @param:StringRes val messageRes: Int,
    @param:StringRes val actionLabelRes: Int?,
) {
    /** No usable network at all; nothing to retry until one appears. */
    NO_NETWORK(R.string.offline_no_network, null),

    SERVER_UNREACHABLE(R.string.offline_server_unreachable, CoreUiR.string.state_retry),

    /** Retry, because the fix happens on the server: the next probe after its upgrade goes back online. */
    SERVER_INCOMPATIBLE(R.string.offline_server_incompatible, CoreUiR.string.state_retry),

    FORCED(R.string.offline_forced, R.string.offline_go_online),
}

/** `null` when online — the chrome then draws no status icon at all. */
internal fun ConnectionState.toStatus(): ConnectionStatus? =
    when (this) {
        ConnectionState.ONLINE -> null
        ConnectionState.OFFLINE_NO_NETWORK -> ConnectionStatus.NO_NETWORK
        ConnectionState.OFFLINE_SERVER_UNREACHABLE -> ConnectionStatus.SERVER_UNREACHABLE
        ConnectionState.OFFLINE_SERVER_INCOMPATIBLE -> ConnectionStatus.SERVER_INCOMPATIBLE
        ConnectionState.OFFLINE_FORCED -> ConnectionStatus.FORCED
    }

/** A status with what its message is formatted with: [details] only for [ConnectionStatus.SERVER_INCOMPATIBLE]. */
@Immutable
internal data class ConnectionStatusCopy(
    val status: ConnectionStatus,
    val details: ServerProbeResult.Incompatible? = null,
)

/**
 * The incompatible message names the server and both versions. Their flow can lag the state by an emission, and
 * without them the status reads as unreachable rather than as a message with holes in it.
 */
internal fun ConnectionState.toStatusCopy(incompatible: ServerProbeResult.Incompatible?): ConnectionStatusCopy? {
    val status = toStatus() ?: return null
    if (status != ConnectionStatus.SERVER_INCOMPATIBLE) return ConnectionStatusCopy(status)
    return incompatible
        ?.let { ConnectionStatusCopy(status, details = it) }
        ?: ConnectionStatusCopy(ConnectionStatus.SERVER_UNREACHABLE)
}

@Composable
internal fun ConnectionStatusCopy.message(): String =
    details
        ?.let { stringResource(status.messageRes, it.serverName, it.version, it.requiredVersion) }
        ?: stringResource(status.messageRes)

/** Each reason gets its own glyph, so the states are told apart without reading any text. */
internal fun ConnectionStatus.icon(): ImageVector =
    when (this) {
        ConnectionStatus.NO_NETWORK -> Icons.Filled.WifiOff
        ConnectionStatus.SERVER_UNREACHABLE -> Icons.Filled.CloudOff
        ConnectionStatus.SERVER_INCOMPATIBLE -> Icons.Filled.Upgrade
        ConnectionStatus.FORCED -> Icons.Filled.AirplanemodeActive
    }
