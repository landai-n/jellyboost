package dev.jellyboost.feature.detail.missing

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.distribution.DistributionFeatures
import dev.jellyboost.core.common.missing.MissingInfo
import dev.jellyboost.core.common.missing.MissingRepository
import dev.jellyboost.core.common.missing.MissingRequestOutcome
import dev.jellyboost.core.common.missing.MissingState
import dev.jellyboost.core.common.model.ItemType
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/** When the missing seasons and episodes are read, what a request sends and what the snackbar says after it. */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailMissingTest {
    private class FakeMissing : MissingRepository {
        override val available = MutableStateFlow(true)
        var info: MissingInfo? = null
        var reads = 0
        var outcome: MissingRequestOutcome = MissingRequestOutcome.Sent
        val sent = mutableListOf<Pair<List<Int>, List<MissingInfo.EpisodeRef>>>()

        /** Holds the answer back while set, so a test sees the request in flight. */
        var gate: CompletableDeferred<Unit>? = null

        /** What a read answers instead of [info] while set: a 502, no answer. */
        var readFailure: AppError? = null

        override suspend fun missing(itemId: String): AppResult<MissingInfo?> {
            reads++
            return readFailure?.let { AppResult.Failure(it) } ?: AppResult.Success(info)
        }

        override suspend fun request(
            itemId: String,
            seasons: List<Int>,
            episodes: List<MissingInfo.EpisodeRef>,
        ): MissingRequestOutcome {
            sent += seasons to episodes
            gate?.await()
            return outcome
        }
    }

    private val repository = FakeMissing()
    private var acquisition = true
    private val messages = mutableListOf<MissingMessage>()
    private var arrivals = 0
    private val subject =
        MutableStateFlow<MissingSubject?>(
            MissingSubject(
                itemId = "season-2",
                type = ItemType.SEASON,
                seasonNumber = 2,
                seasons = emptyList(),
                episodes = listOf(RealRef("e1", 1)),
            ),
        )

    private fun TestScope.missing(): DetailMissing =
        DetailMissing(
            repository = repository,
            distribution =
                object : DistributionFeatures {
                    override val acquisition: Boolean get() = this@DetailMissingTest.acquisition
                },
            subject = subject,
            scope = backgroundScope,
            onMessage = { messages += it },
            onArrived = { arrivals++ },
        ).also {
            it.start()
            runCurrent()
        }

    private fun info(vararg states: MissingState) =
        MissingInfo(
            canRequest = true,
            episodesKnown = true,
            seasons =
                listOf(
                    MissingInfo.Season(
                        seasonNumber = 2,
                        name = null,
                        episodeCount = 1 + states.size,
                        missingCount = states.size,
                        state = MissingState.PARTIAL,
                        progress = null,
                        episodes =
                            states.mapIndexed { index, state ->
                                MissingInfo.Episode(2, index + 2, null, null, state, null)
                            },
                    ),
                ),
        )

    @Test
    fun `refreshes every 15 s only while something is on its way and the page is resumed`() =
        runTest {
            repository.info = info(MissingState.REQUESTED)
            val missing = missing()
            repository.reads shouldBe 1

            advanceTimeBy(60_000)
            repository.reads shouldBe 1

            missing.onResume()
            advanceTimeBy(DetailMissing.MOVING_REFRESH_MS + 1)
            repository.reads shouldBe 2

            missing.onPause()
            advanceTimeBy(60_000)
            repository.reads shouldBe 2
        }

    @Test
    fun `a refresh the server cannot answer keeps the placeholders and keeps refreshing`() =
        runTest {
            repository.info = info(MissingState.REQUESTED)
            val missing = missing()
            missing.onResume()

            repository.readFailure = AppError.Server(502)
            advanceTimeBy(DetailMissing.MOVING_REFRESH_MS + 1)
            missing.ui.value.episodes.placed.size shouldBe 1
            advanceTimeBy(DetailMissing.MOVING_REFRESH_MS)
            repository.reads shouldBe 3
            missing.ui.value.episodes.placed.size shouldBe 1
        }

    @Test
    fun `nothing moving, nothing refreshed`() =
        runTest {
            repository.info = info(MissingState.MISSING)
            val missing = missing()
            missing.onResume()
            advanceTimeBy(60_000)
            repository.reads shouldBe 1
        }

    @Test
    fun `a stock server and the specials season ask nothing`() =
        runTest {
            repository.available.value = false
            missing()
            repository.reads shouldBe 0

            subject.value = subject.value?.copy(itemId = "season-0", seasonNumber = 0)
            runCurrent()
            repository.available.value = true
            runCurrent()
            repository.reads shouldBe 0
        }

    @Test
    fun `Request on one episode sends it, says so, and reads the states again`() =
        runTest {
            repository.info = info(MissingState.MISSING, MissingState.MISSING)
            val missing = missing()

            missing.requestEpisode(2, 3)
            runCurrent()

            repository.sent shouldContainExactly listOf(emptyList<Int>() to listOf(MissingInfo.EpisodeRef(2, 3)))
            messages shouldContainExactly listOf(MissingMessage.EpisodeRequested)
            repository.reads shouldBe 2
        }

    @Test
    fun `Request all sends every requestable episode, and the season request its number`() =
        runTest {
            repository.info = info(MissingState.MISSING, MissingState.REQUESTED, MissingState.MISSING)
            val missing = missing()

            missing.requestAll()
            runCurrent()
            missing.requestSeason(2)
            runCurrent()

            repository.sent shouldContainExactly
                listOf(
                    emptyList<Int>() to listOf(MissingInfo.EpisodeRef(2, 2), MissingInfo.EpisodeRef(2, 4)),
                    listOf(2) to emptyList(),
                )
            messages shouldContainExactly listOf(MissingMessage.EpisodesRequested(2), MissingMessage.SeasonRequested(2))
        }

    @Test
    fun `a refused request shows the server's sentence, or the generic one`() =
        runTest {
            repository.info = info(MissingState.MISSING)
            val missing = missing()

            repository.outcome = MissingRequestOutcome.Refused("Already requested.", transient = false)
            missing.requestEpisode(2, 2)
            runCurrent()
            repository.outcome = MissingRequestOutcome.Refused(null, transient = true)
            missing.requestEpisode(2, 2)
            runCurrent()

            messages shouldContainExactly
                listOf(MissingMessage.Failed("Already requested."), MissingMessage.Failed(null))
        }

    @Test
    fun `a request in flight disables its own button and is not sent twice`() =
        runTest {
            repository.info = info(MissingState.MISSING)
            val missing = missing()
            repository.gate = CompletableDeferred()

            missing.requestEpisode(2, 2)
            runCurrent()
            missing.ui.value.episodes.placed[0]
                .first.inFlight shouldBe true
            missing.requestEpisode(2, 2)
            runCurrent()
            repository.gate?.complete(Unit)
            runCurrent()

            repository.sent.size shouldBe 1
            missing.ui.value.episodes.placed[0]
                .first.inFlight shouldBe false
        }

    @Test
    fun `the play build shows the placeholders and sends nothing`() =
        runTest {
            acquisition = false
            repository.info = info(MissingState.MISSING)
            val missing = missing()

            missing.ui.value.episodes.placed.size shouldBe 1
            missing.requestEpisode(2, 2)
            missing.requestSeason(2)
            missing.requestAll()
            runCurrent()

            repository.sent shouldBe emptyList()
            messages shouldBe emptyList()
        }

    @Test
    fun `an entry shown as missing that becomes available asks the page to reload, once`() =
        runTest {
            repository.info = info(MissingState.DOWNLOADING)
            val missing = missing()
            arrivals shouldBe 0

            repository.info = info(MissingState.AVAILABLE)
            missing.refresh()
            runCurrent()
            arrivals shouldBe 1

            missing.refresh()
            runCurrent()
            arrivals shouldBe 1
        }

    @Test
    fun `the first read, and a still-missing entry, reload nothing`() =
        runTest {
            repository.info = info(MissingState.MISSING, MissingState.AVAILABLE)
            val missing = missing()
            missing.refresh()
            runCurrent()
            arrivals shouldBe 0
        }

    @Test
    fun `a season page never gets a placeholder season card, only its episodes`() =
        runTest {
            repository.info = info(MissingState.MISSING, MissingState.MISSING)
            val missing = missing()

            missing.ui.value.seasons shouldBe SeasonPlan()
            missing.ui.value.episodes.placed.size shouldBe 2
        }
}
