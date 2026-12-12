package dev.jellyboost.feature.auth

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import dev.jellyboost.core.network.SavedAccountsRepository
import dev.jellyboost.core.network.model.SavedServer
import io.kotest.matchers.shouldBe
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
                    address = "http://192.168.1.10:8096",
                    accounts = emptyList(),
                    isActive = false,
                ),
            ),
        )
    private val savedAccounts = mockk<SavedAccountsRepository> { every { observeSavedServers() } returns saved }
    private val store = PendingServerStore()

    private fun viewModel(
        serverId: String,
        userName: String?,
    ) = SignInAsViewModel(
        savedStateHandle = SavedStateHandle(mapOf("serverId" to serverId, "userName" to userName)),
        savedAccounts = savedAccounts,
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

    private companion object {
        val SERVER: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    }
}
