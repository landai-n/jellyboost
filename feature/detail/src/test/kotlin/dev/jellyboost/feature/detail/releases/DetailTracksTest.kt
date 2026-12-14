package dev.jellyboost.feature.detail.releases

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.distribution.DistributionFeatures
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.releases.OutOfSyncOutcome
import dev.jellyboost.core.common.releases.ReleasesItem
import dev.jellyboost.core.common.releases.ReleasesRepository
import dev.jellyboost.core.common.releases.ReleasesSearch
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** The section's server half: when it reads, when it polls, and what each answer to Find and Stop shows. */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailTracksTest {
    private class FakeReleases : ReleasesRepository {
        override val available = MutableStateFlow(true)
        var item: ReleasesItem? = null
        var reads = 0
        var searchAnswer: AppResult<ReleasesSearch>? = null
        var stopAnswer: AppResult<Unit> = AppResult.Success(Unit)
        val calls = mutableListOf<String>()

        /** Holds the search's answer back while set, so a test sees the request in flight. */
        var gate: CompletableDeferred<Unit>? = null

        /** What a read answers instead of [item] while set: a 503, no answer. */
        var readFailure: AppError? = null

        override suspend fun releases(itemId: String): AppResult<ReleasesItem?> {
            reads++
            return readFailure?.let { AppResult.Failure(it) } ?: AppResult.Success(item)
        }

        override suspend fun search(itemId: String): AppResult<ReleasesSearch> {
            calls += "search:$itemId"
            gate?.await()
            return checkNotNull(searchAnswer)
        }

        override suspend fun stopSearch(itemId: String): AppResult<Unit> {
            calls += "stop:$itemId"
            return stopAnswer
        }

        override suspend fun outOfSync(itemId: String): OutOfSyncOutcome = OutOfSyncOutcome.NOTHING

        override suspend fun personLanguages(): List<String> = listOf("fr")
    }

    private val repository = FakeReleases()
    private var acquisition = true
    private val messages = mutableListOf<TracksMessage>()
    private var updates = 0
    private val subject =
        MutableStateFlow<TracksSubject?>(TracksSubject(ITEM, ItemType.MOVIE, Tracks(listOf("en"), emptyList())))

    private fun TestScope.tracks(): DetailTracks =
        DetailTracks(
            releases = repository,
            distribution =
                object : DistributionFeatures {
                    override val acquisition: Boolean get() = this@DetailTracksTest.acquisition
                },
            subject = subject,
            scope = backgroundScope,
            onMessage = { messages += it },
            onUpdated = { updates++ },
        ).also {
            it.start()
            runCurrent()
        }

    private fun walk(
        status: String,
        active: Boolean = true,
        currentTier: Int = 4,
    ) = ReleasesItem.Walk(id = 1, status = status, active = active, startTier = 4, currentTier = currentTier)

    private fun item(walk: ReleasesItem.Walk? = null) =
        ReleasesItem(
            itemId = ITEM,
            fileCount = 1,
            source = "live",
            ladder = "standard",
            betterTiers = listOf(1, 2, 3),
            summary =
                ReleasesItem.Summary(
                    known = 1,
                    worstTier = 4,
                    canImprove = true,
                    activeWalks = if (walk?.active == true) 1 else 0,
                    byTier = mapOf(4 to 1),
                ),
            files =
                listOf(
                    ReleasesItem.File(kind = "movie", tier = 4, effectiveTier = 4, dubStatus = "yes", walk = walk),
                ),
        )

    private val StateFlow<TracksSectionUi>.heading get() = value.heading

    @Test
    fun `the play build asks nothing and shows the file's own tracks`() =
        runTest {
            acquisition = false
            repository.item = item()

            val tracks = tracks()

            repository.reads shouldBe 0
            tracks.ui.heading shouldBe TracksHeading.None
            tracks.ui.value.audio shouldContainExactly listOf(TrackTag("en", TagStyle.HAS))
        }

    @Test
    fun `a stock server, another server's download and a page with no item ask nothing`() =
        runTest {
            repository.available.value = false
            tracks()
            repository.reads shouldBe 0

            subject.value = TracksSubject(ITEM, ItemType.MOVIE, null, foreign = true)
            runCurrent()
            repository.available.value = true
            runCurrent()
            repository.reads shouldBe 0
        }

    @Test
    fun `the offer is read when the page opens and on refresh`() =
        runTest {
            repository.item = item()
            val tracks = tracks()

            repository.reads shouldBe 1
            tracks.ui.heading.shouldBeInstanceOf<TracksHeading.Offer>()
            tracks.refresh()
            runCurrent()
            repository.reads shouldBe 2
        }

    @Test
    fun `polls every 3 s only while a search runs and the page is resumed`() =
        runTest {
            repository.item = item(walk("searching"))
            val tracks = tracks()

            advanceTimeBy(10_000)
            repository.reads shouldBe 1 // running, but the page is not in front

            tracks.onResume()
            advanceTimeBy(ACTIVE_POLL_MS + 1)
            repository.reads shouldBe 2
            advanceTimeBy(ACTIVE_POLL_MS)
            repository.reads shouldBe 3

            tracks.onPause()
            advanceTimeBy(10_000)
            repository.reads shouldBe 3
        }

    @Test
    fun `a poll the server cannot answer keeps the running search and keeps polling`() =
        runTest {
            repository.item = item(walk("searching"))
            val tracks = tracks()
            tracks.onResume()

            repository.readFailure = AppError.Server(503)
            advanceTimeBy(ACTIVE_POLL_MS + 1)
            tracks.ui.heading.shouldBeInstanceOf<TracksHeading.Running>()
            repository.readFailure = AppError.Network()
            advanceTimeBy(ACTIVE_POLL_MS)
            tracks.ui.heading.shouldBeInstanceOf<TracksHeading.Running>()

            repository.readFailure = null
            repository.item = item(walk("done", active = false, currentTier = 1))
            advanceTimeBy(ACTIVE_POLL_MS)
            repository.reads shouldBe 4
            tracks.ui.heading shouldBe TracksHeading.Updated
            updates shouldBe 1
        }

    @Test
    fun `nothing running, nothing polled`() =
        runTest {
            repository.item = item()
            val tracks = tracks()
            tracks.onResume()
            advanceTimeBy(30_000)
            repository.reads shouldBe 1
        }

    @Test
    fun `a search the page watched find a better copy reads the item again, once`() =
        runTest {
            repository.item = item(walk("downloading"))
            val tracks = tracks()
            tracks.onResume()

            repository.item = item(walk("done", active = false, currentTier = 1))
            advanceTimeBy(ACTIVE_POLL_MS + 1)
            tracks.ui.heading shouldBe TracksHeading.Updated
            updates shouldBe 1

            tracks.refresh()
            runCurrent()
            updates shouldBe 1
        }

    @Test
    fun `a search already done when the page opened is not news`() =
        runTest {
            repository.item = item(walk("done", active = false, currentTier = 1))
            tracks()
            updates shouldBe 0
        }

    @Test
    fun `Find starts the search and says so`() =
        runTest {
            repository.item = item()
            val tracks = tracks()
            repository.searchAnswer = AppResult.Success(ReleasesSearch(item(walk("queued")), 1, 0, 0))
            repository.gate = CompletableDeferred()

            tracks.find()
            runCurrent()
            tracks.ui.value.heading
                .shouldBeInstanceOf<TracksHeading.Running>()
            messages shouldBe emptyList()
            repository.gate?.complete(Unit)
            runCurrent()

            repository.calls shouldContainExactly listOf("search:$ITEM")
            messages shouldContainExactly listOf(TracksMessage.SEARCHING)
        }

    @Test
    fun `nothing better, from the answer or a 409, takes the offer away with the honest note`() =
        runTest {
            repository.item = item()
            val tracks = tracks()
            repository.searchAnswer = AppResult.Success(ReleasesSearch(item(), 0, 0, 1))
            tracks.find()
            runCurrent()
            tracks.ui.value.nothingFound shouldBe true
            tracks.ui.heading shouldBe TracksHeading.None
            messages shouldBe emptyList()
        }

    @Test
    fun `a 409 reads as nothing better too`() =
        runTest {
            repository.item = item()
            val tracks = tracks()
            repository.searchAnswer = AppResult.Failure(AppError.Server(409, reason = "already-best"))
            tracks.find()
            runCurrent()
            tracks.ui.value.nothingFound shouldBe true
        }

    @Test
    fun `no answer or a 5xx keeps the offer with the error line, a 403 says nothing and reads again`() =
        runTest {
            repository.item = item()
            val tracks = tracks()

            repository.searchAnswer = AppResult.Failure(AppError.Server(503))
            tracks.find()
            runCurrent()
            tracks.ui.value.failed shouldBe true
            tracks.ui.heading.shouldBeInstanceOf<TracksHeading.Offer>()

            repository.searchAnswer = AppResult.Failure(AppError.Network())
            tracks.find()
            runCurrent()
            tracks.ui.value.failed shouldBe true

            val readsBefore = repository.reads
            repository.searchAnswer = AppResult.Failure(AppError.Unauthorized())
            tracks.find()
            runCurrent()
            tracks.ui.value.failed shouldBe false
            repository.reads shouldBe readsBefore + 1
            messages shouldBe emptyList()
        }

    @Test
    fun `Stop ends the search, and a failed stop shows the error line`() =
        runTest {
            repository.item = item(walk("searching"))
            val tracks = tracks()

            tracks.stop()
            runCurrent()
            repository.calls shouldContainExactly listOf("stop:$ITEM")
            tracks.ui.value.failed shouldBe false

            repository.stopAnswer = AppResult.Failure(AppError.Server(502))
            tracks.stop()
            runCurrent()
            tracks.ui.value.failed shouldBe true
        }

    @Test
    fun `the play build's Find and Stop send nothing`() =
        runTest {
            acquisition = false
            val tracks = tracks()
            tracks.find()
            tracks.stop()
            runCurrent()
            repository.calls shouldBe emptyList()
        }

    private companion object {
        const val ITEM = "0123456789abcdef0123456789abcdef"
    }
}
