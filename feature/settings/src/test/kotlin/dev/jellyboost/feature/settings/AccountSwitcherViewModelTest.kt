package dev.jellyboost.feature.settings

import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.playback.ActivePlayback
import dev.jellyboost.core.common.playback.NowPlaying
import dev.jellyboost.core.network.SavedAccountsRepository
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SavedAccount
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.model.SwitchResult
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coEvery
import io.mockk.coVerify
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
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class AccountSwitcherViewModelTest {
    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val target = account(MIKA, "Mika", canSwitch = true)
    private val signedOut = account(ALEX, "Alex", canSwitch = false)
    private val server =
        SavedServer(
            id = SERVER,
            name = "test-server",
            version = null,
            address = "http://192.168.1.10:8096",
            accounts = listOf(account(SAM, "Sam", canSwitch = true).copy(isActive = true), target, signedOut),
            isActive = true,
        )
    private val savedAccounts =
        mockk<SavedAccountsRepository> { every { observeSavedServers() } returns MutableStateFlow(listOf(server)) }
    private val sessionRepository =
        mockk<SessionRepository> {
            every { sessionState } returns
                MutableStateFlow(
                    SessionState.LoggedIn(
                        serverId = SERVER,
                        userId = SAM,
                        userName = "Sam",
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

    private fun TestScope.viewModel() =
        AccountSwitcherViewModel(savedAccounts, sessionRepository, activePlayback).also { vm ->
            backgroundScope.launch { vm.uiState.collect {} }
        }

    @Test
    fun `a held account switches and closes the sheet`() =
        runTest {
            coEvery { sessionRepository.switchTo(SERVER, MIKA) } returns SwitchResult.Switched
            val viewModel = viewModel()

            viewModel.navigationEvents.test {
                viewModel.onAccountClick(server, target)
                awaitItem() shouldBe AccountSwitcherEvent.Switched
            }
            viewModel.uiState.value.switchingTo shouldBe null
        }

    @Test
    fun `a refused token flips the row to sign-in and the next tap signs in`() =
        runTest {
            coEvery { sessionRepository.switchTo(SERVER, MIKA) } returns SwitchResult.NeedsSignIn
            val viewModel = viewModel()

            viewModel.onAccountClick(server, target)
            advanceUntilIdle()
            viewModel.uiState.value.refused shouldBe RefusedSwitch(SERVER, MIKA, "Mika", "test-server")

            viewModel.navigationEvents.test {
                viewModel.onAccountClick(server, target)
                awaitItem() shouldBe AccountSwitcherEvent.SignIn(SERVER.toString(), "Mika")
            }
            coVerify(exactly = 1) { sessionRepository.switchTo(any(), any()) }
        }

    @Test
    fun `a failed switch keeps the sheet up and says so`() =
        runTest {
            coEvery { sessionRepository.switchTo(SERVER, MIKA) } returns SwitchResult.Failed(AppError.Unknown())
            val viewModel = viewModel()

            viewModel.onAccountClick(server, target)
            advanceUntilIdle()

            viewModel.uiState.value.failed shouldBe true
            viewModel.uiState.value.switchingTo shouldBe null
        }

    @Test
    fun `an account without a token signs in without trying`() =
        runTest {
            val viewModel = viewModel()

            viewModel.navigationEvents.test {
                viewModel.onAccountClick(server, signedOut)
                awaitItem() shouldBe AccountSwitcherEvent.SignIn(SERVER.toString(), "Alex")
            }
            coVerify(exactly = 0) { sessionRepository.switchTo(any(), any()) }
        }

    @Test
    fun `playback asks first, naming the account it leaves, and only the confirm switches`() =
        runTest {
            playing = NowPlaying(NowPlaying.Kind.VIDEO, "A film")
            coEvery { sessionRepository.switchTo(SERVER, MIKA) } returns SwitchResult.Switched
            val viewModel = viewModel()
            advanceUntilIdle()

            viewModel.onAccountClick(server, target)
            advanceUntilIdle()
            val pending = viewModel.uiState.value.pending
            pending shouldNotBe null
            pending?.outgoingUserName shouldBe "Sam"
            pending?.userName shouldBe "Mika"
            coVerify(exactly = 0) { sessionRepository.switchTo(any(), any()) }

            viewModel.navigationEvents.test {
                viewModel.confirmPending()
                awaitItem() shouldBe AccountSwitcherEvent.Switched
            }
        }

    @Test
    fun `declining the stop leaves playback and the session alone`() =
        runTest {
            playing = NowPlaying(NowPlaying.Kind.MUSIC, null)
            val viewModel = viewModel()

            viewModel.onAccountClick(server, target)
            viewModel.dismissPending()
            advanceUntilIdle()

            viewModel.uiState.value.pending shouldBe null
            coVerify(exactly = 0) { sessionRepository.switchTo(any(), any()) }
        }

    @Test
    fun `tapping the current account switches nothing and closes the sheet`() =
        runTest {
            val viewModel = viewModel()

            viewModel.navigationEvents.test {
                viewModel.onAccountClick(server, server.accounts.first())
                awaitItem() shouldBe AccountSwitcherEvent.Closed
            }

            coVerify(exactly = 0) { sessionRepository.switchTo(any(), any()) }
        }

    @Test
    fun `what the last opening said is gone when the sheet closes`() =
        runTest {
            coEvery { sessionRepository.switchTo(SERVER, MIKA) } returns SwitchResult.Failed(AppError.Unknown())
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.onAccountClick(server, target)
            advanceUntilIdle()
            playing = NowPlaying(NowPlaying.Kind.MUSIC, null)
            viewModel.onAccountClick(server, target)
            viewModel.uiState.value.failed shouldBe true
            viewModel.uiState.value.pending shouldNotBe null

            viewModel.onSheetClosed()
            advanceUntilIdle()

            viewModel.uiState.value.failed shouldBe false
            viewModel.uiState.value.pending shouldBe null
            viewModel.uiState.value.refused shouldBe null
        }

    @Test
    fun `add another server is its own event`() =
        runTest {
            val viewModel = viewModel()

            viewModel.navigationEvents.test {
                viewModel.addServer()
                awaitItem() shouldBe AccountSwitcherEvent.AddServer
            }
        }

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

    private companion object {
        val SERVER: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000a")
        val SAM: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val MIKA: UUID = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val ALEX: UUID = UUID.fromString("00000000-0000-0000-0000-000000000003")
    }
}
