package dev.jellyboost.core.network.prune

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.prune.KeepForeverFlag
import dev.jellyboost.core.common.prune.KeepForeverState
import dev.jellyboost.core.common.prune.LeavingKind
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneChange
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.jellyboost.JellyboostServerFake
import dev.jellyboost.core.network.jellyboost.TestSession.Companion.USER_SAM
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class PruneRepositoryTest {
    private val server = JellyboostServerFake()
    private val rig = PruneRig(server)

    private var noticesBody =
        noticesJson(
            noticeJson(id = PruneIds.NOTICE_MOVIE, pruneAt = "2026-12-18T03:00:00.0000000Z"),
            noticeJson(
                id = PruneIds.NOTICE_SEASON,
                kind = "season",
                itemId = PruneIds.SEASON,
                seriesId = PruneIds.SERIES,
                title = "Night Shift S02",
                seriesName = "Night Shift",
                seasonNumber = 2,
                pruneAt = "2026-12-14T03:00:00.0000000Z",
            ),
            noticeJson(id = "0000000000000000000000000000a0ff", itemId = PruneIds.OTHER_MOVIE, state = "kept"),
        )

    init {
        server.routes["GET" to "$PRUNE/Notices"] = { 200 to noticesBody }
    }

    private fun prunePaths() =
        server.requests.map { "${it.method} ${it.url.encodedPath}" }.filter { it.contains("/Prune/") }

    private suspend fun TestScope.ready(): DefaultPruneRepository {
        val repository = with(rig) { repository() }
        rig.session.signIn()
        observe(repository)
        runCurrent()
        return repository
    }

    private fun DefaultPruneRepository.available() = leaving.value.shouldBeInstanceOf<LeavingState.Available>()

    // ---- reading -------------------------------------------------------------------------------------

    @Test
    fun `the pending notices are read once the gate confirms the server, soonest first`() =
        runTest {
            val repository = ready()

            val state = repository.available()
            state.canKeep shouldBe true
            state.loaded shouldBe true
            state.online shouldBe true
            state.notices.map { it.id } shouldContainExactly listOf(PruneIds.NOTICE_SEASON, PruneIds.NOTICE_MOVIE)
            val season = state.notices.first()
            season.kind shouldBe LeavingKind.SEASON
            season.displayTitle shouldBe "Night Shift"
            season.seasonNumber shouldBe 2
            season.pruneAtEpochMillis shouldBe Instant.parse("2026-12-14T03:00:00Z").toEpochMilli()
            prunePaths() shouldContainExactly listOf("GET $PRUNE/Notices")
        }

    @Test
    fun `a date the server writes without its Z is read as UTC`() =
        runTest {
            noticesBody = noticesJson(noticeJson(pruneAt = "2026-12-18T03:00:00.5"))
            val repository = ready()

            repository
                .available()
                .notices
                .single()
                .pruneAtEpochMillis shouldBe
                Instant.parse("2026-12-18T03:00:00.5Z").toEpochMilli()
        }

    @Test
    fun `a notice of an unknown kind or with an unreadable date is left out, not fatal`() =
        runTest {
            noticesBody =
                noticesJson(
                    noticeJson(id = PruneIds.NOTICE_MOVIE),
                    noticeJson(id = PruneIds.NOTICE_SEASON, kind = "episode"),
                    noticeJson(id = PruneIds.NOTICE_REPLACEMENT, pruneAt = "soon"),
                )
            val repository = ready()

            repository.available().notices.map { it.id } shouldContainExactly listOf(PruneIds.NOTICE_MOVIE)
        }

    @Test
    fun `a transient failure is retried with backoff, a refusal is not retried on its own and keeps the notices`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            server.enqueue(200, server.languagesBody)
            server.enqueue(503)
            observe(repository)
            runCurrent()

            repository.available().loaded shouldBe false
            advanceTimeBy(2.seconds)
            runCurrent()
            repository.available().notices shouldHaveSize 2

            repository.refreshNotices()
            server.enqueue(403)
            runCurrent()
            advanceTimeBy(600.seconds)
            runCurrent()
            prunePaths() shouldHaveSize 3
            repository.available().notices shouldHaveSize 2

            repository.refreshNotices()
            runCurrent()
            prunePaths() shouldHaveSize 4
        }

    @Test
    fun `the backoff doubles up to five minutes and no further`() =
        runTest {
            server.routes["GET" to "$PRUNE/Notices"] = { 503 to "" }
            val repository = ready()

            prunePaths() shouldHaveSize 1
            // 2 + 4 + 8 + 16 + 32 + 64 + 128 + 256 s, then the 300 s cap.
            advanceTimeBy(511.seconds)
            runCurrent()
            prunePaths() shouldHaveSize 9
            advanceTimeBy(298.seconds)
            runCurrent()
            prunePaths() shouldHaveSize 9
            advanceTimeBy(2.seconds)
            runCurrent()
            prunePaths() shouldHaveSize 10
            advanceTimeBy(300.seconds)
            runCurrent()
            prunePaths() shouldHaveSize 11
        }

    @Test
    fun `a refresh cuts a retry wait short`() =
        runTest {
            server.routes["GET" to "$PRUNE/Notices"] = { 503 to "" }
            val repository = ready()
            advanceTimeBy(511.seconds)
            runCurrent()
            val before = prunePaths().size

            server.routes["GET" to "$PRUNE/Notices"] = { 200 to noticesBody }
            repository.refreshNotices()
            runCurrent()

            prunePaths().size shouldBe before + 1
            repository.available().notices shouldHaveSize 2
        }

    @Test
    fun `a stale refresh reads again only once the last read is five minutes old`() =
        runTest {
            val repository = ready()

            repository.refreshNoticesIfStale()
            runCurrent()
            prunePaths() shouldHaveSize 1

            advanceTimeBy(301.seconds)
            repository.refreshNoticesIfStale()
            runCurrent()
            prunePaths() shouldHaveSize 2
        }

    @Test
    fun `after signing out and in again a fresh observer reads Unknown first, never the old account's notices`() =
        runTest {
            val repository = with(rig) { repository() }
            rig.session.signIn()
            val home = observe(repository)
            runCurrent()
            repository.available().notices shouldHaveSize 2
            home.cancel()
            rig.session.signOut()
            advanceTimeBy(10.seconds)
            runCurrent()

            rig.session.signIn(userId = USER_SAM)
            val seen = mutableListOf<LeavingState>()
            backgroundScope.launch { repository.leaving.collect { seen += it } }
            runCurrent()

            seen.first() shouldBe LeavingState.Unknown
        }

    @Test
    fun `a 404 from the notices makes the surface absent for the session and stops every other request`() =
        runTest {
            server.routes.remove("GET" to "$PRUNE/Notices")
            val repository = ready()

            repository.leaving.value shouldBe LeavingState.Absent
            repository.keepForeverState(PruneIds.MOVIE) shouldBe AppResult.Success(null)
            repository.keepForeverStates(listOf(PruneIds.MOVIE)) shouldBe AppResult.Success(null)
            prunePaths() shouldContainExactly listOf("GET $PRUNE/Notices")
        }

    @Test
    fun `offline the notices read earlier stay, marked offline, and nothing is read`() =
        runTest {
            val repository = ready()
            rig.connection.value = ConnectionState.OFFLINE_NO_NETWORK
            runCurrent()

            val state = repository.available()
            state.online shouldBe false
            state.notices shouldHaveSize 2
            prunePaths() shouldHaveSize 1
        }

    // ---- keep ----------------------------------------------------------------------------------------

    @Test
    fun `keep removes the notice at once, ignores the answer's replacements and reads the filtered notices`() =
        runTest {
            server.routes["POST" to "$PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep"] = {
                // The server does not filter replacements for the caller: one this account may not see.
                200 to
                    """
                    {"kept":${noticeJson(state = "kept", resolvedAt = Instant.now().toString())},
                    "replacements":[${noticeJson(id = PruneIds.NOTICE_REPLACEMENT, itemId = PruneIds.OTHER_MOVIE)}]}
                    """.trimIndent()
            }
            val repository = ready()
            server.routes["GET" to "$PRUNE/Notices"] = { 503 to "" }

            repository.keep(PruneIds.NOTICE_MOVIE).shouldBeInstanceOf<AppResult.Success<*>>()
            runCurrent()

            repository.available().notices.map { it.id } shouldContainExactly listOf(PruneIds.NOTICE_SEASON)
            runCurrent()
            server.routes["GET" to "$PRUNE/Notices"] = {
                200 to noticesJson(noticeJson(id = PruneIds.NOTICE_SEASON, itemId = PruneIds.SEASON))
            }
            advanceTimeBy(3.seconds)
            runCurrent()
            repository.available().notices.map { it.id } shouldContainExactly listOf(PruneIds.NOTICE_SEASON)
            prunePaths().count { it == "GET $PRUNE/Notices" } shouldBe 3
        }

    @Test
    fun `a keep is this call's only when the server stamps it now, and for this account`() =
        runTest {
            var kept = noticeJson(state = "kept", resolvedAt = Instant.now().toString())
            server.routes["POST" to "$PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep"] = {
                200 to """{"kept":$kept,"replacements":[]}"""
            }
            val repository = ready()

            fun byThisCall(result: AppResult<PruneChange<Unit>>) =
                result.shouldBeInstanceOf<AppResult.Success<PruneChange<Unit>>>().value.byThisCall

            byThisCall(repository.keep(PruneIds.NOTICE_MOVIE)) shouldBe true
            kept = noticeJson(state = "kept", resolvedAt = "2020-01-01T00:00:00Z")
            byThisCall(repository.keep(PruneIds.NOTICE_MOVIE)) shouldBe false
            kept = noticeJson(state = "kept", resolvedAt = Instant.now().toString(), resolvedByName = "sam")
            byThisCall(repository.keep(PruneIds.NOTICE_MOVIE)) shouldBe false
            kept = noticeJson(state = "kept", resolvedAt = Instant.now().toString(), resolvedByName = "alex")
            byThisCall(repository.keep(PruneIds.NOTICE_MOVIE)) shouldBe true
            kept = noticeJson(state = "kept")
            byThisCall(repository.keep(PruneIds.NOTICE_MOVIE)) shouldBe false
        }

    @Test
    fun `a 409 on keep fails without a retry and reads the notices again`() =
        runTest {
            server.routes["POST" to "$PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep"] = {
                409 to "\"The title is no longer leaving.\""
            }
            val repository = ready()

            val result = repository.keep(PruneIds.NOTICE_MOVIE)
            runCurrent()

            val error = result.shouldBeInstanceOf<AppResult.Failure>().error.shouldBeInstanceOf<AppError.Server>()
            error.statusCode shouldBe 409
            prunePaths() shouldContainExactly
                listOf("GET $PRUNE/Notices", "POST $PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep", "GET $PRUNE/Notices")
        }

    @Test
    fun `a 404 on keep (a notice this account may not see) reads the notices again too`() =
        runTest {
            server.routes["POST" to "$PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep"] = { 404 to "" }
            val repository = ready()

            repository.keep(PruneIds.NOTICE_MOVIE).shouldBeInstanceOf<AppResult.Failure>()
            runCurrent()

            prunePaths() shouldContainExactly
                listOf("GET $PRUNE/Notices", "POST $PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep", "GET $PRUNE/Notices")
            repository.leaving.value.shouldBeInstanceOf<LeavingState.Available>()
        }

    @Test
    fun `a keep whose caller went away still lands`() =
        runTest {
            server.routes["POST" to "$PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep"] = {
                noticesBody = noticesJson(noticeJson(id = PruneIds.NOTICE_SEASON, itemId = PruneIds.SEASON))
                200 to """{"kept":${noticeJson(state = "kept")},"replacements":[]}"""
            }
            val repository = ready()

            val caller = launch { repository.keep(PruneIds.NOTICE_MOVIE) }
            runCurrent()
            caller.cancel()
            runCurrent()

            repository.available().notices.map { it.id } shouldContainExactly listOf(PruneIds.NOTICE_SEASON)
        }

    @Test
    fun `a keep answered after another account signed in is not recorded for the new one`() =
        runTest {
            server.routes["POST" to "$PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep"] = {
                rig.session.signIn(userId = USER_SAM)
                noticesBody = noticesJson(noticeJson(id = PruneIds.NOTICE_REPLACEMENT, itemId = PruneIds.OTHER_MOVIE))
                200 to """{"kept":${noticeJson(state = "kept")},"replacements":[]}"""
            }
            val repository = ready()

            repository.keep(PruneIds.NOTICE_MOVIE).shouldBeInstanceOf<AppResult.Failure>()
            runCurrent()

            // The new account's row holds only what was read for it: nothing of the first account's.
            repository.available().notices.map { it.id } shouldContainExactly listOf(PruneIds.NOTICE_REPLACEMENT)
        }

    @Test
    fun `an undo puts the notice back and reads the notices again`() =
        runTest {
            server.routes["POST" to "$PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep"] = {
                200 to """{"kept":${noticeJson(state = "kept")},"replacements":[]}"""
            }
            server.routes["DELETE" to "$PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep"] = { 200 to noticeJson() }
            val repository = ready()
            repository.keep(PruneIds.NOTICE_MOVIE)
            runCurrent()

            repository.undoKeep(PruneIds.NOTICE_MOVIE) shouldBe AppResult.Success(Unit)
            runCurrent()

            repository.available().notices.map { it.id } shouldContainExactly
                listOf(PruneIds.NOTICE_SEASON, PruneIds.NOTICE_MOVIE)
            prunePaths().last() shouldBe "GET $PRUNE/Notices"
        }

    @Test
    fun `a failed undo reads the notices again too`() =
        runTest {
            server.routes["DELETE" to "$PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep"] = { 409 to "" }
            val repository = ready()

            repository.undoKeep(PruneIds.NOTICE_MOVIE).shouldBeInstanceOf<AppResult.Failure>()
            runCurrent()

            prunePaths() shouldContainExactly
                listOf(
                    "GET $PRUNE/Notices",
                    "DELETE $PRUNE/Notices/${PruneIds.NOTICE_MOVIE}/Keep",
                    "GET $PRUNE/Notices",
                )
        }

    @Test
    fun `an id that is not a GUID is refused before anything is sent`() =
        runTest {
            val repository = ready()

            repository.keep("../../Users").shouldBeInstanceOf<AppResult.Failure>()
            prunePaths().none { it.startsWith("POST") } shouldBe true
        }

    // ---- keep forever --------------------------------------------------------------------------------

    @Test
    fun `the keep-forever state of one title is read, and a 404 reads as nothing to show`() =
        runTest {
            server.routes["GET" to "$PRUNE/KeepForever/${PruneIds.MOVIE}"] = {
                200 to keepForeverJson(PruneIds.MOVIE, kept = true, enabled = false)
            }
            val repository = ready()

            repository.keepForeverState(PruneIds.MOVIE) shouldBe
                AppResult.Success(
                    KeepForeverState(PruneIds.MOVIE, kept = true, inherited = false, canChange = true, enabled = false),
                )
            repository.keepForeverState(PruneIds.OTHER_MOVIE) shouldBe AppResult.Success(null)
            repository.leaving.value.shouldBeInstanceOf<LeavingState.Available>()
        }

    @Test
    fun `keeping forever posts, letting go deletes, and either reads the notices again`() =
        runTest {
            server.routes["POST" to "$PRUNE/KeepForever/${PruneIds.MOVIE}"] = {
                200 to keepForeverJson(PruneIds.MOVIE, kept = true)
            }
            server.routes["DELETE" to "$PRUNE/KeepForever/${PruneIds.MOVIE}"] = {
                200 to keepForeverJson(PruneIds.MOVIE, kept = false)
            }
            val repository = ready()

            repository.setKeepForever(PruneIds.MOVIE, keep = true).shouldBeInstanceOf<AppResult.Success<*>>()
            runCurrent()
            repository.setKeepForever(PruneIds.MOVIE, keep = false).shouldBeInstanceOf<AppResult.Success<*>>()
            runCurrent()

            prunePaths() shouldContainExactly
                listOf(
                    "GET $PRUNE/Notices",
                    "POST $PRUNE/KeepForever/${PruneIds.MOVIE}",
                    "GET $PRUNE/Notices",
                    "DELETE $PRUNE/KeepForever/${PruneIds.MOVIE}",
                    "GET $PRUNE/Notices",
                )
        }

    @Test
    fun `keeping a series forever drops its seasons' notices at once and announces the change`() =
        runTest {
            server.routes["POST" to "$PRUNE/KeepForever/${PruneIds.SERIES}"] = {
                200 to keepForeverJson(PruneIds.SERIES, kept = true, kind = "series", keptAt = Instant.now().toString())
            }
            val repository = ready()
            val changes = mutableListOf<KeepForeverState>()
            backgroundScope.launch { repository.keepForeverChanges.collect { changes += it } }
            runCurrent()
            server.routes["GET" to "$PRUNE/Notices"] = { 503 to "" }

            val change = repository.setKeepForever(PruneIds.SERIES, keep = true)
            runCurrent()

            change.shouldBeInstanceOf<AppResult.Success<PruneChange<KeepForeverState>>>().value.byThisCall shouldBe true
            repository.available().notices.map { it.id } shouldContainExactly listOf(PruneIds.NOTICE_MOVIE)
            runCurrent()
            changes.map { it.itemId to it.kept } shouldContainExactly listOf(PruneIds.SERIES to true)
        }

    @Test
    fun `a keep forever already made, inherited, or made by someone else is not this call's`() =
        runTest {
            var answer = keepForeverJson(PruneIds.MOVIE, kept = true, keptAt = "2020-01-01T00:00:00Z")
            server.routes["POST" to "$PRUNE/KeepForever/${PruneIds.MOVIE}"] = { 200 to answer }
            val repository = ready()

            suspend fun byThisCall() =
                repository
                    .setKeepForever(PruneIds.MOVIE, keep = true)
                    .shouldBeInstanceOf<AppResult.Success<PruneChange<KeepForeverState>>>()
                    .value.byThisCall

            byThisCall() shouldBe false
            answer = keepForeverJson(PruneIds.MOVIE, kept = true, inherited = true, keptAt = Instant.now().toString())
            byThisCall() shouldBe false
            answer = keepForeverJson(PruneIds.MOVIE, kept = true, keptAt = Instant.now().toString(), keptByName = "sam")
            byThisCall() shouldBe false
            answer =
                keepForeverJson(PruneIds.MOVIE, kept = true, keptAt = Instant.now().toString(), keptByName = "alex")
            byThisCall() shouldBe true
        }

    @Test
    fun `a batched read is sent in chunks of at most 500 and merged`() =
        runTest {
            val bodies = mutableListOf<List<String>>()
            server.routes["POST" to "$PRUNE/KeepForever/States"] = { request: Request ->
                val ids =
                    Json
                        .parseToJsonElement(server.bodyOf(request))
                        .jsonObject["ItemIds"]!!
                        .jsonArray
                        .map { it.toString().trim('"') }
                bodies += ids
                val kept = ids.joinToString(",") { """"$it":{"kept":true,"inherited":false}""" }
                200 to """{"canChange":true,"enabled":true,"kept":{$kept}}"""
            }
            val repository = ready()
            val ids = List(1_200) { index -> "%08x-0000-0000-0000-000000000000".format(index) }

            val states = repository.keepForeverStates(ids).shouldBeInstanceOf<AppResult.Success<*>>().value
            val read = states.shouldBeInstanceOf<dev.jellyboost.core.common.prune.KeepForeverStates>()

            bodies.map { it.size } shouldContainExactly listOf(500, 500, 200)
            bodies.flatten().first() shouldBe "00000000000000000000000000000000"
            read.flags.size shouldBe 1_200
            read.flagOf(ids.last()) shouldBe KeepForeverFlag(kept = true, inherited = false)
        }

    @Test
    fun `a failing chunk fails the whole batched read`() =
        runTest {
            server.routes["POST" to "$PRUNE/KeepForever/States"] = { 503 to "" }
            val repository = ready()

            repository.keepForeverStates(listOf(PruneIds.MOVIE)).shouldBeInstanceOf<AppResult.Failure>()
        }

    @Test
    fun `signed out, nothing is sent`() =
        runTest {
            val repository = with(rig) { repository() }

            repository.keepForeverStates(listOf(PruneIds.MOVIE)) shouldBe AppResult.Success(null)
            repository.keep(PruneIds.NOTICE_MOVIE).shouldBeInstanceOf<AppResult.Failure>()
            server.requests.shouldBeEmpty()
            repository
                .keepForeverState(PruneIds.MOVIE)
                .shouldBeInstanceOf<AppResult.Success<*>>()
                .value
                .shouldBeNull()
        }

    private companion object {
        const val PRUNE = "/Jellyboost/Prune"
    }
}
