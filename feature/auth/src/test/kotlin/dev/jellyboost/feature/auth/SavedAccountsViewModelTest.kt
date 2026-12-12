package dev.jellyboost.feature.auth

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.playback.ActivePlayback
import dev.jellyboost.core.common.playback.NowPlaying
import dev.jellyboost.core.network.SavedAccountsRepository
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SavedAccount
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.model.SwitchResult
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class SavedAccountsViewModelTest {
    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val servers = MutableStateFlow(listOf(server(ready(SAM), signedOut(ALEX))))
    private val savedAccounts =
        mockk<SavedAccountsRepository>(relaxed = true) { every { observeSavedServers() } returns servers }
    private val sessionRepository =
        mockk<SessionRepository> {
            every { sessionState } returns
                MutableStateFlow(
                    SessionState.LoggedIn(
                        serverId = SERVER,
                        userId = UUID(0L, 9L),
                        userName = "Casey",
                        serverName = "test-server",
                        serverVersion = null,
                        generation = 1,
                    ),
                )
        }
    private var playing: NowPlaying? = null
    private val activePlayback =
        object : ActivePlayback {
            override fun current(): NowPlaying? = playing
        }

    private fun viewModel() =
        SavedAccountsViewModel(
            savedStateHandle = SavedStateHandle(mapOf("serverId" to SERVER.toString())),
            savedAccounts = savedAccounts,
            sessionRepository = sessionRepository,
            clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
            activePlayback = activePlayback,
        )

    @Test
    fun `a held token switches and reports it`() =
        runTest {
            coEvery { sessionRepository.switchTo(SERVER, SAM) } returns SwitchResult.Switched
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }

            viewModel.navigationEvents.test {
                viewModel.onAccountClick(ready(SAM))
                awaitItem() shouldBe SavedAccountsEvent.Switched
            }
            viewModel.uiState.value.switchingTo shouldBe null
        }

    @Test
    fun `playing, a switch asks first and only the confirm switches`() =
        runTest {
            playing = NowPlaying(NowPlaying.Kind.MUSIC, "A song")
            coEvery { sessionRepository.switchTo(SERVER, SAM) } returns SwitchResult.Switched
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }

            viewModel.onAccountClick(ready(SAM))
            advanceUntilIdle()
            viewModel.uiState.value.pendingStop shouldBe PendingStop(ready(SAM), "Casey", "test-server", "A song")
            coVerify(exactly = 0) { sessionRepository.switchTo(any(), any()) }

            viewModel.navigationEvents.test {
                viewModel.confirmStop()
                awaitItem() shouldBe SavedAccountsEvent.Switched
            }
        }

    @Test
    fun `declining the stop switches nothing`() =
        runTest {
            playing = NowPlaying(NowPlaying.Kind.VIDEO, null)
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }

            viewModel.onAccountClick(ready(SAM))
            viewModel.dismissStop()
            advanceUntilIdle()

            viewModel.uiState.value.pendingStop shouldBe null
            coVerify(exactly = 0) { sessionRepository.switchTo(any(), any()) }
        }

    @Test
    fun `a refused token lands on sign-in with the username filled in`() =
        runTest {
            coEvery { sessionRepository.switchTo(SERVER, SAM) } returns SwitchResult.NeedsSignIn
            val viewModel = viewModel()

            viewModel.navigationEvents.test {
                viewModel.onAccountClick(ready(SAM))
                awaitItem() shouldBe SavedAccountsEvent.SignIn(SERVER.toString(), "Sam")
            }
        }

    @Test
    fun `a failed switch stays on the screen and says so`() =
        runTest {
            coEvery { sessionRepository.switchTo(SERVER, SAM) } returns SwitchResult.Failed(AppError.Unknown())
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }

            viewModel.onAccountClick(ready(SAM))
            advanceUntilIdle()

            viewModel.uiState.value.failed shouldBe true
            viewModel.uiState.value.switchingTo shouldBe null
        }

    @Test
    fun `an account without a token goes straight to sign-in, never trying a switch`() =
        runTest {
            val viewModel = viewModel()

            viewModel.navigationEvents.test {
                viewModel.onAccountClick(signedOut(ALEX))
                awaitItem() shouldBe SavedAccountsEvent.SignIn(SERVER.toString(), "Alex")
            }
            coVerify(exactly = 0) { sessionRepository.switchTo(any(), any()) }
        }

    @Test
    fun `a long-press asks, and the second tap removes the account`() =
        runTest {
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()

            viewModel.onAccountLongPress(signedOut(ALEX))
            advanceUntilIdle()
            viewModel.uiState.value.confirmingRemoval shouldBe ALEX

            viewModel.onAccountClick(signedOut(ALEX))
            advanceUntilIdle()
            coVerify(exactly = 1) { savedAccounts.forgetAccount(SERVER, ALEX) }
            viewModel.uiState.value.confirmingRemoval shouldBe null
        }

    @Test
    fun `the active account cannot be long-pressed into removal`() =
        runTest {
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }

            viewModel.onAccountLongPress(ready(SAM).copy(isActive = true))
            advanceUntilIdle()

            viewModel.uiState.value.confirmingRemoval shouldBe null
        }

    @Test
    fun `removing the server's last account leaves the screen`() =
        runTest {
            servers.value = listOf(server(signedOut(ALEX)))
            coEvery { savedAccounts.forgetAccount(SERVER, ALEX) } returns AppResult.Success(Unit)
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()

            viewModel.navigationEvents.test {
                viewModel.remove(signedOut(ALEX))
                awaitItem() shouldBe SavedAccountsEvent.ServerGone
            }
        }

    @Test
    fun `sign in as someone else opens sign-in with no username`() =
        runTest {
            val viewModel = viewModel()

            viewModel.navigationEvents.test {
                viewModel.signInAsSomeoneElse()
                awaitItem() shouldBe SavedAccountsEvent.SignIn(SERVER.toString(), null)
            }
        }

    private fun ready(id: UUID) = account(id, "Sam", canSwitch = true)

    private fun signedOut(id: UUID) = account(id, "Alex", canSwitch = false)

    private fun account(
        id: UUID,
        name: String,
        canSwitch: Boolean,
    ) = SavedAccount(
        serverId = SERVER,
        userId = id,
        name = name,
        primaryImageTag = null,
        lastUsedAt = null,
        canSwitchDirectly = canSwitch,
        isActive = false,
    )

    private fun server(vararg accounts: SavedAccount) =
        SavedServer(
            id = SERVER,
            name = "test-server",
            version = null,
            address = "http://192.168.1.10:8096",
            accounts = accounts.toList(),
            isActive = false,
        )

    private companion object {
        val SERVER: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000a")
        val SAM: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val ALEX: UUID = UUID.fromString("00000000-0000-0000-0000-000000000002")
    }
}
