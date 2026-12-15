package dev.jellyboost.core.network.discover

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverRequestOutcome
import dev.jellyboost.core.common.discover.DiscoverSort
import dev.jellyboost.core.network.jellyboost.JellyboostServerFake
import dev.jellyboost.core.network.jellyboost.StockServerFake
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Route area `Jellyboost/Discover` (rows, live, catalogue, search, genres, details, trailer, recommendations, request
 * and search again) against an unmodified Jellyfin server: [DefaultDiscoverRepository.meta] stays `null` (no Discover
 * destination, no home rows, no search rows), every read fails as absent without being sent, a request is refused
 * before it is sent, and the only request on the wire is the gate's single probe. A Jellyboost server whose
 * Discover answers 404 or 503 ("not configured") reads as absent too, for the rest of the session.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverRepositoryStockServerTest {
    private suspend fun TestScope.everyRouteIsAbsent(repository: DefaultDiscoverRepository) {
        val absent = AppResult.Failure(AppError.NotFound(id = "discover"))
        repository.row("top10-8-all", 1, null) shouldBe absent
        repository.live() shouldBe absent
        repository.catalog(8, DiscoverMediaType.MOVIE, DiscoverSort.POPULAR, null, 1) shouldBe absent
        repository.search("harbour", DiscoverMediaType.TV, 1) shouldBe absent
        repository.genres(DiscoverMediaType.MOVIE) shouldBe absent
        repository.details(DiscoverMediaType.MOVIE, 1) shouldBe absent
        repository.trailer(DiscoverMediaType.MOVIE, 1) shouldBe absent
        repository.recommendations(null, owned = true) shouldBe absent
        repository.request(DiscoverMediaType.MOVIE, 1, null).shouldBeInstanceOf<DiscoverRequestOutcome.Refused>()
        repository.searchAgain(DiscoverMediaType.TV, 2, listOf(1)).shouldBeInstanceOf<DiscoverRequestOutcome.Refused>()
        runCurrent()
    }

    @Test
    fun `on a stock server Discover is absent and nothing but the probe is sent`() =
        runTest {
            val rig = DiscoverRig(StockServerFake())
            val repository = with(rig) { discover() }
            val identity = rig.session.signIn()
            runCurrent()
            advanceTimeBy(600_000)

            repository.meta.value.shouldBeNull()
            everyRouteIsAbsent(repository)

            rig.sent() shouldContainExactly listOf("GET /Jellyboost/Languages/Users/${identity.userId}")
        }

    @Test
    fun `a Jellyboost server without Discover (404) reads as absent and is asked once`() =
        runTest {
            val rig = DiscoverRig(JellyboostServerFake())
            val repository = with(rig) { discover() }
            rig.session.signIn()
            runCurrent()
            advanceTimeBy(600_000)

            repository.meta.value.shouldBeNull()
            rig.sent().count { it == "GET $ROWS" } shouldBe 1
        }

    @Test
    fun `Discover not configured (503) reads as absent, not as an error, and is not retried`() =
        runTest {
            val server = JellyboostServerFake()
            server.routes["GET" to ROWS] = { 503 to """{"message":"Discover is not configured."}""" }
            val rig = DiscoverRig(server)
            val repository = with(rig) { discover() }
            rig.session.signIn()
            runCurrent()
            advanceTimeBy(600_000)

            repository.meta.value.shouldBeNull()
            rig.sent().count { it == "GET $ROWS" } shouldBe 1
        }

    @Test
    fun `in a distribution without acquisition features nothing of Discover is sent, even to a Jellyboost server`() =
        runTest {
            val server = JellyboostServerFake()
            server.routes["GET" to ROWS] = { 200 to rowsJson() }
            val rig = DiscoverRig(server, acquisitionEnabled = false)
            val repository = with(rig) { discover() }
            val identity = rig.session.signIn()
            runCurrent()

            repository.meta.value.shouldBeNull()
            everyRouteIsAbsent(repository)

            rig.sent() shouldContainExactly listOf("GET /Jellyboost/Languages/Users/${identity.userId}")
        }
}
