package dev.jellyboost.core.network.connectivity

/** What [ServerReachabilityProbe] learnt about the signed-in session's server. */
sealed interface ServerProbeResult {
    data object Reachable : ServerProbeResult

    data object Unreachable : ServerProbeResult

    /**
     * The session's server answered, but only at addresses running a version below the SDK's minimum —
     * told apart from [Unreachable] so the user is not sent looking for a network problem.
     *
     * @property version what the server reported, verbatim.
     * @property requiredVersion the minimum, as `major.minor`.
     */
    data class Incompatible(
        val serverName: String,
        val version: String,
        val requiredVersion: String,
    ) : ServerProbeResult
}
