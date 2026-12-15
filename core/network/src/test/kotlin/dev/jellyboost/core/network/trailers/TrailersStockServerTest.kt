package dev.jellyboost.core.network.trailers

import dev.jellyboost.core.common.trailers.TrailerLookup
import dev.jellyboost.core.network.jellyboost.JellyboostServerFake
import dev.jellyboost.core.network.jellyboost.StockServerFake
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * Route area `Jellyboost/Trailers` against an unmodified Jellyfin server: the gate says stock, so the lookup answers
 * "no trailer" without sending anything but the gate's own probe, and the page stays exactly as it was. A Jellyboost
 * server with no trailer for the title (404) reads the same, not as an error.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrailersStockServerTest {
    @Test
    fun `on a stock server there is no trailer and nothing but the probe is sent`() =
        runTest {
            val rig = TrailersRig(StockServerFake())
            val repository = with(rig) { trailers() }
            val identity = rig.session.signIn()
            runCurrent()

            repository.lookup(MOVIE_ID) shouldBe TrailerLookup.None

            rig.sent() shouldContainExactly listOf("GET /Jellyboost/Languages/Users/${identity.userId}")
        }

    @Test
    fun `a Jellyboost server answering 404 reads as no trailer`() =
        runTest {
            val rig = TrailersRig(JellyboostServerFake())
            val repository = with(rig) { trailers() }
            rig.session.signIn()
            runCurrent()

            repository.lookup(MOVIE_ID) shouldBe TrailerLookup.None
            rig.sent().count { it == "HEAD $TRAILER_PATH" } shouldBe 1
        }
}
