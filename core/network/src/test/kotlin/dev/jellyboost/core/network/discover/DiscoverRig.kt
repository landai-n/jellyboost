package dev.jellyboost.core.network.discover

import dev.jellyboost.core.common.distribution.DistributionFeatures
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.capabilities.InMemoryCapabilityStore
import dev.jellyboost.core.network.capabilities.capabilitiesOver
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.jellyboost.FakeServer
import dev.jellyboost.core.network.jellyboost.TestSession
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope

/** The Discover repository over the real gate and seam, answered by [server]. */
internal class DiscoverRig(
    val server: FakeServer,
    acquisitionEnabled: Boolean = true,
    val session: TestSession = TestSession(),
) {
    val store = InMemoryCapabilityStore()
    val connection = MutableStateFlow(ConnectionState.ONLINE)
    private val distribution =
        object : DistributionFeatures {
            override val acquisition: Boolean = acquisitionEnabled
        }
    private val connectionProvider = mockk<ConnectionStateProvider> { every { state } returns connection }

    /** [observe] keeps [DefaultDiscoverRepository.meta] subscribed, as a screen would. */
    fun TestScope.discover(observe: Boolean = true): DefaultDiscoverRepository =
        DefaultDiscoverRepository(
            sessionStateHolder = session.holder,
            capabilitiesRepository = capabilitiesOver(server, session, store),
            connectionStateProvider = connectionProvider,
            api = session.api(server),
            apiClientProvider = session.provider,
            distribution = distribution,
            scope = backgroundScope,
            ioDispatcher = StandardTestDispatcher(testScheduler),
        ).also { repository -> if (observe) backgroundScope.launch { repository.meta.collect {} } }

    /** Every request sent, as `METHOD /path`. */
    fun sent(): List<String> = server.requests.map { "${it.method} ${it.url.encodedPath}" }
}

internal const val ROWS = "/Jellyboost/Discover/Rows"
internal const val LIVE = "/Jellyboost/Discover/Live"

/** A library id shaped like the server's (32 hex digits, no dashes). */
internal const val LIBRARY_ID = "0000000000000000000000000000d001"

/** Rows as the fork writes them; the service names are placeholders. */
internal fun rowsJson(
    canRequest: Boolean = true,
    position: Int = -1,
): String =
    """
    {"rows":[
      {"id":"top10-8-all","kind":"top10","providerId":8,"providerName":"Streamer One","mediaType":"all"},
      {"id":"new-8-tv","kind":"new","providerId":8,"providerName":"Streamer One","mediaType":"tv"},
      {"id":"odd-9-all","kind":"trending","providerId":9,"providerName":"Streamer Two","mediaType":"all"}],
     "services":[{"providerId":8,"name":"Streamer One","logoPath":"/logo8.png"},
                 {"providerId":9,"name":"Streamer Two","logoPath":null}],
     "home":{"show":true,"position":$position,"recommendations":true},
     "canRequest":$canRequest,"recommendations":true,"region":"FR"}
    """.trimIndent()

/** One page: a library title with its poster tag, a missing one, and a title of an unknown media type. */
internal fun pageJson(
    page: Int = 1,
    totalPages: Int = 1,
): String =
    """
    {"items":[
      {"tmdbId":1,"mediaType":"movie","title":"Paper Harbour","year":2024,"posterPath":"/p1.jpg",
       "backdropPath":"/b1.jpg","status":"available","jellyfinId":"$LIBRARY_ID","posterImageTag":"tag1",
       "download":null,"popularity":12.5},
      {"tmdbId":2,"mediaType":"tv","title":"Quiet Orchard","year":2022,"posterPath":"/p2.jpg","status":"shiny",
       "download":{"title":"Quiet Orchard S02","status":"downloading","progress":0.42,"size":2800000000,
         "sizeLeft":1600000000,"eta":"2026-12-14T13:04:00","seasons":[3,2],"episodes":12,"entries":[]},
       "request":{"state":"notFound","requestedAt":"2026-12-02T09:00:00Z","requestedBy":"Alex","seasons":[2,3]}},
      {"tmdbId":3,"mediaType":"person","title":"Nobody"}],
     "page":$page,"totalPages":$totalPages,"week":"2026-12-08"}
    """.trimIndent()
