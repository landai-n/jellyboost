package dev.jellyboost.feature.auth

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.SavedAccountsRepository
import dev.jellyboost.core.network.ServerDiscoveryRepository
import dev.jellyboost.core.network.model.ResolvedServer
import dev.jellyboost.core.network.model.SavedServer
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.util.UUID

class SignInAsViewModelTest {
    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val saved =
        MutableStateFlow(
            listOf(
                SavedServer(
                    id = SERVER,
                    name = "test-server",
                    version = "10.11.0",
                    address = ADDRESS,
                    accounts = emptyList(),
                    isActive = false,
                ),
            ),
        )
    private val savedAccounts = mockk<SavedAccountsRepository> { every { observeSavedServers() } returns saved }
    private val discovery =
        mockk<ServerDiscoveryRepository> {
            coEvery { resolveServerAddress(ADDRESS) } returns AppResult.Success(LIVE)
        }
    private val store = PendingServerStore()

    private fun viewModel(
        serverId: String,
        userName: String?,
    ) = SignInAsViewModel(
        savedStateHandle = SavedStateHandle(mapOf("serverId" to serverId, "userName" to userName)),
        savedAccounts = savedAccounts,
        serverDiscoveryRepository = discovery,
        pendingServerStore = store,
    )

    @Test
    fun `a saved server hands Login its address and the username`() =
        runTest {
            viewModel(SERVER.toString(), "Sam").ready.test {
                awaitItem() shouldBe true
            }
            store.server?.address shouldBe "http://192.168.1.10:8096"
            store.server?.serverId shouldBe SERVER
            store.prefilledUserName shouldBe "Sam"
        }

    @Test
    fun `someone else gets an empty username`() =
        runTest {
            viewModel(SERVER.toString(), null).ready.test {
                awaitItem() shouldBe true
            }
            store.prefilledUserName shouldBe null
        }

    @Test
    fun `a server forgotten meanwhile goes back, leaving the store alone`() =
        runTest {
            viewModel(UUID.randomUUID().toString(), "Sam").ready.test {
                awaitItem() shouldBe false
            }
            store.server shouldBe null
        }

    @Test
    fun `the saved address is checked live, and Login gets the version the server reports now`() =
        runTest {
            // Stored "10.11.0" is what the server ran at the last sign-in; it has been upgraded since.
            viewModel(SERVER.toString(), "Sam").ready.test {
                awaitItem() shouldBe true
            }
            coVerify(exactly = 1) { discovery.resolveServerAddress(ADDRESS) }
            store.server?.version shouldBe "12.4.0"
        }

    @Test
    fun `a server still below the minimum shows the unsupported-version error and never reaches Login`() =
        runTest {
            coEvery { discovery.resolveServerAddress(ADDRESS) } returns
                AppResult.Failure(AppError.ServerResolution(incompatibleAddresses = listOf(ADDRESS)))

            val viewModel = viewModel(SERVER.toString(), "Sam")
            viewModel.ready.test {
                expectNoEvents()
            }

            viewModel.uiState.value.error shouldBe
                AuthErrorMessage.ServerResolution(unreachable = emptyList(), incompatible = listOf(ADDRESS))
            store.server shouldBe null
        }

    @Test
    fun `an address that now answers as another server is refused`() =
        runTest {
            coEvery { discovery.resolveServerAddress(ADDRESS) } returns
                AppResult.Success(LIVE.copy(serverId = UUID.randomUUID()))

            val viewModel = viewModel(SERVER.toString(), "Sam")
            viewModel.ready.test {
                expectNoEvents()
            }

            viewModel.uiState.value.error shouldBe AuthErrorMessage.CannotConnect
            store.server shouldBe null
        }

    @Test
    fun `a retry after the server is upgraded goes on to Login`() =
        runTest {
            coEvery { discovery.resolveServerAddress(ADDRESS) } returns
                AppResult.Failure(AppError.ServerResolution(incompatibleAddresses = listOf(ADDRESS)))
            val viewModel = viewModel(SERVER.toString(), "Sam")

            coEvery { discovery.resolveServerAddress(ADDRESS) } returns AppResult.Success(LIVE)
            viewModel.retry()

            viewModel.ready.test {
                awaitItem() shouldBe true
            }
            viewModel.uiState.value.error shouldBe null
            store.server shouldBe LIVE
        }

    private companion object {
        val SERVER: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000a")
        const val ADDRESS = "http://192.168.1.10:8096"
        val LIVE = ResolvedServer(serverId = SERVER, name = "test-server", version = "12.4.0", address = ADDRESS)
    }
}
