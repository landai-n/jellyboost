package dev.jellyboost.feature.detail

import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.common.selection.SelectionIntent
import dev.jellyboost.core.common.syncplay.SyncPlayGroupHandle
import dev.jellyboost.data.downloads.DownloadServers
import dev.jellyboost.data.downloads.model.DownloadKey
import dev.jellyboost.data.userdata.UserDataChange
import dev.jellyboost.data.userdata.UserDataRepository
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Another server's download page: read from that server's rows on this device, nothing asked of or written to
 * the signed-in server, watched and favourite written for the account that downloaded it, and Play goes to the
 * foreign player route.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ItemDetailForeignTest : ItemDetailViewModelFixture() {
    private val ownerStates = MutableStateFlow<Map<String, DownloadState>>(mapOf(ITEM_ID to DownloadState.Downloaded))
    private val ownerBytes = MutableStateFlow<Long?>(DOWNLOADED_BYTES)

    @BeforeEach
    fun setUpOwner() {
        every { downloads.observeStatesOf(OWNER) } returns ownerStates
        every { downloads.observeBytesOnDiskOf(DownloadKey(OWNER, ITEM_ID)) } returns ownerBytes
        coEvery { local.getSeasons(any()) } returns AppResult.Success(emptyList())
        coEvery { local.getNextUpForSeries(any()) } returns AppResult.Success(null)
        coEvery { local.getSimilarItems(any(), any()) } returns AppResult.Success(emptyList())
        coEvery { local.getEpisodes(any(), any()) } returns AppResult.Success(emptyList())
        coEvery { local.getSeriesEpisodes(any()) } returns AppResult.Success(emptyList())
    }

    @Test
    fun `the page is read from the owner's local rows, never from the signed-in repository`() =
        runTest(dispatcher) {
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(episode)

            val model = viewModel(ownerServerId = OWNER)
            advanceUntilIdle()

            model.uiState.value.item shouldBe episode.copy(downloadState = DownloadState.Downloaded)
            model.uiState.value.isForeign shouldBe true
            model.uiState.value.downloadedBytes shouldBe DOWNLOADED_BYTES
            localServers shouldContainExactly listOf(OWNER)
            coVerify { local.getEpisodes(SERIES_ID, SEASON_ID) }
            coVerify { local.getSeriesEpisodes(SERIES_ID) }
            coVerify(exactly = 0) { repository.getItem(any()) }
            coVerify(exactly = 0) { repository.getEpisodes(any(), any()) }
            coVerify(exactly = 0) { repository.getSeriesEpisodes(any()) }
            coVerify(exactly = 0) { repository.getSeasons(any()) }
            coVerify(exactly = 0) { repository.getNextUpForSeries(any()) }
            coVerify(exactly = 0) { repository.getSimilarItems(any(), any()) }
            verify(exactly = 0) { downloads.observeStates() }
            verify(exactly = 0) { downloads.observeBytesOnDisk(any()) }
        }

    @Test
    fun `a connectivity change does not reload anything`() =
        runTest(dispatcher) {
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(movie)

            viewModel(ownerServerId = OWNER)
            advanceUntilIdle()
            connectivityChanges.tryEmit(Unit)
            advanceUntilIdle()

            coVerify(exactly = 1) { local.getItem(ITEM_ID) }
            verify(exactly = 0) { connectivityRefresher.connectivityChanged }
        }

    @Test
    fun `selection and group actions do nothing at all`() =
        runTest(dispatcher) {
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(movie)
            activeGroup.value = mockkGroup()

            val model = viewModel(ownerServerId = OWNER)
            advanceUntilIdle()
            model.onSelection(SelectionIntent.Toggle(ITEM_ID))
            model.onGroupAction(GroupAction.PLAY_NEXT)
            advanceUntilIdle()

            model.selection.value.isActive shouldBe false
            model.uiState.value.userMessage
                .shouldBeNull()
            verify(exactly = 0) { userDataRepository.changes }
            coVerify(exactly = 0) { syncPlaySession.addToGroupQueue(any(), any()) }
            coVerify(exactly = 0) { syncPlaySession.playForGroup(any(), any()) }
        }

    @Test
    fun `watched and favourite are written for the account that downloaded it, and patch the page`() =
        runTest(dispatcher) {
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(movie)
            coEvery {
                userDataRepository.writeForDownloadOwner(OWNER, ITEM_ID, UserDataRepository.Write.Played(true))
            } returns AppResult.Success(UserData(played = true))
            coEvery {
                userDataRepository.writeForDownloadOwner(OWNER, ITEM_ID, UserDataRepository.Write.Favorite(true))
            } returns AppResult.Success(UserData(played = true, isFavorite = true))

            val model = viewModel(ownerServerId = OWNER)
            advanceUntilIdle()
            model.toggleWatched()
            advanceUntilIdle()
            model.uiState.value.item
                ?.userData
                ?.played shouldBe true
            model.toggleFavorite()
            advanceUntilIdle()

            model.uiState.value.item
                ?.userData
                ?.isFavorite shouldBe true
            model.uiState.value.userMessage
                .shouldBeNull()
            coVerify(exactly = 0) { userDataRepository.setPlayed(any(), any()) }
            coVerify(exactly = 0) { userDataRepository.setFavorite(any(), any()) }
            verify(exactly = 0) { userDataRepository.changes }
        }

    @Test
    fun `a write with no owner to file it under says it failed`() =
        runTest(dispatcher) {
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(movie)
            coEvery { userDataRepository.writeForDownloadOwner(any(), any(), any()) } returns
                AppResult.Failure(AppError.NotFound(ITEM_ID))

            val model = viewModel(ownerServerId = OWNER)
            advanceUntilIdle()
            model.toggleWatched()
            advanceUntilIdle()

            model.uiState.value.userMessage shouldBe UserMessage.UserDataWriteFailed
            model.uiState.value.item
                ?.userData
                ?.played shouldBe false
        }

    @Test
    fun `a foreign series or season has no row to name an owner, so offers and writes no watch state`() =
        runTest(dispatcher) {
            for (container in listOf(series, season)) {
                coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(container)

                val model = viewModel(ownerServerId = OWNER)
                advanceUntilIdle()
                model.toggleWatched()
                model.toggleFavorite()
                advanceUntilIdle()

                model.uiState.value.offersWatchState shouldBe false
            }
            coVerify(exactly = 0) { userDataRepository.writeForDownloadOwner(any(), any(), any()) }
        }

    @Test
    fun `a write for the owner landing after the page loaded reaches it without a reload`() =
        runTest(dispatcher) {
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(movie)

            val model = viewModel(ownerServerId = OWNER)
            advanceUntilIdle()
            model.onScreenStart()
            ownerChanges.emit(UserDataChange(ITEM_ID, UserData(playbackPositionTicks = RESUME_TICKS)))
            advanceUntilIdle()

            model.uiState.value.item
                ?.userData
                ?.playbackPositionTicks shouldBe RESUME_TICKS
            model.uiState.value.playTarget
                ?.let(::playbackStartTicks) shouldBe RESUME_TICKS
            coVerify(exactly = 1) { local.getItem(ITEM_ID) }
            verify { userDataRepository.downloadOwnerChanges(OWNER) }
        }

    @Test
    fun `the signed-in server's page never follows the owner feed`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)

            viewModel()
            advanceUntilIdle()

            verify(exactly = 0) { userDataRepository.downloadOwnerChanges(any()) }
        }

    @Test
    fun `the delete dialog can name the server the download belongs to`() =
        runTest(dispatcher) {
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(movie)

            val model = viewModel(ownerServerId = OWNER)
            advanceUntilIdle()
            model.uiState.value.ownerServerName
                .shouldBeNull()

            downloadServers.value = DownloadServers(names = mapOf(OWNER to "test-server"))
            advanceUntilIdle()

            model.uiState.value.ownerServerName shouldBe "test-server"
        }

    @Test
    fun `the leaving panel and keep forever never ask the signed-in server`() =
        runTest(dispatcher) {
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(movie)

            val model = viewModel(ownerServerId = OWNER)
            advanceUntilIdle()
            model.onScreenStart()
            model.onScreenStart()
            model.refresh()
            advanceUntilIdle()

            model.leavingUi.value shouldBe DetailLeavingUi()
            coVerify(exactly = 0) { prune.keepForeverState(any()) }
            verify(exactly = 0) { prune.refreshNotices() }
            verify(exactly = 0) { prune.refreshNoticesIfStale() }
        }

    @Test
    fun `the download button only removes what is finished, from the owner's rows`() =
        runTest(dispatcher) {
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(movie)
            coEvery { downloads.deleteRows(any()) } returns AppResult.Success(0L)

            val model = viewModel(ownerServerId = OWNER)
            advanceUntilIdle()
            model.onDownloadClick()
            model.uiState.value.showDeleteConfirmation shouldBe true
            model.confirmDeleteDownload()
            advanceUntilIdle()

            coVerify { downloads.deleteRows(listOf(DownloadKey(OWNER, ITEM_ID))) }
            model.uiState.value.userMessage shouldBe UserMessage.DownloadDeleted
            coVerify(exactly = 0) { downloads.deleteAll(any()) }
            coVerify(exactly = 0) { downloads.enqueue(any()) }
        }

    @Test
    fun `a download that is not finished offers nothing to enqueue, retry or cancel`() =
        runTest(dispatcher) {
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(movie)

            for (state in listOf(DownloadState.NotDownloaded, DownloadState.Failed, DownloadState.Queued)) {
                ownerStates.value = mapOf(ITEM_ID to state)
                val model = viewModel(ownerServerId = OWNER)
                advanceUntilIdle()
                model.onDownloadClick()
                advanceUntilIdle()
                model.uiState.value.showDeleteConfirmation shouldBe false
            }

            coVerify(exactly = 0) { downloads.enqueue(any()) }
            coVerify(exactly = 0) { downloads.resume(any<String>()) }
            coVerify(exactly = 0) { downloads.deleteAll(any()) }
            coVerify(exactly = 0) { downloads.deleteRows(any()) }
        }

    @Test
    fun `play opens the foreign player route with the owner and the position the page read`() =
        runTest(dispatcher) {
            val resumable = movie.copy(userData = UserData(playbackPositionTicks = RESUME_TICKS))
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(resumable)
            activeGroup.value = mockkGroup()

            val model = viewModel(ownerServerId = OWNER)
            advanceUntilIdle()

            model.playRequests.test {
                model.onPlay(model.uiState.value.playTarget!!)
                awaitItem() shouldBe PlayRequest(ITEM_ID, RESUME_TICKS, OWNER)
            }
            coVerify(exactly = 0) { syncPlaySession.playForGroup(any(), any()) }
        }

    @Test
    fun `a foreign film or episode offers watched and the heart where an own page does, a container neither`() {
        for (item in listOf(movie, episode)) {
            val state = foreignPage(item)
            val actions = foreignActions(state)
            actions.onToggleWatched.shouldNotBeNull()
            actions.onToggleFavorite.shouldNotBeNull()
            state.overlaysFavorite(DetailLayout.COMPACT) shouldBe true
            state.overlaysFavorite(DetailLayout.MEDIUM) shouldBe true
            state.overlaysFavorite(DetailLayout.WIDE) shouldBe false
        }
        for (item in listOf(series, season)) {
            val state = foreignPage(item)
            val actions = foreignActions(state)
            actions.onToggleWatched.shouldBeNull()
            actions.onToggleFavorite.shouldBeNull()
            DetailLayout.entries.forEach { layout -> state.overlaysFavorite(layout) shouldBe false }
        }
    }

    @Test
    fun `once its download is removed a foreign page offers no watched or heart`() {
        val removed = foreignPage(movie).copy(downloadState = DownloadState.NotDownloaded)

        removed.offersWatchState shouldBe false
        foreignActions(removed).onToggleWatched.shouldBeNull()
        DetailLayout.entries.forEach { layout -> removed.overlaysFavorite(layout) shouldBe false }
    }

    @Test
    fun `the signed-in server's page keeps the overlay heart off the wide layout only`() {
        val own = ItemDetailUiState(item = movie)

        own.overlaysFavorite(DetailLayout.COMPACT) shouldBe true
        own.overlaysFavorite(DetailLayout.WIDE) shouldBe false
    }

    @Test
    fun `a foreign page's Download button is Remove for a finished download and absent otherwise`() {
        foreignActions(
            ItemDetailUiState(item = movie, ownerServerId = OWNER, downloadState = DownloadState.Downloaded),
        ).onDownload.shouldNotBeNull()
        foreignActions(
            ItemDetailUiState(item = movie, ownerServerId = OWNER, downloadState = DownloadState.Queued),
        ).onDownload.shouldBeNull()
    }

    @Test
    fun `a foreign page offers no batch selection, the signed-in server's does`() {
        ItemDetailUiState(ownerServerId = OWNER).offersSelection shouldBe false
        ItemDetailUiState().offersSelection shouldBe true
    }

    @Test
    fun `the signed-in server's page is unchanged by the owner path`() =
        runTest(dispatcher) {
            coEvery { repository.getItem(ITEM_ID) } returns AppResult.Success(movie)

            val model = viewModel()
            advanceUntilIdle()

            model.uiState.value.isForeign shouldBe false
            localServers shouldBe emptyList()
            coVerify(exactly = 0) { local.getItem(any()) }
            verify(exactly = 0) { downloads.observeStatesOf(any()) }
        }

    private fun foreignPage(item: JellyfinItem) =
        ItemDetailUiState(item = item, ownerServerId = OWNER, downloadState = DownloadState.Downloaded)

    private fun foreignActions(state: ItemDetailUiState) =
        foreignActions(state, onPlay = {}, onDownload = {}, onToggleWatched = {}, onToggleFavorite = {})

    private fun mockkGroup() = SyncPlayGroupHandle(id = "group-1", name = "Film night", participantCount = 2)

    private companion object {
        const val OWNER = "11111111-1111-1111-1111-111111111111"
        const val DOWNLOADED_BYTES = 4_000_000L
        const val RESUME_TICKS = 12_000_000_000L
    }
}
