package dev.jellyboost.core.network.connectivity

import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.runCatchingUnlessCancelled
import dev.jellyboost.core.database.dao.ServerDao
import dev.jellyboost.core.network.ApiClientProvider
import dev.jellyboost.core.network.SessionStateHolder
import dev.jellyboost.core.network.hostForLog
import dev.jellyboost.core.network.isSupportedServerVersion
import dev.jellyboost.core.network.minimumServerVersionLabel
import dev.jellyboost.core.network.model.SessionState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Answers "is our server reachable right now?", rotating through the server's known addresses: losing the
 * LAN when leaving the house is not "offline", it is "use the other address", so the probe tries the
 * configured address first, then every other stored candidate, and re-points the shared `ApiClient`.
 *
 * An address counts as answering **only** when the server behind it reports the signed-in session's server
 * id. Stored addresses are routinely private LAN ones that mean a different machine on a different network,
 * and the shared client carries the access token — re-pointing it at whatever 200s `/System/Info/Public`
 * would hand that token to any host squatting the address. A mismatched id is treated as unreachable.
 *
 * Nor does the right id alone make an address usable: a copy of the same server below the SDK's minimum version
 * (a staging twin sharing its id) is skipped too. When such copies are all that answered, the verdict is
 * [ServerProbeResult.Incompatible] rather than unreachable.
 */
@Singleton
class ServerReachabilityProbe
    @Inject
    internal constructor(
        private val probeApi: ServerProbeApi,
        private val serverDao: ServerDao,
        private val sessionStateHolder: SessionStateHolder,
        private val apiClientProvider: ApiClientProvider,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) {
        /**
         * [ServerProbeResult.Unreachable] when nobody is signed in: there is no server to be reachable, and
         * reporting "online" would send the delegating repository down a path with no credentials.
         */
        suspend fun probeServer(): ServerProbeResult =
            withContext(ioDispatcher) {
                val session =
                    sessionStateHolder.state.value as? SessionState.LoggedIn
                        ?: return@withContext ServerProbeResult.Unreachable
                // Captured before any request goes out, so an answer that arrives after a switch cannot re-point it.
                val probedFor = apiClientProvider.sessionIdentity?.takeIf { it.serverId == session.serverId }
                val candidates = candidateAddresses(session)
                if (candidates.isEmpty()) {
                    Timber.d("No server address to probe")
                    return@withContext ServerProbeResult.Unreachable
                }

                var rejectedVersion: String? = null
                for (address in candidates) {
                    val answer = withTimeoutOrNull(PROBE_TIMEOUT_MS) { probeApi.probe(address) }
                    when {
                        answer == null -> Unit // Nothing (usable) answered; try the next one.
                        answer.id != session.serverId ->
                            // Somebody answered, but not our server — a different instance, or anything
                            // squatting a reused LAN address. Never switch to it.
                            //
                            // Debug, and host only, here and below: this log is a list of where the user's
                            // server lives, and it is what they paste when connectivity misbehaves.
                            Timber.d(
                                "Host %s answered as server %s, not ours; skipping it",
                                hostForLog(address),
                                answer.id,
                            )
                        !isSupportedServerVersion(answer.version) -> {
                            // Our id, but a copy too old to decode (a staging twin sharing the id): every
                            // response with media streams would fail there, so it is as unusable as a stranger.
                            Timber.d(
                                "Host %s runs unsupported version %s; skipping it",
                                hostForLog(address),
                                answer.version,
                            )
                            rejectedVersion = rejectedVersion ?: answer.version
                        }
                        else -> {
                            if (address != apiClientProvider.apiClient.baseUrl && probedFor != null) {
                                Timber.d("Server reachable at %s; switching the client over", hostForLog(address))
                                apiClientProvider.useAddress(address, probedFor)
                            }
                            answer.version?.let { version -> refreshStoredVersion(session, version) }
                            return@withContext ServerProbeResult.Reachable
                        }
                    }
                }

                Timber.d("None of the %d known server addresses answered usably", candidates.size)
                rejectedVersion?.let { version ->
                    ServerProbeResult.Incompatible(
                        serverName = session.serverName,
                        version = version,
                        requiredVersion = minimumServerVersionLabel,
                    )
                } ?: ServerProbeResult.Unreachable
            }

        /**
         * The stored version is written at sign-in only, so without this a server upgraded since still reads
         * as its old version. Non-fatal: the verdict stands whatever the database does.
         */
        private suspend fun refreshStoredVersion(
            session: SessionState.LoggedIn,
            version: String,
        ) {
            runCatchingUnlessCancelled { serverDao.updateVersion(session.serverId, version) }
                .onSuccess { changed -> if (changed > 0) Timber.d("Stored server version refreshed to %s", version) }
                .onFailure { Timber.w(it, "Could not refresh the stored server version") }
        }

        /** The address the client is already using first; rotating only matters once that one failed. */
        private suspend fun candidateAddresses(session: SessionState.LoggedIn): List<String> {
            // `runCatchingUnlessCancelled`, not `runCatching`: the plain one swallows the CancellationException
            // that unwinds a cancelled probe, turning "the caller gave up" into "the server has no addresses".
            val stored =
                runCatchingUnlessCancelled { serverDao.getAddresses(session.serverId).map { it.address } }
                    .onFailure { Timber.w(it, "Could not read the server's addresses") }
                    .getOrDefault(emptyList())
            return (listOfNotNull(apiClientProvider.apiClient.baseUrl) + stored).distinct()
        }

        companion object {
            /** Long enough for a sleepy LAN server, short enough that a dead one degrades the UI unnoticed. */
            const val PROBE_TIMEOUT_MS = 3_000L
        }
    }
