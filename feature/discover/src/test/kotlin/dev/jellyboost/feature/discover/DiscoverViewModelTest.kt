package dev.jellyboost.feature.discover

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.PagingData
import androidx.paging.testing.asSnapshot
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverDownload
import dev.jellyboost.core.common.discover.DiscoverDownloadEntry
import dev.jellyboost.core.common.discover.DiscoverGenre
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverLive
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverPage
import dev.jellyboost.core.common.discover.DiscoverSort
import dev.jellyboost.core.common.discover.DiscoverStatus
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverViewModelTest {
    @JvmField
    @RegisterExtension
    val main = MainDispatcherExtension(StandardTestDispatcher())

    private val repository = FakeDiscoverRepository()
    private val preference =
        object : DiscoverTypePreference {
            var stored = DiscoverMediaType.MOVIE

            override fun read() = stored

            override fun write(type: DiscoverMediaType) {
                stored = type
            }
        }
    private val launch = DiscoverLaunch()

    private val store = ViewModelStore()

    /** Through a store cleared when the test ends, so the view model's polling stops with it. */
    private fun TestScope.viewModel(): DiscoverViewModel =
        ViewModelProvider(
            store,
            viewModelFactory {
                initializer {
                    DiscoverViewModel(
                        repository,
                        preference,
                        launch,
                        { testScheduler.currentTime },
                        SavedStateHandle(),
                    )
                }
            },
        )[DiscoverViewModel::class.java]

    /** [runTest] that clears the view models before it waits for the scheduler to go idle. */
    private fun vmTest(body: suspend TestScope.() -> Unit) =
        runTest {
            try {
                body()
            } finally {
                store.clear()
            }
        }

    @Test
    fun `nothing is drawn and nothing asked while Discover is absent`() =
        vmTest {
            val vm = viewModel()
            vm.onResume()
            advanceTimeBy(60_000)

            vm.ui.value.shouldBeNull()
            repository.calls.shouldBeEmpty()
        }

    @Test
    fun `Featured stays skeleton until the live rows, the recommendations and the first three rows answered`() =
        vmTest {
            val gate = CompletableDeferred<Unit>()
            repository.rowPages = { rowId, _, _ ->
                if (rowId == Fixtures.newTwo.id) gate.await()
                Fixtures.page(Fixtures.movie(1))
            }
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            vm.onResume()
            runCurrent()

            vm.ui.value!!
                .featured!!
                .settled shouldBe false

            gate.complete(Unit)
            runCurrent()

            val featured = vm.ui.value!!.featured!!
            featured.settled shouldBe true
            // The movie page's Featured: Top 10s and new releases of both media types, not the series-only row.
            featured.rows.map { it.row.id } shouldContainExactly listOf("top10-8-all", "new-8-all", "new-9-movie")
        }

    @Test
    fun `a slow service does not hold Featured past four seconds`() =
        vmTest {
            val never = CompletableDeferred<Unit>()
            repository.rowPages = { _, _, _ ->
                never.await()
                Fixtures.page()
            }
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            vm.onResume()
            advanceTimeBy(3_900)
            vm.ui.value!!
                .featured!!
                .settled shouldBe false

            advanceTimeBy(200)
            vm.ui.value!!
                .featured!!
                .settled shouldBe true
            vm.ui.value!!
                .featured!!
                .rows
                .all { it.loading } shouldBe true
        }

    @Test
    fun `an empty or failed row draws nothing, a loaded one its titles with the live status over them`() =
        vmTest {
            repository.rowPages = { rowId, _, _ ->
                when (rowId) {
                    Fixtures.top10.id -> Fixtures.page(Fixtures.movie(1), Fixtures.movie(2))
                    Fixtures.newOne.id -> Fixtures.page()
                    else -> AppResult.Failure(AppError.Server(502))
                }
            }
            repository.liveAnswer =
                AppResult.Success(DiscoverLive(emptyList(), emptyList(), mapOf("movie:2" to DiscoverStatus.AVAILABLE)))
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            vm.onResume()
            runCurrent()

            val rows =
                vm.ui.value!!
                    .featured!!
                    .rows
            rows[0].items.map { it.status } shouldContainExactly
                listOf(DiscoverStatus.MISSING, DiscoverStatus.AVAILABLE)
            rows[1].hidden shouldBe true
            rows[2].hidden shouldBe true
        }

    @Test
    fun `no configured row for the media type says Nothing here yet`() =
        vmTest {
            repository.meta.value = Fixtures.meta(rows = listOf(Fixtures.newTv), recommendations = false)
            val vm = viewModel()
            runCurrent()

            vm.ui.value!!
                .featured!!
                .empty shouldBe true
            repository.calls shouldNotContain "recommendations(movie,false)"
        }

    @Test
    fun `Downloading now and Requested keep the media type shown`() =
        vmTest {
            val entry = DiscoverDownloadEntry(null, "downloading", 0.4f, 10, 6, null, emptyList(), 0)
            repository.liveAnswer =
                AppResult.Success(
                    DiscoverLive(
                        downloads =
                            listOf(
                                Fixtures.movie(1).copy(download = DiscoverDownload(entry, emptyList())),
                                Fixtures.series(2).copy(download = DiscoverDownload(entry, emptyList())),
                            ),
                        requests = listOf(Fixtures.series(3)),
                        statuses = emptyMap(),
                    ),
                )
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            vm.onResume()
            runCurrent()

            vm.ui.value!!
                .featured!!
                .downloading
                .map { it.tmdbId } shouldContainExactly listOf(1)
            vm.ui.value!!
                .featured!!
                .requested
                .shouldBeEmpty()

            vm.selectType(DiscoverMediaType.TV)
            runCurrent()
            vm.ui.value!!
                .featured!!
                .downloading
                .map { it.tmdbId } shouldContainExactly listOf(2)
            vm.ui.value!!
                .featured!!
                .requested
                .map { it.tmdbId } shouldContainExactly listOf(3)
        }

    @Test
    fun `the media type is remembered, and switching it reloads the rows and resets the genre`() =
        vmTest {
            preference.stored = DiscoverMediaType.TV
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            runCurrent()
            vm.ui.value!!.type shouldBe DiscoverMediaType.TV
            repository.calls shouldContain "row(top10-8-all,1,tv)"

            vm.selectService(8)
            vm.selectGenre(18)
            vm.selectSort(DiscoverSort.RATED)
            vm.selectType(DiscoverMediaType.MOVIE)
            runCurrent()

            preference.stored shouldBe DiscoverMediaType.MOVIE
            vm.view.value shouldBe
                DiscoverView(DiscoverMediaType.MOVIE, service = 8, sort = DiscoverSort.RATED, genre = null)
            repository.calls shouldContain "row(top10-8-all,1,movie)"
        }

    @Test
    fun `a service shows its own rows and its genres by name, and another service starts from its defaults`() =
        vmTest {
            repository.genreLists =
                {
                    AppResult.Success(
                        listOf(DiscoverGenre(35, "Comedy"), DiscoverGenre(18, "Drama"), DiscoverGenre(28, "Action")),
                    )
                }
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            vm.selectService(8)
            runCurrent()

            val service =
                vm.ui.value!!
                    .service
                    .shouldNotBeNull()
            service.rows.map { it.row.id } shouldContainExactly listOf("top10-8-all", "new-8-all", "recent-8-all")
            service.genres.map { it.name } shouldContainExactly listOf("Action", "Comedy", "Drama")
            vm.ui.value!!
                .featured
                .shouldBeNull()

            vm.selectGenre(35)
            vm.selectSort(DiscoverSort.RECENT)
            vm.selectService(9)
            runCurrent()
            vm.view.value shouldBe DiscoverView(DiscoverMediaType.MOVIE, service = 9)
        }

    @Test
    fun `a genre the media type does not have reads as all genres, in the screen and in the catalogue query`() =
        vmTest {
            repository.genreLists = { AppResult.Success(listOf(DiscoverGenre(28, "Action"))) }
            repository.catalogPages = { Fixtures.page(Fixtures.movie(1)) }
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            vm.selectService(8)
            vm.selectGenre(99)
            runCurrent()

            vm.ui.value!!
                .service!!
                .activeGenre
                .shouldBeNull()
            vm.catalogItems.asSnapshot()
            repository.calls shouldContain "catalog(8,movie,popular,null,1)"
        }

    @Test
    fun `the catalogue pages until the last page and leaves out a title a later page repeats`() =
        vmTest {
            repository.genreLists = { AppResult.Success(listOf(DiscoverGenre(28, "Action"))) }
            repository.catalogPages = { page ->
                when (page) {
                    1 -> Fixtures.page(Fixtures.movie(1), Fixtures.movie(2), page = 1, totalPages = 2)
                    else -> Fixtures.page(Fixtures.movie(2), Fixtures.movie(3), page = 2, totalPages = 2)
                }
            }
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            vm.selectService(8)
            vm.selectSort(DiscoverSort.RATED)
            vm.selectGenre(28)
            runCurrent()

            val items = vm.catalogItems.asSnapshot { scrollTo(index = 2) }

            items.map { it.tmdbId } shouldContainExactly listOf(1, 2, 3)
            repository.calls.filter { it.startsWith("catalog") } shouldContainExactly
                listOf("catalog(8,movie,rated,28,1)", "catalog(8,movie,rated,28,2)")
        }

    @Test
    fun `See all pages through the row with its week, and Back returns to the tab`() =
        vmTest {
            repository.rowPages = { _, page, _ ->
                AppResult.Success(
                    DiscoverPage(
                        listOf(Fixtures.movie(page * 10), Fixtures.movie(page * 10 + 1)),
                        page = page,
                        totalPages = 3,
                        week = java.time.LocalDate.of(2026, 12, 8),
                    ),
                )
            }
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            runCurrent()
            vm.openSeeAll(Fixtures.top10.id)
            runCurrent()

            vm.ui.value!!
                .seeAll!!
                .row shouldBe Fixtures.top10
            vm.ui.value!!
                .seeAll!!
                .week shouldBe java.time.LocalDate.of(2026, 12, 8)
            vm.ui.value!!
                .featured
                .shouldBeNull()
            val items = vm.seeAllItems.asSnapshot { scrollTo(index = 5) }
            items.map { it.tmdbId } shouldContainExactly listOf(10, 11, 20, 21, 30, 31)

            vm.closeSeeAll()
            runCurrent()
            vm.ui.value!!
                .featured
                .shouldNotBeNull()
        }

    @Test
    fun `a See all row the server no longer has says so`() =
        vmTest {
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            vm.openSeeAll("gone-1-all")
            runCurrent()

            vm.ui.value!!.seeAllGone shouldBe true
        }

    @Test
    fun `the live status is polled every 30 s only while the screen is resumed`() =
        vmTest {
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            runCurrent()
            repository.calls.count { it == "live" } shouldBe 0

            vm.onResume()
            runCurrent()
            repository.calls.count { it == "live" } shouldBe 1
            advanceTimeBy(30_001)
            repository.calls.count { it == "live" } shouldBe 2

            vm.onPause()
            advanceTimeBy(120_000)
            repository.calls.count { it == "live" } shouldBe 2
        }

    @Test
    fun `a home tile opens Discover on its service`() =
        vmTest {
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            runCurrent()

            launch.openService(9)
            runCurrent()

            vm.view.value.service shouldBe 9
            launch.service.value.shouldBeNull()
        }

    @Test
    fun `a rows shown late loads once per media type`() =
        vmTest {
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            runCurrent()

            vm.onRowShown(Fixtures.recentOne.id)
            vm.onRowShown(Fixtures.recentOne.id)
            runCurrent()

            repository.calls.count { it == "row(recent-8-all,1,movie)" } shouldBe 1
        }

    @Test
    fun `a service row drawn past the first two loads again in the other media type`() =
        vmTest {
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            vm.selectService(8)
            runCurrent()
            vm.onRowShown(Fixtures.recentOne.id)
            runCurrent()

            vm.selectType(DiscoverMediaType.TV)
            runCurrent()

            repository.calls shouldContain "row(recent-8-all,1,tv)"
        }

    @Test
    fun `a home tile's launch is taken once, and Discover coming back does not replay it`() =
        vmTest {
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            runCurrent()
            launch.openService(9)
            runCurrent()
            vm.view.value.service shouldBe 9

            vm.selectService(null)
            repository.meta.value = null
            runCurrent()
            repository.meta.value = Fixtures.meta()
            runCurrent()

            vm.view.value.service
                .shouldBeNull()
        }

    @Test
    fun `another service's catalogue starts from an empty list, not the previous service's titles`() =
        vmTest {
            repository.catalogPages = { Fixtures.page(Fixtures.movie(1)) }
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            vm.selectService(8)
            runCurrent()
            val seen = mutableListOf<PagingData<DiscoverItem>>()
            backgroundScope.launch { vm.catalogItems.collect { seen += it } }
            runCurrent()
            val before = seen.size

            vm.selectService(9)
            runCurrent()

            flowOf(seen[before]).asSnapshot().shouldBeEmpty()
        }
}
