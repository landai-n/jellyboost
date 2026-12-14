package dev.jellyboost.feature.home

import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverHome
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverMeta
import dev.jellyboost.core.common.discover.DiscoverPage
import dev.jellyboost.core.common.discover.DiscoverRepository
import dev.jellyboost.core.common.discover.DiscoverService
import dev.jellyboost.core.common.model.CollectionKind
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.core.common.model.HomeSectionType
import dev.jellyboost.core.common.model.ItemQuery
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.model.LibraryView
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.common.prune.LeavingState
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.ui.text.UiText
import dev.jellyboost.data.ConnectivityRefresher
import dev.jellyboost.data.JellyfinRepository
import dev.jellyboost.data.downloads.DownloadRepository
import dev.jellyboost.data.homelayout.DEFAULT_HOME_SECTIONS
import dev.jellyboost.data.homelayout.HomeLayout
import dev.jellyboost.data.homelayout.HomeLayoutRepository
import dev.jellyboost.data.userdata.UserDataChange
import dev.jellyboost.data.userdata.UserDataEventBus
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.util.UUID
import dev.jellyboost.core.ui.R as CoreUiR

// One class rather than one per row (hence `@Suppress("LargeClass")`): splitting it would scatter
// the shared mock setup for no gain — the `SyncPlayControllerTest` precedent.
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass")
class HomeViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    /** Every test loads `RESUME_AUDIO`, so this default must exist; tests that care override it later. */
    private val repository =
        mockk<JellyfinRepository> {
            coEvery { getResumeAudioItems(any()) } returns AppResult.Success(emptyList())
        }
    private val eventBus = UserDataEventBus()

    private val downloadStates = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    private val downloads =
        mockk<DownloadRepository> {
            every { observeStates() } returns downloadStates
        }

    private val connectivityChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private var online = true
    private val connectivityRefresher =
        mockk<ConnectivityRefresher> {
            every { connectivityChanged } returns connectivityChanges
            every { isOnline } answers { online }
        }

    private var sections: List<HomeSectionType> = DEFAULT_HOME_SECTIONS

    /** Every case here runs against a server whose leaving row is not known: the row has its own tests. */
    private val prune =
        mockk<PruneRepository>(relaxed = true) {
            every { leaving } returns MutableStateFlow(LeavingState.Unknown)
        }
    private val homeLayout =
        mockk<HomeLayoutRepository> {
            coEvery { getHomeSections() } answers { sections }
            coEvery { getHomeLayout() } answers { HomeLayout(sections, slots ?: sections) }
        }

    /** The ten raw slots when a test needs them; `null` reads the sections as the slots. */
    private var slots: List<HomeSectionType>? = null

    /** `play` and a stock server: no Discover. */
    private val discoverMeta = MutableStateFlow<DiscoverMeta?>(null)
    private val discover =
        mockk<DiscoverRepository> {
            every { meta } returns discoverMeta
        }

    private val movies = LibraryView(id = "lib-movies", name = "Movies", collectionType = CollectionKind.MOVIES)
    private val shows = LibraryView(id = "lib-shows", name = "Shows", collectionType = CollectionKind.TVSHOWS)

    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension(dispatcher)

    @Test
    fun `starts in the loading state`() =
        runTest(dispatcher) {
            stubEverythingEmpty()

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)

            viewModel.uiState.value.isLoading shouldBe true
        }

    @Test
    fun `loads every home row in jellyfin-web's order`() =
        runTest(dispatcher) {
            val resumeItem = episode("e1", "Trompe L'Oeil")
            val nextUpItem = episode("e2", "Chestnut")
            val movie = movie("m1", "Dune")

            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies, shows))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(resumeItem))
            coEvery { repository.getNextUp(any()) } returns AppResult.Success(listOf(nextUpItem))
            coEvery { repository.getLatestMedia("lib-movies", any()) } returns AppResult.Success(listOf(movie))
            coEvery { repository.getLatestMedia("lib-shows", any()) } returns AppResult.Success(emptyList())

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            state.isLoading shouldBe false
            state.errorMessage.shouldBeNull()
            state.libraries shouldContainExactly listOf(movies)
            state.resume shouldContainExactly listOf(resumeItem)
            state.nextUp shouldContainExactly listOf(nextUpItem)
            state.latest.map { it.library } shouldContainExactly listOf(movies)
            state.latest.single().items shouldContainExactly listOf(movie)
        }

    @Test
    fun `keeps a library card whose latest row only failed`() =
        runTest(dispatcher) {
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies, shows))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(emptyList())
            coEvery { repository.getNextUp(any()) } returns AppResult.Success(emptyList())
            coEvery { repository.getLatestMedia("lib-movies", any()) } returns
                AppResult.Success(listOf(movie("m1", "Dune")))
            coEvery { repository.getLatestMedia("lib-shows", any()) } returns
                AppResult.Failure(AppError.Server(503))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            state.libraries shouldContainExactly listOf(movies, shows)
            state.latest.map { it.library } shouldContainExactly listOf(movies)
        }

    @Test
    fun `requests one latest row per library`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies, shows))

            HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.getLatestMedia("lib-movies", any()) }
            coVerify(exactly = 1) { repository.getLatestMedia("lib-shows", any()) }
        }

    @Test
    fun `fetches Continue Listening when RESUME_AUDIO is in the layout`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            val track = track("t1", "Fake Plastic Trees")
            coEvery { repository.getResumeAudioItems(any()) } returns AppResult.Success(listOf(track))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            viewModel.uiState.value.resumeAudio shouldContainExactly listOf(track)
        }

    @Test
    fun `does not call getResumeAudioItems when RESUME_AUDIO is not in the layout`() =
        runTest(dispatcher) {
            sections = listOf(HomeSectionType.RESUME, HomeSectionType.NEXT_UP)
            stubEverythingEmpty()

            HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.getResumeAudioItems(any()) }
        }

    @Test
    fun `marking a Continue Listening track played drops it from the row`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            val track = track("t1", "Fake Plastic Trees")
            coEvery { repository.getResumeAudioItems(any()) } returns AppResult.Success(listOf(track))
            // Keeping this stub non-empty would hide a bug where the instant patch is the only remover.
            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            eventBus.emit(UserDataChange(itemId = "t1", userData = UserData(played = true)))
            runCurrent()

            viewModel.uiState.value.resumeAudio
                .shouldBeEmpty()
        }

    @Test
    fun `emits loading then loaded`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            stubLibrariesWithContent(movies)

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)

            viewModel.uiState.test {
                awaitItem().isLoading shouldBe true
                advanceUntilIdle()
                val loaded = awaitItem()
                loaded.isLoading shouldBe false
                loaded.libraries shouldContainExactly listOf(movies)
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `surfaces an error when the libraries call fails`() =
        runTest(dispatcher) {
            coEvery { repository.getUserViews() } returns AppResult.Failure(AppError.Network())

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            state.isLoading shouldBe false
            state.errorMessage shouldBe UiText.res(CoreUiR.string.error_network)
            state.libraries.shouldBeEmpty()
        }

    @Test
    fun `does not call the row endpoints when the libraries call fails`() =
        runTest(dispatcher) {
            coEvery { repository.getUserViews() } returns AppResult.Failure(AppError.Unauthorized())

            HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.getResumeItems(any()) }
            coVerify(exactly = 0) { repository.getNextUp(any()) }
        }

    @Test
    fun `leaves a failing row empty instead of blanking the screen`() =
        runTest(dispatcher) {
            val nextUpItem = episode("e2", "Chestnut")
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Failure(AppError.Server(503))
            coEvery { repository.getNextUp(any()) } returns AppResult.Success(listOf(nextUpItem))
            coEvery { repository.getLatestMedia(any(), any()) } returns AppResult.Success(emptyList())

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            state.errorMessage.shouldBeNull()
            state.resume.shouldBeEmpty()
            state.nextUp shouldContainExactly listOf(nextUpItem)
        }

    @Test
    fun `reports an empty state when the server has nothing to show`() =
        runTest(dispatcher) {
            stubEverythingEmpty()

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            viewModel.uiState.value.isEmpty shouldBe true
        }

    @Test
    fun `refresh re-fetches every row and clears a previous error`() =
        runTest(dispatcher) {
            coEvery { repository.getUserViews() } returns AppResult.Failure(AppError.Network())

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            viewModel.uiState.value.errorMessage shouldBe UiText.res(CoreUiR.string.error_network)

            stubEverythingEmpty()
            stubLibrariesWithContent(movies)

            viewModel.refresh()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            state.errorMessage.shouldBeNull()
            state.isRefreshing shouldBe false
            state.libraries shouldContainExactly listOf(movies)
            coVerify(exactly = 2) { repository.getUserViews() }
        }

    @Test
    fun `re-fetches the rows when the server becomes reachable again`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            coVerify(exactly = 1) { repository.getUserViews() }

            stubLibrariesWithContent(movies)
            connectivityChanges.emit(Unit)
            advanceUntilIdle()

            coVerify(exactly = 2) { repository.getUserViews() }
            viewModel.uiState.value.libraries shouldContainExactly listOf(movies)
        }

    @Test
    fun `drops the server's rows when the connection is lost`() =
        runTest(dispatcher) {
            val streamed = movie("m1", "Dune")
            val downloaded = movie("m2", "Arrival")
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(streamed))
            coEvery { repository.getLatestMedia("lib-movies", any()) } returns
                AppResult.Success(listOf(streamed))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            viewModel.uiState.value.resume shouldContainExactly listOf(streamed)

            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(downloaded))
            coEvery { repository.getLatestMedia("lib-movies", any()) } returns
                AppResult.Success(listOf(downloaded))
            connectivityChanges.emit(Unit)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            state.resume shouldContainExactly listOf(downloaded)
            state.latest.single().items shouldContainExactly listOf(downloaded)
        }

    @Test
    fun `hides a library card with nothing behind it when the connection is lost`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            stubLibrariesWithContent(movies, shows)

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            viewModel.uiState.value.libraries shouldContainExactly listOf(movies, shows)

            coEvery { repository.getLatestMedia("lib-shows", any()) } returns AppResult.Success(emptyList())
            connectivityChanges.emit(Unit)
            advanceUntilIdle()

            viewModel.uiState.value.libraries shouldContainExactly listOf(movies)
        }

    @Test
    fun `patches a loaded row when user data changes elsewhere, without refetching`() =
        runTest(dispatcher) {
            val resumeItem = episode("e1", "Trompe L'Oeil")
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(shows))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(resumeItem))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            viewModel.uiState.value.resume
                .single()
                .userData.isFavorite shouldBe false

            eventBus.emit(UserDataChange("e1", UserData(isFavorite = true)))
            advanceUntilIdle()

            viewModel.uiState.value.resume
                .single()
                .userData.isFavorite shouldBe true
            coVerify(exactly = 1) { repository.getUserViews() }
            coVerify(exactly = 1) { repository.getResumeItems(any()) }
            coVerify(exactly = 1) { repository.getNextUp(any()) }
        }

    @Test
    fun `a position report does not refetch`() =
        runTest(dispatcher) {
            val resumeItem = episode("e1", "Trompe L'Oeil")
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(shows))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(resumeItem))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            repeat(3) { tick ->
                eventBus.emit(UserDataChange("e1", UserData(playbackPositionTicks = (tick + 1) * 100L)))
                advanceUntilIdle()
            }

            viewModel.uiState.value.resume
                .single()
                .userData.playbackPositionTicks shouldBe 300L
            coVerify(exactly = 1) { repository.getResumeItems(any()) }
            coVerify(exactly = 1) { repository.getNextUp(any()) }
        }

    @Test
    fun `patches the same item across every row it appears in`() =
        runTest(dispatcher) {
            val nextUpItem = episode("e2", "Chestnut")
            val movie = movie("m1", "Dune")
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(nextUpItem))
            coEvery { repository.getNextUp(any()) } returns AppResult.Success(listOf(nextUpItem))
            coEvery { repository.getLatestMedia(any(), any()) } returns AppResult.Success(listOf(movie))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            eventBus.emit(UserDataChange("e2", UserData(isFavorite = true)))
            advanceUntilIdle()

            val state = viewModel.uiState.value
            state.resume
                .single()
                .userData.isFavorite shouldBe true
            state.nextUp
                .single()
                .userData.isFavorite shouldBe true
            state.latest
                .single()
                .items
                .single()
                .userData.isFavorite shouldBe false
        }

    @Test
    fun `ignores a change for an item no row is showing`() =
        runTest(dispatcher) {
            val movie = movie("m1", "Dune")
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getLatestMedia(any(), any()) } returns AppResult.Success(listOf(movie))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            val before = viewModel.uiState.value

            eventBus.emit(UserDataChange("somewhere-else", UserData(played = true)))
            advanceUntilIdle()

            viewModel.uiState.value shouldBe before
        }

    @Test
    fun `marking a resume item watched drops it from continue watching in the same frame`() =
        runTest(dispatcher) {
            val movie = movie("m1", "Dune")
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(movie))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            eventBus.emit(UserDataChange("m1", UserData(played = true)))
            runCurrent()

            viewModel.uiState.value.resume
                .shouldBeEmpty()
            coVerify(exactly = 1) { repository.getResumeItems(any()) }
        }

    @Test
    fun `advances next up to the following episode after a watched toggle`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(shows))
            coEvery { repository.getNextUp(any()) } returns AppResult.Success(listOf(episode("e1", "The Original")))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            coEvery { repository.getNextUp(any()) } returns AppResult.Success(listOf(episode("e2", "Chestnut")))
            markedWatchedAndSent("e1")
            advanceUntilIdle()

            viewModel.uiState.value.nextUp
                .map { it.id }
                .shouldContainExactly(listOf("e2"))
            coVerify(exactly = 2) { repository.getNextUp(any()) }
            coVerify(exactly = 2) { repository.getResumeItems(any()) }
            coVerify(exactly = 1) { repository.getUserViews() }
            coVerify(exactly = 1) { repository.getLatestMedia(any(), any()) }
        }

    @Test
    fun `refreshes the rows when a series no row shows is marked watched`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(shows))
            coEvery { repository.getNextUp(any()) } returns AppResult.Success(listOf(episode("e1", "The Original")))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            coEvery { repository.getNextUp(any()) } returns AppResult.Success(emptyList())
            markedWatchedAndSent("series-1")
            advanceUntilIdle()

            viewModel.uiState.value.nextUp
                .shouldBeEmpty()
            coVerify(exactly = 2) { repository.getNextUp(any()) }
        }

    @Test
    fun `collapses a burst of watched toggles into a single refresh`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(shows))

            HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            repeat(TOGGLE_BURST) { index ->
                markedWatchedAndSent("e$index")
                advanceTimeBy(WITHIN_DEBOUNCE_MS)
            }
            advanceUntilIdle()

            coVerify(exactly = 2) { repository.getResumeItems(any()) }
            coVerify(exactly = 2) { repository.getNextUp(any()) }
        }

    @Test
    fun `does not refresh the rows while offline`() =
        runTest(dispatcher) {
            online = false
            val movie = movie("m1", "Dune")
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(movie))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            markedWatchedAndSent("m1")
            advanceUntilIdle()

            viewModel.uiState.value.resume
                .shouldBeEmpty()
            coVerify(exactly = 1) { repository.getResumeItems(any()) }
            coVerify(exactly = 1) { repository.getNextUp(any()) }
        }

    @Test
    fun `keeps the local watched state when the refetched row is still stale`() =
        runTest(dispatcher) {
            val movie = movie("m1", "Dune")
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(movie))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            markedWatchedAndSent("m1")
            advanceUntilIdle()

            viewModel.uiState.value.resume
                .shouldBeEmpty()
            coVerify(exactly = 2) { repository.getResumeItems(any()) }
        }

    @Test
    fun `a pull-to-refresh takes the server's answer over an earlier local toggle`() =
        runTest(dispatcher) {
            val movie = movie("m1", "Dune")
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(movie))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            eventBus.emit(UserDataChange("m1", UserData(played = true)))
            advanceUntilIdle()

            viewModel.refresh()
            advanceUntilIdle()

            viewModel.uiState.value.resume
                .map { it.id }
                .shouldContainExactly(listOf("m1"))
        }

    @Test
    fun `leaves the rows untouched when the silent refresh fails`() =
        runTest(dispatcher) {
            val resumeItem = movie("m1", "Dune")
            val nextUpItem = episode("e1", "The Original")
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(shows))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(resumeItem))
            coEvery { repository.getNextUp(any()) } returns AppResult.Success(listOf(nextUpItem))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            coEvery { repository.getResumeItems(any()) } returns AppResult.Failure(AppError.Server(503))
            coEvery { repository.getNextUp(any()) } returns AppResult.Failure(AppError.Network())
            markedWatchedAndSent("series-1")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            state.resume shouldContainExactly listOf(resumeItem)
            state.nextUp shouldContainExactly listOf(nextUpItem)
            state.errorMessage.shouldBeNull()
            state.isRefreshing shouldBe false
        }

    @Test
    fun `a watched toggle the server does not hold yet refetches nothing`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(shows))

            HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            eventBus.emit(UserDataChange("e1", UserData(played = true)))
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.getNextUp(any()) }
        }

    @Test
    fun `a batch marked watched refreshes the rows once, after the server holds it`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(shows))

            HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            val batch = List(BATCH) { index -> "e$index" }
            batch.forEach { eventBus.emit(UserDataChange(it, UserData(played = true))) }
            // Still being sent, however long it takes: the rows would come back stale.
            advanceTimeBy(BEYOND_DEBOUNCE_MS)
            coVerify(exactly = 1) { repository.getNextUp(any()) }

            batch.chunked(BATCH / 2).forEach { sent -> eventBus.emitSynced(synced(played = sent.toSet())) }
            advanceUntilIdle()

            coVerify(exactly = 2) { repository.getNextUp(any()) }
            coVerify(exactly = 2) { repository.getResumeItems(any()) }
        }

    @Test
    fun `a position the server holds on an item a row shows refetches nothing`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(shows))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(episode("e1", "Chestnut")))

            HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            repeat(3) {
                eventBus.emitSynced(synced(positions = setOf("e1")))
                advanceUntilIdle()
            }

            coVerify(exactly = 1) { repository.getResumeItems(any()) }
            coVerify(exactly = 1) { repository.getNextUp(any()) }
        }

    @Test
    fun `the first position the server holds for an item no row shows brings it into the rows, once`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(shows))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(episode("e1", "Chestnut")))
            eventBus.emit(UserDataChange("e1", UserData(playbackPositionTicks = 100L)))
            eventBus.emitSynced(synced(positions = setOf("e1")))
            advanceUntilIdle()

            viewModel.uiState.value.resume
                .map { it.id }
                .shouldContainExactly(listOf("e1"))
            coVerify(exactly = 2) { repository.getResumeItems(any()) }
        }

    @Test
    fun `the first position the server holds for an item only Latest shows brings it into Continue watching`() =
        runTest(dispatcher) {
            val movie = movie("m1", "Dune")
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getLatestMedia(any(), any()) } returns AppResult.Success(listOf(movie))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(movie))
            repeat(3) {
                eventBus.emitSynced(synced(positions = setOf("m1")))
                advanceTimeBy(BEYOND_DEBOUNCE_MS)
            }
            advanceUntilIdle()

            viewModel.uiState.value.resume
                .map { it.id }
                .shouldContainExactly(listOf("m1"))
            coVerify(exactly = 2) { repository.getResumeItems(any()) }
        }

    @Test
    fun `positions of an item the refreshed rows still leave out do not turn into a poll`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(shows))

            HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            repeat(TOGGLE_BURST) {
                eventBus.emitSynced(synced(positions = setOf("e1")))
                advanceTimeBy(BEYOND_DEBOUNCE_MS)
            }
            advanceUntilIdle()

            coVerify(exactly = 2) { repository.getResumeItems(any()) }
        }

    /** A watched toggle, then what the sender announces once the server has it. */
    private fun markedWatchedAndSent(itemId: String) {
        eventBus.emit(UserDataChange(itemId, UserData(played = true)))
        eventBus.emitSynced(synced(played = setOf(itemId)))
    }

    private fun synced(
        played: Set<String> = emptySet(),
        positions: Set<String> = emptySet(),
    ) = UserDataEventBus.Synced(
        serverId = UUID.fromString("44444444-4444-4444-4444-444444444444"),
        userId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        playedItemIds = played,
        positionItemIds = positions,
    )

    @Test
    fun `download state reaches every card that shows the item`() =
        runTest(dispatcher) {
            val movie = movie("m1", "Dune")
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(movie))
            coEvery { repository.getLatestMedia(any(), any()) } returns AppResult.Success(listOf(movie))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            downloadStates.value = mapOf("m1" to DownloadState.Downloaded)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            state.resume.single().downloadState shouldBe DownloadState.Downloaded
            state.latest
                .single()
                .items
                .single()
                .downloadState shouldBe DownloadState.Downloaded
        }

    @Test
    fun `a download state that arrives before the rows survives the load`() =
        runTest(dispatcher) {
            // `observeStates()` is distinct-until-changed: it does not re-emit just because the screen refetched.
            downloadStates.value = mapOf("m1" to DownloadState.Downloaded)
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getLatestMedia(any(), any()) } returns
                AppResult.Success(listOf(movie("m1", "Dune")))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            viewModel.refresh()
            advanceUntilIdle()

            viewModel.uiState.value.latest
                .single()
                .items
                .single()
                .downloadState shouldBe DownloadState.Downloaded
        }

    @Test
    fun `an item with no download row keeps the not-downloaded badge`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies))
            coEvery { repository.getResumeItems(any()) } returns AppResult.Success(listOf(movie("m1", "Dune")))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            downloadStates.value = mapOf("somewhere-else" to DownloadState.Downloaded)
            advanceUntilIdle()

            viewModel.uiState.value.resume
                .single()
                .downloadState shouldBe DownloadState.NotDownloaded
        }

    @Test
    fun `the resolved layout reaches the state in the order the server gave it`() =
        runTest(dispatcher) {
            sections =
                listOf(
                    HomeSectionType.LATEST_MEDIA,
                    HomeSectionType.NEXT_UP,
                    HomeSectionType.SMALL_LIBRARY_TILES,
                    HomeSectionType.RESUME,
                )
            stubEverythingEmpty()
            stubLibrariesWithContent(movies)

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            viewModel.uiState.value.sections shouldContainExactly sections
        }

    @Test
    fun `a hidden row is neither fetched nor shown`() =
        runTest(dispatcher) {
            sections = listOf(HomeSectionType.SMALL_LIBRARY_TILES, HomeSectionType.RESUME)
            stubEverythingEmpty()
            stubLibrariesWithContent(movies)
            coEvery { repository.getResumeItems(any()) } returns
                AppResult.Success(listOf(movie("m1", "Dune")))
            coEvery { repository.getNextUp(any()) } returns
                AppResult.Success(listOf(episode("e1", "The Original")))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.getNextUp(any()) }
            val state = viewModel.uiState.value
            state.nextUp.shouldBeEmpty()
            state.sections shouldNotContain HomeSectionType.NEXT_UP
            state.resume shouldContainExactly listOf(movie("m1", "Dune"))
        }

    @Test
    fun `a layout without latest media still shows the libraries row`() =
        runTest(dispatcher) {
            sections = listOf(HomeSectionType.SMALL_LIBRARY_TILES)
            stubEverythingEmpty()
            coEvery { repository.getUserViews() } returns AppResult.Success(listOf(movies, shows))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.getLatestMedia(any(), any()) }
            viewModel.uiState.value.libraries shouldContainExactly listOf(movies, shows)
        }

    @Test
    fun `a layout with no library-backed row skips the libraries call entirely`() =
        runTest(dispatcher) {
            sections = listOf(HomeSectionType.RESUME, HomeSectionType.NEXT_UP)
            stubEverythingEmpty()
            coEvery { repository.getResumeItems(any()) } returns
                AppResult.Success(listOf(movie("m1", "Dune")))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.getUserViews() }
            val state = viewModel.uiState.value
            state.errorMessage.shouldBeNull()
            state.resume shouldContainExactly listOf(movie("m1", "Dune"))
        }

    @Test
    fun `the layout is re-resolved on every refresh`() =
        runTest(dispatcher) {
            sections = DEFAULT_HOME_SECTIONS
            stubEverythingEmpty()
            stubLibrariesWithContent(movies)

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            sections = listOf(HomeSectionType.RESUME)
            viewModel.refresh()
            advanceUntilIdle()

            viewModel.uiState.value.sections shouldContainExactly listOf(HomeSectionType.RESUME)
            coVerify(exactly = 2) { homeLayout.getHomeLayout() }
        }

    @Test
    fun `the membership refresh skips a hidden row`() =
        runTest(dispatcher) {
            sections = listOf(HomeSectionType.RESUME)
            stubEverythingEmpty()
            coEvery { repository.getResumeItems(any()) } returns
                AppResult.Success(listOf(movie("m1", "Dune")))

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            markedWatchedAndSent("series-1")
            advanceUntilIdle()

            coVerify(exactly = 2) { repository.getResumeItems(any()) }
            coVerify(exactly = 0) { repository.getNextUp(any()) }
            viewModel.uiState.value.resume shouldContainExactly listOf(movie("m1", "Dune"))
        }

    @Test
    fun `a layout showing neither unfinished row never refreshes membership`() =
        runTest(dispatcher) {
            sections = listOf(HomeSectionType.LATEST_MEDIA)
            stubEverythingEmpty()
            stubLibrariesWithContent(movies)

            HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            eventBus.emit(UserDataChange("series-1", UserData(played = true)))
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.getResumeItems(any()) }
            coVerify(exactly = 0) { repository.getNextUp(any()) }
        }

    /** Each library gets one item: an empty library no longer keeps its *My Media* card. */
    private fun stubLibrariesWithContent(vararg libraries: LibraryView) {
        coEvery { repository.getUserViews() } returns AppResult.Success(libraries.toList())
        libraries.forEach { library ->
            coEvery { repository.getLatestMedia(library.id, any()) } returns
                AppResult.Success(listOf(movie("m-${library.id}", "Dune")))
        }
    }

    // ---- Discover (Jellyboost, oss) ---------------------------------------------------------------------------

    private fun discoverMeta(
        show: Boolean = true,
        position: Int = -1,
        recommendations: Boolean = true,
        services: List<DiscoverService> = listOf(DiscoverService(8, "Streamer One", null)),
    ) = DiscoverMeta(
        rows = emptyList(),
        services = services,
        home = DiscoverHome(show = show, position = position, recommendations = recommendations),
        canRequest = true,
        recommendations = true,
    )

    private fun recommendation(
        tmdbId: Int,
        jellyfinId: String?,
    ) = DiscoverItem(
        tmdbId = tmdbId,
        mediaType = DiscoverMediaType.MOVIE,
        title = "Title $tmdbId",
        jellyfinId = jellyfinId,
    )

    @Test
    fun `without Discover (play, a stock server) Home draws no Discover row and asks nothing for it`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            viewModel.refresh()
            advanceUntilIdle()

            viewModel.uiState.value.discover
                .shouldBeNull()
            viewModel.uiState.value.discoverIndex
                .shouldBeNull()
            coVerify(exactly = 0) { discover.recommendations(any(), any()) }
            coVerify(exactly = 0) { repository.getItems(any()) }
        }

    @Test
    fun `Recommended for you is the library's own titles, in the server's order, after the configured slot`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            sections = listOf(HomeSectionType.RESUME, HomeSectionType.NEXT_UP, HomeSectionType.LATEST_MEDIA)
            val first = movie("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "First")
            val second = movie("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "Second")
            coEvery { discover.recommendations(null, true) } returns
                AppResult.Success(
                    DiscoverPage(
                        items =
                            listOf(
                                recommendation(1, "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"),
                                recommendation(2, null),
                                recommendation(3, "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
                            ),
                        page = 1,
                        totalPages = 1,
                        week = null,
                    ),
                )
            val query = io.mockk.slot<ItemQuery>()
            coEvery { repository.getItems(capture(query)) } returns AppResult.Success(listOf(second, first))
            discoverMeta.value = discoverMeta(position = 0)

            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            state.discover?.recommended shouldBe listOf(first, second)
            state.discover?.tiles shouldBe true
            state.discoverIndex shouldBe 1
            query.captured.ids shouldContainExactly
                listOf("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        }

    @Test
    fun `each Discover home row appears only when the server turned it on, and the tiles need a service`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            discoverMeta.value = discoverMeta(show = false, recommendations = false)
            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            viewModel.uiState.value.discover
                .shouldBeNull()

            discoverMeta.value = discoverMeta(show = true, recommendations = false, services = emptyList())
            advanceUntilIdle()
            viewModel.uiState.value.discover
                .shouldBeNull()

            discoverMeta.value = discoverMeta(show = true, recommendations = false)
            advanceUntilIdle()
            viewModel.uiState.value.discover
                ?.tiles shouldBe true
            viewModel.uiState.value.discover
                ?.recommended shouldBe emptyList()
            coVerify(exactly = 0) { discover.recommendations(any(), any()) }

            discoverMeta.value = null
            advanceUntilIdle()
            viewModel.uiState.value.discover
                .shouldBeNull()
        }

    @Test
    fun `a failed Recommended for you keeps the titles it showed`() =
        runTest(dispatcher) {
            stubEverythingEmpty()
            val kept = movie("cccccccccccccccccccccccccccccccc", "Kept")
            coEvery { discover.recommendations(null, true) } returns
                AppResult.Success(DiscoverPage(listOf(recommendation(1, kept.id)), 1, 1, null))
            coEvery { repository.getItems(any()) } returns AppResult.Success(listOf(kept))
            discoverMeta.value = discoverMeta(show = false)
            val viewModel =
                HomeViewModel(repository, homeLayout, eventBus, downloads, connectivityRefresher, prune, discover)
            advanceUntilIdle()
            viewModel.uiState.value.discover
                ?.recommended shouldBe listOf(kept)

            coEvery { discover.recommendations(null, true) } returns AppResult.Failure(AppError.Server(502))
            viewModel.refresh()
            advanceUntilIdle()

            viewModel.uiState.value.discover
                ?.recommended shouldBe listOf(kept)
        }

    private fun stubEverythingEmpty() {
        coEvery { repository.getUserViews() } returns AppResult.Success(emptyList())
        coEvery { repository.getResumeItems(any()) } returns AppResult.Success(emptyList())
        coEvery { repository.getNextUp(any()) } returns AppResult.Success(emptyList())
        coEvery { repository.getResumeAudioItems(any()) } returns AppResult.Success(emptyList())
        coEvery { repository.getLatestMedia(any(), any()) } returns AppResult.Success(emptyList())
    }

    private fun episode(
        id: String,
        name: String,
    ) = JellyfinItem(id = id, name = name, type = ItemType.EPISODE, seriesName = "Westworld")

    private fun movie(
        id: String,
        name: String,
    ) = JellyfinItem(id = id, name = name, type = ItemType.MOVIE)

    private fun track(
        id: String,
        name: String,
    ) = JellyfinItem(id = id, name = name, type = ItemType.AUDIO)

    private companion object {
        const val TOGGLE_BURST = 5

        /** Spacing between those toggles: short enough that the debounce window never elapses. */
        const val WITHIN_DEBOUNCE_MS = 500L
        const val BEYOND_DEBOUNCE_MS = 5_000L
        const val BATCH = 40
    }
}
