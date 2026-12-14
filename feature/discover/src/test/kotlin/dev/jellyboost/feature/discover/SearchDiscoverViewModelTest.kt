package dev.jellyboost.feature.discover

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverStatus
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

@OptIn(ExperimentalCoroutinesApi::class)
class SearchDiscoverViewModelTest {
    @JvmField
    @RegisterExtension
    val main = MainDispatcherExtension(StandardTestDispatcher())

    private val repository = FakeDiscoverRepository()

    private val store = ViewModelStore()

    /** Through a store cleared when the test ends, so the view model's polling stops with it. */
    private fun TestScope.viewModel(): SearchDiscoverViewModel =
        ViewModelProvider(
            store,
            viewModelFactory { initializer { SearchDiscoverViewModel(repository) { testScheduler.currentTime } } },
        )[SearchDiscoverViewModel::class.java]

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
    fun `while Discover is absent nothing is searched and nothing is drawn`() =
        vmTest {
            val vm = viewModel()
            vm.onQuery("harbour")
            vm.onResume()
            advanceTimeBy(60_000)

            vm.ui.value.isEmpty shouldBe true
            repository.calls.shouldBeEmpty()
        }

    @Test
    fun `an empty query asks nothing`() =
        vmTest {
            repository.meta.value = Fixtures.meta()
            val vm = viewModel()
            vm.onQuery("   ")
            runCurrent()

            repository.calls.shouldBeEmpty()
        }

    @Test
    fun `titles not in the library come by popularity, both types mixed, and library series offer seasons`() =
        vmTest {
            repository.meta.value = Fixtures.meta()
            repository.searchPages = { _, type ->
                when (type) {
                    DiscoverMediaType.MOVIE ->
                        Fixtures.page(
                            Fixtures.movie(1).copy(popularity = 5.0),
                            Fixtures.movie(2).copy(popularity = 50.0, status = DiscoverStatus.AVAILABLE),
                            Fixtures.movie(3).copy(popularity = 20.0, status = DiscoverStatus.REQUESTED),
                        )
                    DiscoverMediaType.TV ->
                        Fixtures.page(
                            Fixtures.series(4).copy(popularity = 30.0),
                            Fixtures.series(5).copy(popularity = 1.0, status = DiscoverStatus.AVAILABLE),
                            Fixtures.series(6).copy(popularity = 9.0, status = DiscoverStatus.AVAILABLE),
                        )
                }
            }
            val vm = viewModel()
            vm.onQuery(" orchard ")
            runCurrent()

            repository.calls.filter { it.startsWith("search") } shouldContainExactly
                listOf("search(orchard,movie,1)", "search(orchard,tv,1)")
            vm.ui.value.notInLibrary
                .map { it.key } shouldContainExactly listOf("tv:4", "movie:3", "movie:1")
            vm.ui.value.otherSeasons
                .map { it.key } shouldContainExactly listOf("tv:6", "tv:5")
        }

    @Test
    fun `each row holds at most twenty titles`() =
        vmTest {
            repository.meta.value = Fixtures.meta()
            repository.searchPages = { _, type ->
                if (type == DiscoverMediaType.MOVIE) {
                    Fixtures.page(*(1..30).map { Fixtures.movie(it).copy(popularity = it.toDouble()) }.toTypedArray())
                } else {
                    Fixtures.page()
                }
            }
            val vm = viewModel()
            vm.onQuery("x")
            runCurrent()

            vm.ui.value.notInLibrary.size shouldBe 20
            vm.ui.value.notInLibrary
                .first()
                .tmdbId shouldBe 30
        }

    @Test
    fun `the live status is polled only while Search is resumed and rows are shown`() =
        vmTest {
            repository.meta.value = Fixtures.meta()
            repository.searchPages = { _, _ -> Fixtures.page(Fixtures.movie(1)) }
            val vm = viewModel()
            vm.onResume()
            runCurrent()
            repository.calls.count { it == "live" } shouldBe 0

            vm.onQuery("x")
            runCurrent()
            repository.calls.count { it == "live" } shouldBe 1

            vm.onPause()
            advanceTimeBy(120_000)
            repository.calls.count { it == "live" } shouldBe 1
        }
}
