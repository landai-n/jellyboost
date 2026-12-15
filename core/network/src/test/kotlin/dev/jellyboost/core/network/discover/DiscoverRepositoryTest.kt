package dev.jellyboost.core.network.discover

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverImage
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverRefusal
import dev.jellyboost.core.common.discover.DiscoverRequestOutcome
import dev.jellyboost.core.common.discover.DiscoverRequestState
import dev.jellyboost.core.common.discover.DiscoverRowKind
import dev.jellyboost.core.common.discover.DiscoverSort
import dev.jellyboost.core.common.discover.DiscoverStatus
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.jellyboost.JellyboostServerFake
import dev.jellyboost.core.network.jellyboost.TestSession
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Instant
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverRepositoryTest {
    private val server = JellyboostServerFake().apply { routes["GET" to ROWS] = { 200 to rowsJson() } }
    private val rig = DiscoverRig(server)

    private suspend fun TestScope.ready(): DefaultDiscoverRepository {
        val repository = with(rig) { discover() }
        rig.session.signIn()
        runCurrent()
        return repository
    }

    private fun lastUrl() = server.requests.last().url

    @Test
    fun `the rows answer is Discover for the session, with TMDB logos and unknown row kinds left out`() =
        runTest {
            val meta = ready().meta.value.shouldNotBeNull()

            meta.rows.map { it.id } shouldContainExactly listOf("top10-8-all", "new-8-tv")
            meta.rows.map { it.kind } shouldContainExactly listOf(DiscoverRowKind.TOP10, DiscoverRowKind.NEW)
            meta.rows[0].mediaType.shouldBeNull()
            meta.rows[1].mediaType shouldBe DiscoverMediaType.TV
            meta.services[0].logo shouldBe DiscoverImage("https://image.tmdb.org/t/p/w300/logo8.png")
            meta.services[1].logo.shouldBeNull()
            meta.home.show shouldBe true
            meta.home.position shouldBe -1
            meta.canRequest shouldBe true
        }

    @Test
    fun `the rows are read once per session, not on every new observer`() =
        runTest {
            val repository = ready()
            backgroundScope.launch { repository.meta.collect {} }
            runCurrent()

            rig.sent().count { it == "GET $ROWS" } shouldBe 1
        }

    @Test
    fun `no answer and a 502 are retried with backoff, then Discover appears`() =
        runTest {
            var calls = 0
            server.routes["GET" to ROWS] = {
                calls++
                when (calls) {
                    1 -> throw IOException("connection reset")
                    2 -> 502 to """{"message":"upstream"}"""
                    else -> 200 to rowsJson()
                }
            }
            val repository = ready()
            repository.meta.value.shouldBeNull()

            advanceTimeBy(2_500)
            calls shouldBe 2
            repository.meta.value.shouldBeNull()

            advanceTimeBy(4_500)
            calls shouldBe 3
            repository.meta.value.shouldNotBeNull()
        }

    @Test
    fun `offline Discover is hidden and nothing is asked, and back online it comes from the session answer`() =
        runTest {
            val repository = ready()
            repository.meta.value.shouldNotBeNull()

            rig.connection.value = ConnectionState.OFFLINE_NO_NETWORK
            runCurrent()
            repository.meta.value.shouldBeNull()

            rig.connection.value = ConnectionState.ONLINE
            runCurrent()
            repository.meta.value.shouldNotBeNull()
            rig.sent().count { it == "GET $ROWS" } shouldBe 1
        }

    @Test
    fun `a new session forgets the previous one's Discover`() =
        runTest {
            val repository = ready()
            repository.meta.value.shouldNotBeNull()
            server.routes["GET" to ROWS] = { 503 to "" }

            rig.session.signIn(userId = TestSession.USER_SAM, accessToken = "another-token")
            runCurrent()

            repository.meta.value.shouldBeNull()
        }

    @Test
    fun `a page maps library posters, TMDB posters, live downloads and requests`() =
        runTest {
            server.routes["GET" to "/Jellyboost/Discover/Rows/top10-8-all"] =
                { 200 to pageJson(page = 1, totalPages = 3) }
            val repository = ready()

            val page = (repository.row("top10-8-all", 1, DiscoverMediaType.MOVIE) as AppResult.Success).value

            lastUrl().queryParameter("page") shouldBe "1"
            lastUrl().queryParameter("type") shouldBe "movie"
            page.nextPage shouldBe 2
            page.week shouldBe LocalDate.of(2026, 12, 8)
            // A title of a media type this app does not know is dropped.
            page.items.map { it.tmdbId } shouldContainExactly listOf(1, 2)

            val owned = page.items[0]
            owned.jellyfinId shouldBe "00000000-0000-0000-0000-00000000d001"
            val poster =
                owned.poster
                    .shouldNotBeNull()
                    .url
                    .toHttpUrl()
            poster.encodedPath shouldBe "/Items/00000000-0000-0000-0000-00000000d001/Images/Primary"
            poster.queryParameter("tag") shouldBe "tag1"
            poster.queryParameter("maxWidth") shouldBe "400"
            poster.queryParameter("quality") shouldBe "90"
            poster.queryParameter("api_key").shouldBeNull()
            poster.toString() shouldNotContain TestSession.TOKEN
            owned.backdrop shouldBe DiscoverImage("https://image.tmdb.org/t/p/w1280/b1.jpg")
            owned.status shouldBe DiscoverStatus.AVAILABLE

            val missing = page.items[1]
            missing.poster shouldBe DiscoverImage("https://image.tmdb.org/t/p/w342/p2.jpg")
            // A status this app does not know reads missing.
            missing.status shouldBe DiscoverStatus.MISSING
            val download = missing.download.shouldNotBeNull().summary
            download.progress shouldBe 0.42f
            download.seasons shouldContainExactly listOf(2, 3)
            // The server's DateTime without its Z is UTC.
            download.eta shouldBe Instant.parse("2026-12-14T13:04:00Z")
            val request = missing.request.shouldNotBeNull()
            request.state shouldBe DiscoverRequestState.NOT_FOUND
            request.requestedBy shouldBe "Alex"
            missing.key shouldBe "tv:2"
        }

    @Test
    fun `an image URL never reaches a log, nor does an item carrying one`() =
        runTest {
            server.routes["GET" to "/Jellyboost/Discover/Recommendations"] = { 200 to pageJson() }
            val repository = ready()
            val item = (repository.recommendations(null, owned = true) as AppResult.Success).value.items[0]

            lastUrl().queryParameter("type") shouldBe "all"
            lastUrl().queryParameter("owned") shouldBe "true"
            item.poster.toString() shouldBe "DiscoverImage(<redacted>)"
            item.toString() shouldNotContain "192.168.1.10"
            item.toString() shouldNotContain "/Items/"
        }

    @Test
    fun `the live answer indexes statuses by key and drops the ones that say missing`() =
        runTest {
            server.routes["GET" to LIVE] = {
                200 to
                    """{"downloads":[],"requests":[],"statuses":{"available":["movie:1"],"partial":["tv:2"],
                    "requested":["movie:7"],"missing":["movie:9"]}}"""
            }
            val live = (ready().live() as AppResult.Success).value

            live.statuses shouldBe
                mapOf(
                    "movie:1" to DiscoverStatus.AVAILABLE,
                    "tv:2" to DiscoverStatus.PARTIAL,
                    "movie:7" to DiscoverStatus.REQUESTED,
                )
        }

    @Test
    fun `the search text goes in the query string, trimmed and capped, never in the path`() =
        runTest {
            server.routes["GET" to "/Jellyboost/Discover/Search"] = { 200 to pageJson() }
            val repository = ready()

            repository.search("  la/haine?x=1 ", DiscoverMediaType.TV, 2)

            lastUrl().encodedPath shouldBe "/Jellyboost/Discover/Search"
            lastUrl().queryParameter("query") shouldBe "la/haine?x=1"
            lastUrl().queryParameter("type") shouldBe "tv"
            lastUrl().queryParameter("page") shouldBe "2"

            repository.search("x".repeat(300), DiscoverMediaType.MOVIE, 1)
            lastUrl().queryParameter("query")?.length shouldBe 200
        }

    @Test
    fun `the catalogue asks for its filters and keeps the page in range`() =
        runTest {
            server.routes["GET" to "/Jellyboost/Discover/Catalog/8"] = { 200 to pageJson() }
            val repository = ready()

            repository.catalog(8, DiscoverMediaType.MOVIE, DiscoverSort.RATED, 28, 900)

            lastUrl().queryParameter("sort") shouldBe "rated"
            lastUrl().queryParameter("genre") shouldBe "28"
            lastUrl().queryParameter("page") shouldBe "500"

            repository.catalog(8, DiscoverMediaType.TV, DiscoverSort.POPULAR, null, 1)
            lastUrl().queryParameter("genre").shouldBeNull()
        }

    @Test
    fun `a row id that is not the server's own is refused before anything is sent`() =
        runTest {
            val repository = ready()
            val before = server.requests.size

            repository.row("../../Users", 1, null).shouldBeInstanceOf<AppResult.Failure>()

            server.requests.size shouldBe before
        }

    @Test
    fun `details leave season 0 out and keep the runtime`() =
        runTest {
            server.routes["GET" to "/Jellyboost/Discover/Details/tv/2"] = {
                200 to
                    """{"item":{"tmdbId":2,"mediaType":"tv","title":"Quiet Orchard"},"genres":["Drama"],"runtime":null,
                    "providers":["Streamer One"],"seasons":[{"seasonNumber":0,"episodeCount":3,"status":"missing"},
                    {"seasonNumber":1,"episodeCount":6,"status":"available"},{"seasonNumber":2,"episodeCount":6,
                    "status":"partial"}]}"""
            }
            val details = (ready().details(DiscoverMediaType.TV, 2) as AppResult.Success).value

            details.seasons.map { it.seasonNumber } shouldContainExactly listOf(1, 2)
            details.seasons.map { it.status } shouldContainExactly
                listOf(DiscoverStatus.AVAILABLE, DiscoverStatus.PARTIAL)
            details.runtime.shouldBeNull()
        }

    @Test
    fun `a trailer is the YouTube id the server knows, and none when it answers an empty object`() =
        runTest {
            server.routes["GET" to "/Jellyboost/Discover/Trailer/movie/1"] =
                { 200 to """{"youTubeId":"zrHUXEctQTc"}""" }
            server.routes["GET" to "/Jellyboost/Discover/Trailer/tv/2"] = { 200 to "{}" }
            val repository = ready()

            repository.trailer(DiscoverMediaType.MOVIE, 1) shouldBe AppResult.Success("zrHUXEctQTc")
            repository.trailer(DiscoverMediaType.TV, 2) shouldBe AppResult.Success(null)
        }

    @Test
    fun `a trailer id that is not shaped like a YouTube id is dropped`() =
        runTest {
            server.routes["GET" to "/Jellyboost/Discover/Trailer/movie/1"] = {
                200 to """{"youTubeId":"abc&list=evil"}"""
            }

            ready().trailer(DiscoverMediaType.MOVIE, 1) shouldBe AppResult.Success(null)
        }

    @Test
    fun `a request sends the seasons of a series only, and empty means all`() =
        runTest {
            server.routes["POST" to "/Jellyboost/Discover/Request"] = { 200 to """{"message":"ok"}""" }
            val repository = ready()

            repository.request(DiscoverMediaType.TV, 2, listOf(3, 2, 3)) shouldBe DiscoverRequestOutcome.Sent
            repository.request(DiscoverMediaType.TV, 2, emptyList()) shouldBe DiscoverRequestOutcome.Sent
            repository.request(DiscoverMediaType.MOVIE, 1, listOf(1)) shouldBe DiscoverRequestOutcome.Sent

            val bodies =
                server.requests
                    .filter { it.method == "POST" }
                    .map { Json.parseToJsonElement(server.bodyOf(it)).jsonObject }
            bodies[0]["seasons"].toString() shouldBe "[3,2]"
            bodies[0]["mediaType"].toString() shouldBe "\"tv\""
            bodies[0]["tmdbId"].toString() shouldBe "2"
            bodies[1]["seasons"] shouldBe JsonNull
            bodies[2]["seasons"] shouldBe JsonNull
        }

    @Test
    fun `a refused request says why, transient or not`() =
        runTest {
            val repository = ready()
            val cases =
                listOf(
                    403 to
                        Triple(
                            DiscoverRefusal.NOT_ALLOWED,
                            "You are not allowed to request titles: ask an administrator.",
                            false,
                        ),
                    409 to Triple(DiscoverRefusal.CONFLICT, "This movie is already available.", false),
                    503 to Triple(DiscoverRefusal.UNAVAILABLE, "Requests are not set up.", true),
                    502 to Triple(DiscoverRefusal.FAILED, "upstream", true),
                    400 to Triple(DiscoverRefusal.FAILED, "invalid request", false),
                )
            for ((status, expected) in cases) {
                server.enqueue(status, """{"message":"${expected.second}"}""")
                repository.request(DiscoverMediaType.MOVIE, 1, null) shouldBe
                    DiscoverRequestOutcome.Refused(expected.first, expected.second, expected.third)
            }

            server.enqueueNetworkDown()
            repository.searchAgain(DiscoverMediaType.MOVIE, 1, null) shouldBe
                DiscoverRequestOutcome.Refused(DiscoverRefusal.FAILED, null, true)
        }

    @Test
    fun `a request whose sheet went away still reaches the server`() =
        runTest {
            server.routes["POST" to "/Jellyboost/Discover/Search"] = { 200 to """{"message":"ok"}""" }
            val repository = ready()

            val caller =
                launch(
                    start = CoroutineStart.UNDISPATCHED,
                ) { repository.searchAgain(DiscoverMediaType.TV, 2, listOf(2)) }
            caller.cancel()
            runCurrent()

            rig.sent().last() shouldBe "POST /Jellyboost/Discover/Search"
        }

    @Test
    fun `a library poster's URL is built from the client's base and nothing else`() =
        runTest {
            server.routes["GET" to "/Jellyboost/Discover/Rows/new-8-tv"] = { 200 to pageJson() }
            val repository = ready()
            val poster = (repository.row("new-8-tv", 1, null) as AppResult.Success).value.items[0].poster!!

            poster.url shouldStartWith TestSession.SERVER_URL
        }
}
