package dev.jellyboost.core.network.missing

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.missing.MissingInfo
import dev.jellyboost.core.common.missing.MissingRequestOutcome
import dev.jellyboost.core.common.missing.MissingState
import dev.jellyboost.core.network.jellyboost.JellyboostServerFake
import dev.jellyboost.core.network.releases.ReleasesIds
import dev.jellyboost.core.network.releases.ReleasesRig
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class MissingRepositoryTest {
    private val server = JellyboostServerFake()
    private val rig = ReleasesRig(server)
    private val base = "/Jellyboost/Discover/Missing/${ReleasesIds.SEASON}"

    private suspend fun TestScope.ready(): DefaultMissingRepository {
        val repository = with(rig) { missing() }
        rig.session.signIn()
        runCurrent()
        return repository
    }

    @Test
    fun `a season's missing episodes are read with their states, dates and progress`() =
        runTest {
            server.routes["GET" to base] = { 200 to SEASON_JSON }
            val repository = ready()

            val info = (repository.missing(ReleasesIds.SEASON) as AppResult.Success).value.shouldNotBeNull()

            info.canRequest shouldBe true
            info.episodesKnown shouldBe true
            val season = info.seasons.single()
            season.state shouldBe MissingState.PARTIAL
            season.episodes!!.map { it.state } shouldContainExactly
                listOf(MissingState.AVAILABLE, MissingState.MISSING, MissingState.DOWNLOADING, MissingState.AVAILABLE)
            season.episodes!![1].airDate shouldBe LocalDate.of(2025, 10, 8)
            season.episodes!![2].progress shouldBe 0.4f
            // A state the app does not know draws nothing.
            season.episodes!![3].episode shouldBe 9
        }

    @Test
    fun `401 and 404 mean nothing to show`() =
        runTest {
            val repository = ready()
            for (status in listOf(401, 404)) {
                server.enqueue(status, """{"message":"no"}""")
                repository.missing(ReleasesIds.SEASON) shouldBe AppResult.Success(null)
            }
        }

    @Test
    fun `502, 503 and no answer are failures, so a page keeps the placeholders it shows`() =
        runTest {
            val repository = ready()
            for (status in listOf(502, 503)) {
                server.enqueue(status, """{"message":"no"}""")
                repository.missing(ReleasesIds.SEASON).shouldBeInstanceOf<AppResult.Failure>()
            }
            server.enqueueNetworkDown()
            repository.missing(ReleasesIds.SEASON).shouldBeInstanceOf<AppResult.Failure>()
        }

    @Test
    fun `a request whose page went away still reaches the server`() =
        runTest {
            server.routes["POST" to "$base/Request"] = { 200 to """{"message":"ok"}""" }
            val repository = ready()

            // The caller is inside the call, waiting on its answer, when its page goes away.
            val caller =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    repository.request(ReleasesIds.SEASON, seasons = listOf(2), episodes = emptyList())
                }
            caller.cancel()
            runCurrent()

            server.requests.map { "${it.method} ${it.url.encodedPath}" } shouldContain "POST $base/Request"
        }

    @Test
    fun `a request posts the seasons and episodes in the server's own names`() =
        runTest {
            server.routes["POST" to "$base/Request"] = { 200 to """{"message":"ok"}""" }
            val repository = ready()

            repository.request(
                ReleasesIds.SEASON,
                seasons = listOf(2),
                episodes = listOf(MissingInfo.EpisodeRef(2, 3), MissingInfo.EpisodeRef(2, 6)),
            ) shouldBe MissingRequestOutcome.Sent

            val body = Json.parseToJsonElement(server.bodyOf(server.requests.last())).jsonObject
            body["seasons"]!!.jsonArray.map { it.jsonPrimitive.int } shouldContainExactly listOf(2)
            body["episodes"]!!.jsonArray.map {
                it.jsonObject["season"]!!.jsonPrimitive.int to it.jsonObject["episode"]!!.jsonPrimitive.int
            } shouldContainExactly listOf(2 to 3, 2 to 6)
        }

    @Test
    fun `a refusal carries the server's sentence and says whether trying later may help`() =
        runTest {
            val repository = ready()
            val refusal = "You are not allowed to request titles: ask an administrator."

            server.enqueue(403, """{"message":"$refusal"}""")
            repository.request(ReleasesIds.SEASON, listOf(2), emptyList()) shouldBe
                MissingRequestOutcome.Refused(message = refusal, transient = false)

            server.enqueue(409, """{"message":"Season 2 is already requested."}""")
            repository.request(ReleasesIds.SEASON, listOf(2), emptyList()) shouldBe
                MissingRequestOutcome.Refused(message = "Season 2 is already requested.", transient = false)

            server.enqueue(502, "")
            repository.request(ReleasesIds.SEASON, listOf(2), emptyList()) shouldBe
                MissingRequestOutcome.Refused(message = null, transient = true)

            server.enqueueNetworkDown()
            repository.request(ReleasesIds.SEASON, listOf(2), emptyList()) shouldBe
                MissingRequestOutcome.Refused(message = null, transient = true)
        }

    @Test
    fun `without acquisition features the list is read but a request is never sent`() =
        runTest {
            val play = ReleasesRig(server, acquisitionEnabled = false)
            server.routes["GET" to base] = { 200 to SEASON_JSON }
            val repository = with(play) { missing() }
            play.session.signIn()
            runCurrent()

            (repository.missing(ReleasesIds.SEASON) as AppResult.Success).value.shouldNotBeNull()
            repository.request(ReleasesIds.SEASON, listOf(2), emptyList()) shouldBe
                MissingRequestOutcome.Refused(message = null, transient = false)

            play.sent().filter { it.startsWith("POST") }.shouldBeEmpty()
        }

    private companion object {
        val SEASON_JSON =
            """
            {"canRequest":true,"episodesKnown":true,"seasons":[{"seasonNumber":2,"name":"Season 2","episodeCount":10,
            "missingCount":2,"state":"partial","progress":null,"episodes":[
            {"season":2,"episode":1,"name":"Lights Out","airDate":"2025-09-24","state":"available","progress":null},
            {"season":2,"episode":3,"name":"Cold Coffee","airDate":"2025-10-08","state":"missing","progress":null},
            {"season":2,"episode":5,"name":"Rounds","airDate":"2025-10-22","state":"downloading","progress":0.4},
            {"season":2,"episode":9,"name":null,"airDate":null,"state":"archived-somewhere","progress":null}]}]}
            """.trimIndent()
    }
}
