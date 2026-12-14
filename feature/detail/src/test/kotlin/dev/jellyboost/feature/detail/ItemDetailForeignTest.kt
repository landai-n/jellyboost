package dev.jellyboost.feature.detail

import app.cash.turbine.test
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.common.selection.SelectionIntent
import dev.jellyboost.core.common.syncplay.SyncPlayGroupHandle
import dev.jellyboost.data.downloads.model.DownloadKey
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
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
 * the signed-in server, and Play goes to the foreign player route.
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
    fun `watched, favourite, selection and group actions do nothing at all`() =
        runTest(dispatcher) {
            coEvery { local.getItem(ITEM_ID) } returns AppResult.Success(movie)
            activeGroup.value = mockkGroup()

            val model = viewModel(ownerServerId = OWNER)
            advanceUntilIdle()
            model.toggleWatched()
            model.toggleFavorite()
            model.onSelection(SelectionIntent.Toggle(ITEM_ID))
            model.onGroupAction(GroupAction.PLAY_NEXT)
            advanceUntilIdle()

            model.selection.value.isActive shouldBe false
            model.uiState.value.userMessage
                .shouldBeNull()
            coVerify(exactly = 0) { userDataRepository.setPlayed(any(), any()) }
            coVerify(exactly = 0) { userDataRepository.setFavorite(any(), any()) }
            verify(exactly = 0) { userDataRepository.changes }
            coVerify(exactly = 0) { syncPlaySession.addToGroupQueue(any(), any()) }
            coVerify(exactly = 0) { syncPlaySession.playForGroup(any(), any()) }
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
    fun `play opens the foreign player route with the owner and the cached position`() =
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

    private fun mockkGroup() = SyncPlayGroupHandle(id = "group-1", name = "Film night", participantCount = 2)

    private companion object {
        const val OWNER = "11111111-1111-1111-1111-111111111111"
        const val DOWNLOADED_BYTES = 4_000_000L
        const val RESUME_TICKS = 12_000_000_000L
    }
}
