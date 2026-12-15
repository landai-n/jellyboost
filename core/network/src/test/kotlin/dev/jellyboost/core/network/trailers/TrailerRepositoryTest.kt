package dev.jellyboost.core.network.trailers

import dev.jellyboost.core.common.trailers.TrailerLookup
import dev.jellyboost.core.common.trailers.TrailerSource
import dev.jellyboost.core.network.jellyboost.JellyboostServerFake
import dev.jellyboost.core.network.jellyboost.TestSession
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@OptIn(ExperimentalCoroutinesApi::class)
class TrailerRepositoryTest {
    private val server = JellyboostServerFake()
    private val rig = TrailersRig(server)

    private fun answer(code: Int) {
        server.routes["HEAD" to TRAILER_PATH] = { code to "" }
    }

    @Test
    fun `200 is a trailer at a URL with no credential, asked with one HEAD carrying the session's header`() =
        runTest {
            answer(200)
            val repository = with(rig) { trailers() }
            rig.session.signIn()
            runCurrent()

            val lookup = repository.lookup(MOVIE_ID).shouldBeInstanceOf<TrailerLookup.Available>()

            lookup.source.itemId shouldBe MOVIE_ID
            lookup.source.url shouldBe TestSession.SERVER_URL + TRAILER_PATH
            lookup.source.url shouldNotContain "ApiKey"
            lookup.source.url shouldNotContain TestSession.TOKEN
            val head = server.requests.single { it.method == "HEAD" }
            head.header("Authorization").orEmpty() shouldContain TestSession.TOKEN
            rig.sent().filter { it.startsWith("HEAD") } shouldContainExactly listOf("HEAD $TRAILER_PATH")
        }

    @Test
    fun `206 is a trailer too`() =
        runTest {
            answer(206)
            val repository = with(rig) { trailers() }
            rig.session.signIn()
            runCurrent()

            repository.lookup(MOVIE_ID).shouldBeInstanceOf<TrailerLookup.Available>()
        }

    @ParameterizedTest
    @ValueSource(ints = [400, 401, 403, 404, 410])
    fun `a 4xx is no trailer, not a transient failure`(code: Int) =
        runTest {
            answer(code)
            val repository = with(rig) { trailers() }
            rig.session.signIn()
            runCurrent()

            repository.lookup(MOVIE_ID) shouldBe TrailerLookup.None
        }

    @ParameterizedTest
    @ValueSource(ints = [408, 429, 500, 502, 503, 504])
    fun `a 5xx, 408 or 429 is unavailable for this visit, and nothing is retried`(code: Int) =
        runTest {
            answer(code)
            val repository = with(rig) { trailers() }
            rig.session.signIn()
            runCurrent()

            repository.lookup(MOVIE_ID) shouldBe TrailerLookup.Unavailable
            rig.sent().count { it.startsWith("HEAD") } shouldBe 1
        }

    @Test
    fun `no answer at all is unavailable`() =
        runTest {
            answer(200)
            val repository = with(rig) { trailers() }
            rig.session.signIn()
            runCurrent()
            // The first lookup settles the gate for the session, so the failure below lands on the HEAD.
            repository.lookup(MOVIE_ID).shouldBeInstanceOf<TrailerLookup.Available>()
            server.enqueueNetworkDown()

            repository.lookup(MOVIE_ID) shouldBe TrailerLookup.Unavailable
        }

    @Test
    fun `signed out, nothing is sent`() =
        runTest {
            answer(200)
            val repository = with(rig) { trailers() }
            runCurrent()

            repository.lookup(MOVIE_ID) shouldBe TrailerLookup.None
            rig.sent() shouldBe emptyList()
        }

    @Test
    fun `the source's toString leaves the address out`() {
        val source = TrailerSource(itemId = MOVIE_ID, url = "http://192.168.1.10:8096/Jellyboost/Trailers/$MOVIE_ID")

        source.toString() shouldNotContain "192.168.1.10"
        source.toString() shouldNotContain "Trailers"
        source.toString() shouldBe "TrailerSource(itemId=$MOVIE_ID, url=<redacted>)"
    }
}
