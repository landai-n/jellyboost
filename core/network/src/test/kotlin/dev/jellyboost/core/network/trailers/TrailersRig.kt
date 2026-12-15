package dev.jellyboost.core.network.trailers

import dev.jellyboost.core.network.capabilities.InMemoryCapabilityStore
import dev.jellyboost.core.network.capabilities.capabilitiesOver
import dev.jellyboost.core.network.jellyboost.FakeServer
import dev.jellyboost.core.network.jellyboost.TestSession
import kotlinx.coroutines.test.TestScope

/** The trailer repository over the real gate and seam, answered by [server]. */
internal class TrailersRig(
    val server: FakeServer,
    val session: TestSession = TestSession(),
) {
    private val store = InMemoryCapabilityStore()

    fun TestScope.trailers(): DefaultTrailerRepository =
        DefaultTrailerRepository(
            sessionStateHolder = session.holder,
            capabilitiesRepository = capabilitiesOver(server, session, store),
            api = session.api(server),
        )

    /** Every request sent, as `METHOD /path`. */
    fun sent(): List<String> = server.requests.map { "${it.method} ${it.url.encodedPath}" }
}

/** A movie id as the server writes it (32 hex digits); the seam sends it the same way. */
internal const val MOVIE_ID = "0000000000000000000000000000a001"
internal const val TRAILER_PATH = "/Jellyboost/Trailers/$MOVIE_ID"
