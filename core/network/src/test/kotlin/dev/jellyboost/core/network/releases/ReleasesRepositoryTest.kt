package dev.jellyboost.core.network.releases

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.releases.OutOfSyncOutcome
import dev.jellyboost.core.network.jellyboost.JellyboostServerFake
import dev.jellyboost.core.network.languages.LanguagesState
import dev.jellyboost.core.network.languages.TrackLanguagePreferences
import dev.jellyboost.core.network.languages.UserLanguageSettings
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
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReleasesRepositoryTest {
    private val server = JellyboostServerFake()
    private val rig = ReleasesRig(server)
    private val base = "/Jellyboost/Releases/${ReleasesIds.MOVIE}"

    private suspend fun TestScope.ready(): DefaultReleasesRepository {
        val repository = with(rig) { releases() }
        rig.session.signIn()
        runCurrent()
        return repository
    }

    private fun releasePaths() = rig.sent().filter { "/Releases/" in it }

    @Test
    fun `the tiers of an item are read once the gate confirms the server`() =
        runTest {
            server.routes["GET" to base] = { 200 to releasesJson(tier = 4) }
            val repository = ready()

            repository.available.value shouldBe true
            val item = (repository.releases(ReleasesIds.MOVIE) as AppResult.Success).value.shouldNotBeNull()

            item.fileCount shouldBe 1
            item.subLanguages shouldBe listOf("en", "fr")
            item.betterTiers shouldContainExactly listOf(1, 2, 3)
            item.summary.byTier shouldBe mapOf(4 to 1)
            item.files.single().effectiveTier shouldBe 4
            server.requests.last().header("Accept") shouldBe "application/json; profile=\"CamelCase\""
        }

    @Test
    fun `an account the server does not let search and an unranked item are absent`() =
        runTest {
            val repository = ready()
            for (status in listOf(401, 403, 404)) {
                server.enqueue(status, """{"reason":"unauthorized","message":"no"}""")
                repository.releases(ReleasesIds.MOVIE) shouldBe AppResult.Success(null)
            }
        }

    @Test
    fun `a grab service down is a failure, not an absence, so a page following a search keeps it`() =
        runTest {
            val repository = ready()
            for (status in listOf(502, 503)) {
                server.enqueue(status, """{"reason":"unreachable","message":"down"}""")
                repository.releases(ReleasesIds.MOVIE).shouldBeInstanceOf<AppResult.Failure>()
            }
        }

    @Test
    fun `a transient failure of the read is a failure, so the page can try again`() =
        runTest {
            val repository = ready()
            server.enqueueNetworkDown()
            repository.releases(ReleasesIds.MOVIE).shouldBeInstanceOf<AppResult.Failure>()
            server.enqueue(500, "")
            repository.releases(ReleasesIds.MOVIE).shouldBeInstanceOf<AppResult.Failure>()
        }

    @Test
    fun `a search answers with the item it started`() =
        runTest {
            val running = releasesJson(activeWalks = 1, walk = WALK_QUEUED)
            server.routes["POST" to "$base/Search"] = {
                200 to """{"started":1,"alreadyRunning":0,"nothingBetter":0,"item":$running}"""
            }
            val repository = ready()

            val search = (repository.search(ReleasesIds.MOVIE) as AppResult.Success).value

            search.started shouldBe 1
            search.item.summary.activeWalks shouldBe 1
            search.item.files
                .single()
                .walk
                ?.status shouldBe "queued"
            releasePaths() shouldContainExactly listOf("POST $base/Search")
        }

    @Test
    fun `a search refused as already the best keeps the server's reason`() =
        runTest {
            server.routes["POST" to "$base/Search"] = { 409 to """{"reason":"already-best","message":"x"}""" }
            val repository = ready()

            val failure = repository.search(ReleasesIds.MOVIE).shouldBeInstanceOf<AppResult.Failure>()

            val error = failure.error.shouldBeInstanceOf<AppError.Server>()
            error.statusCode shouldBe 409
            error.reason shouldBe "already-best"
        }

    @Test
    fun `stop sends a DELETE of the search`() =
        runTest {
            server.routes["DELETE" to "$base/Search"] = { 200 to """{"cancelled":1}""" }
            val repository = ready()

            repository.stopSearch(ReleasesIds.MOVIE) shouldBe AppResult.Success(Unit)
            releasePaths() shouldContainExactly listOf("DELETE $base/Search")
        }

    @Test
    fun `out of sync names what happened, as the web says it`() =
        runTest {
            val repository = ready()

            fun answer(
                code: Int,
                body: String,
            ) {
                server.routes["POST" to "$base/OutOfSync"] = { code to body }
            }

            answer(200, """{"reverted":[{"kind":"subs","language":"fr","status":"reverted"}]}""")
            repository.outOfSync(ReleasesIds.MOVIE) shouldBe OutOfSyncOutcome.REMOVED
            answer(200, """{"reverted":[{"kind":"subs","status":"reverted"},{"kind":"dub","status":"reverting"}]}""")
            repository.outOfSync(ReleasesIds.MOVIE) shouldBe OutOfSyncOutcome.REVERTING
            answer(200, """{"reverted":[{"kind":"file","status":"dry-run"}]}""")
            repository.outOfSync(ReleasesIds.MOVIE) shouldBe OutOfSyncOutcome.REMOVED
            answer(200, """{"reverted":[{"kind":"dub","status":"no-backup"}]}""")
            repository.outOfSync(ReleasesIds.MOVIE) shouldBe OutOfSyncOutcome.NOTHING
            answer(200, """{}""")
            repository.outOfSync(ReleasesIds.MOVIE) shouldBe OutOfSyncOutcome.FAILED
            answer(404, """{"reason":"nothing-to-undo","message":"Nothing was added to this file."}""")
            repository.outOfSync(ReleasesIds.MOVIE) shouldBe OutOfSyncOutcome.NOTHING
            answer(503, """{"reason":"unreachable","message":"down"}""")
            repository.outOfSync(ReleasesIds.MOVIE) shouldBe OutOfSyncOutcome.FAILED

            // No kind: the server decides what to put back.
            server.requests
                .last()
                .url.query shouldBe null
        }

    @Test
    fun `without acquisition features the search routes send nothing, while out of sync still works`() =
        runTest {
            val play = ReleasesRig(server, acquisitionEnabled = false)
            server.routes["POST" to "$base/OutOfSync"] =
                { 200 to """{"reverted":[{"kind":"subs","status":"reverted"}]}""" }
            val repository = with(play) { releases() }
            play.session.signIn()
            runCurrent()

            repository.releases(ReleasesIds.MOVIE) shouldBe AppResult.Success(null)
            repository.search(ReleasesIds.MOVIE).shouldBeInstanceOf<AppResult.Failure>()
            repository.stopSearch(ReleasesIds.MOVIE).shouldBeInstanceOf<AppResult.Failure>()
            repository.outOfSync(ReleasesIds.MOVIE) shouldBe OutOfSyncOutcome.REMOVED

            play.sent().filter { "/Releases/" in it } shouldContainExactly listOf("POST $base/OutOfSync")
        }

    @Test
    fun `the person's languages are the understood ones first, then the track preferences`() =
        runTest {
            val repository = ready()

            // Not read yet by the settings: the repository asks the server itself (the fake answers fr, en).
            repository.personLanguages() shouldContainExactly listOf("fr", "en")

            rig.languagesState.value =
                LanguagesState.Available(UserLanguageSettings("de", emptyList(), emptyList()), online = true)
            rig.trackPreferences = TrackLanguagePreferences(audio = "spa", subtitles = "ita")
            repository.personLanguages() shouldContainExactly listOf("es")

            rig.trackPreferences = TrackLanguagePreferences(audio = null, subtitles = null)
            repository.personLanguages() shouldContainExactly listOf("de")
        }

    @Test
    fun `a search, a stop and a report whose page went away still reach the server`() =
        runTest {
            val running = releasesJson(activeWalks = 1, walk = WALK_QUEUED)
            server.routes["POST" to "$base/Search"] = {
                200 to """{"started":1,"alreadyRunning":0,"nothingBetter":0,"item":$running}"""
            }
            server.routes["DELETE" to "$base/Search"] = { 200 to """{"cancelled":1}""" }
            server.routes["POST" to "$base/OutOfSync"] = { 200 to """{"reverted":[]}""" }
            val repository = ready()

            // Each caller is inside the call, waiting on its answer, when its page goes away.
            val calls: List<suspend () -> Unit> =
                listOf({ repository.search(ReleasesIds.MOVIE) }, { repository.stopSearch(ReleasesIds.MOVIE) }, {
                    repository.outOfSync(ReleasesIds.MOVIE)
                })
            for (call in calls) {
                val caller = launch(start = CoroutineStart.UNDISPATCHED) { call() }
                caller.cancel()
                runCurrent()
            }

            releasePaths() shouldContainExactly
                listOf("POST $base/Search", "DELETE $base/Search", "POST $base/OutOfSync")
        }

    @Test
    fun `an answer that lands after an account switch is dropped`() =
        runTest {
            val repository = ready()
            server.routes["GET" to base] = { 200 to releasesJson() }
            server.beforeAnswer = { request ->
                if (request.url.encodedPath == base) rig.session.signOut()
            }

            repository.releases(ReleasesIds.MOVIE).shouldBeInstanceOf<AppResult.Failure>()
        }

    private companion object {
        const val WALK_QUEUED =
            """{"id":7,"status":"queued","active":true,"startTier":4,"currentTier":4,"attempts":0,"progress":0,
            "message":null}"""
    }
}
