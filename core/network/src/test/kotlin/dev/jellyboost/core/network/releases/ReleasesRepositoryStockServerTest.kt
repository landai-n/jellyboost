package dev.jellyboost.core.network.releases

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.missing.MissingRequestOutcome
import dev.jellyboost.core.common.releases.OutOfSyncOutcome
import dev.jellyboost.core.network.jellyboost.JellyboostServerFake
import dev.jellyboost.core.network.jellyboost.StockServerFake
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Route areas `Jellyboost/Releases` (Better version, Out of sync) and `Jellyboost/Discover` (missing seasons and
 * episodes, `Jellyboost/Discover/Missing`) against an unmodified Jellyfin server: [available] stays `false`, every
 * read answers "nothing to show" rather than an error, every change is refused before it is sent, and the only
 * request on the wire is the gate's single probe.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReleasesRepositoryStockServerTest {
    private val stock = StockServerFake()
    private val rig = ReleasesRig(stock)

    @Test
    fun `on a stock server Better version and Out of sync are absent and nothing but the probe is sent`() =
        runTest {
            val repository = with(rig) { releases() }
            val identity = rig.session.signIn()
            runCurrent()

            repository.available.value shouldBe false
            repository.releases(ReleasesIds.MOVIE) shouldBe AppResult.Success(null)
            repository.search(ReleasesIds.MOVIE).shouldBeInstanceOf<AppResult.Failure>()
            repository.stopSearch(ReleasesIds.MOVIE).shouldBeInstanceOf<AppResult.Failure>()
            repository.outOfSync(ReleasesIds.MOVIE) shouldBe OutOfSyncOutcome.FAILED
            repository.personLanguages() shouldBe emptyList()

            rig.sent() shouldContainExactly listOf("GET /Jellyboost/Languages/Users/${identity.userId}")
        }

    @Test
    fun `on a stock server missing seasons are absent and a request is never sent`() =
        runTest {
            val repository = with(rig) { missing() }
            val identity = rig.session.signIn()
            runCurrent()

            repository.available.value shouldBe false
            repository.missing(ReleasesIds.SERIES) shouldBe AppResult.Success(null)
            repository
                .request(ReleasesIds.SERIES, seasons = listOf(2), episodes = emptyList())
                .shouldBeInstanceOf<MissingRequestOutcome.Refused>()

            rig.sent() shouldContainExactly listOf("GET /Jellyboost/Languages/Users/${identity.userId}")
        }

    @Test
    fun `a route a Jellyboost server does not answer reads as absent, not as an error`() =
        runTest {
            // A fork older than these routes: the gate says Jellyboost, the routes answer 404 like stock.
            val server = JellyboostServerFake()
            val fork = ReleasesRig(server)
            val releases = with(fork) { releases() }
            val missing = with(fork) { missing() }
            fork.session.signIn()
            runCurrent()

            releases.available.value shouldBe true
            releases.releases(ReleasesIds.MOVIE) shouldBe AppResult.Success(null)
            releases.outOfSync(ReleasesIds.MOVIE) shouldBe OutOfSyncOutcome.NOTHING
            missing.missing(ReleasesIds.SERIES) shouldBe AppResult.Success(null)
        }
}
