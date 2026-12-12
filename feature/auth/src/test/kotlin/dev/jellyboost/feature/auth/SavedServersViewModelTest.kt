package dev.jellyboost.feature.auth

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.network.SavedAccountsRepository
import dev.jellyboost.core.network.model.DiscoveredServer
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.data.downloads.DownloadRepository
import dev.jellyboost.data.downloads.model.DownloadItem
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class SavedServersViewModelTest {
    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val saved = MutableStateFlow(listOf(server(HOME, active = true), server(AWAY, active = false)))
    private val savedAccounts =
        mockk<SavedAccountsRepository> {
            every { observeSavedServers() } returns saved
            coEvery { forgetServer(any()) } returns AppResult.Success(Unit)
        }
    private val downloads =
        mockk<DownloadRepository> {
            every { observeDownloads() } returns
                MutableStateFlow(listOf(download("a", AWAY), download("b", HOME), download("c", AWAY)))
            coEvery { deleteRows(any()) } returns AppResult.Success(2L)
        }

    private fun TestScope.viewModel() =
        SavedServersViewModel(savedAccounts, downloads, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)).also { vm ->
            backgroundScope.launch { vm.uiState.collect {} }
        }

    @Test
    fun `the active server cannot be forgotten`() =
        runTest {
            val viewModel = viewModel()
            advanceUntilIdle()

            viewModel.requestForget(saved.value.first())
            advanceUntilIdle()

            viewModel.uiState.value.forgetting shouldBe null
        }

    @Test
    fun `forgetting keeps the downloads unless asked`() =
        runTest {
            val viewModel = viewModel()
            viewModel.requestForget(saved.value[1])
            viewModel.confirmForget(deleteDownloads = false)
            advanceUntilIdle()

            coVerify(exactly = 1) { savedAccounts.forgetServer(AWAY) }
            coVerify(exactly = 0) { downloads.deleteRows(any()) }
            viewModel.uiState.value.forgetting shouldBe null
        }

    @Test
    fun `a download delete that fails does not stop the forget`() =
        runTest {
            coEvery { downloads.deleteRows(any()) } returns AppResult.Failure(AppError.Unknown())
            val viewModel = viewModel()
            viewModel.requestForget(saved.value[1])
            viewModel.confirmForget(deleteDownloads = true)
            advanceUntilIdle()

            coVerify(exactly = 1) { savedAccounts.forgetServer(AWAY) }
            viewModel.uiState.value.forgetFailed shouldBe false
        }

    @Test
    fun `forgetting with downloads deletes only that server's rows, before the server goes`() =
        runTest {
            val viewModel = viewModel()
            viewModel.requestForget(saved.value[1])
            viewModel.confirmForget(deleteDownloads = true)
            advanceUntilIdle()

            coVerifyOrder {
                downloads.deleteRows(listOf(download("a", AWAY).key, download("c", AWAY).key))
                savedAccounts.forgetServer(AWAY)
            }
        }

    @Test
    fun `a forget the database refused says so`() =
        runTest {
            coEvery { savedAccounts.forgetServer(AWAY) } returns AppResult.Failure(AppError.Unknown())
            val viewModel = viewModel()
            viewModel.requestForget(saved.value[1])
            viewModel.confirmForget(deleteDownloads = false)
            advanceUntilIdle()

            viewModel.uiState.value.forgetFailed shouldBe true
        }

    @Test
    fun `a saved server that is broadcasting is one card, marked on this network`() {
        val (cards, discovered) =
            mergeSavedAndDiscovered(
                saved = saved.value,
                discovered =
                    listOf(
                        DiscoveredServer(AWAY, "test-server", "http://192.168.1.10:8096"),
                        DiscoveredServer(OTHER, "test-server-2", "http://192.168.1.11:8096"),
                    ),
                nowMillis = 0L,
            )

        cards.map { it.server.id to it.onNetwork } shouldContainExactly listOf(HOME to false, AWAY to true)
        discovered.map { it.id } shouldContainExactly listOf(OTHER)
    }

    private fun server(
        id: UUID,
        active: Boolean,
    ) = SavedServer(
        id = id,
        name = "test-server",
        version = null,
        address = "http://192.168.1.10:8096",
        accounts = emptyList(),
        isActive = active,
    )

    private fun download(
        itemId: String,
        serverId: UUID,
    ) = DownloadItem(
        itemId = itemId,
        serverId = serverId.toString(),
        title = "Item $itemId",
        seriesName = null,
        status = DownloadStatus.DOWNLOADED,
        bytesDownloaded = 0L,
        bytesTotal = 0L,
        bytesOnDisk = 0L,
        queuePosition = 0,
    )

    private companion object {
        val HOME: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000a")
        val AWAY: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000b")
        val OTHER: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000c")
    }
}
