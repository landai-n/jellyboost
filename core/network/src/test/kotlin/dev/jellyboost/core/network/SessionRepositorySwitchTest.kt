package dev.jellyboost.core.network

import app.cash.turbine.test
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.database.entities.ServerEntity
import dev.jellyboost.core.network.TestFixtures.ACCESS_TOKEN
import dev.jellyboost.core.network.TestFixtures.SERVER_ADDRESS
import dev.jellyboost.core.network.TestFixtures.SERVER_ID
import dev.jellyboost.core.network.TestFixtures.USER_ID
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.model.SwitchResult
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.api.UserDto
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Instant
import java.util.UUID

/** Switching accounts, signing in over one, and how a switch interleaves with a restore. */
internal class SessionRepositorySwitchTest : SessionRepositoryFixtures() {
    @Test
    @DisplayName("a restore that read the store before a switch landed does not overwrite the switch")
    fun aRestoreCannotOverwriteASwitch() =
        runTest {
            val repository = repository()
            givenOtherAccountRows()
            val readAnswers = CompletableDeferred<Unit>()
            coEvery { secureCredentialStore.read() } coAnswers {
                readAnswers.await()
                null
            }

            val restore = launch { repository.restoreSession() }
            advanceUntilIdle()
            val switch = async { repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID) }
            advanceUntilIdle()
            readAnswers.complete(Unit)
            restore.join()
            switch.await() shouldBe SwitchResult.Switched

            repository.sessionState.value
                .shouldBeInstanceOf<SessionState.LoggedIn>()
                .userId shouldBe OTHER_USER_ID
        }

    // ---- switching accounts -------------------------------------------------------------------

    @Test
    @DisplayName("switching to a held account activates its token and publishes it as a new generation")
    fun switchActivatesTheHeldAccount() =
        runTest {
            val repository = signedIn()
            val before =
                repository.sessionState.value
                    .let { it as SessionState.LoggedIn }
                    .generation
            givenOtherAccountRows()

            repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID) shouldBe SwitchResult.Switched

            val after = repository.sessionState.value.shouldBeInstanceOf<SessionState.LoggedIn>()
            after.serverId shouldBe OTHER_SERVER_ID
            after.userId shouldBe OTHER_USER_ID
            after.generation shouldNotBe before
            coVerify(exactly = 1) { secureCredentialStore.save(otherStored) }
            coVerify(exactly = 0) { secureCredentialStore.clear() }
            coVerify { apiClientProvider.useSession(OTHER_ADDRESS, "other-token", any()) }
            coVerify { userDao.markUsed(OTHER_USER_ID, Instant.EPOCH) }
        }

    @Test
    @DisplayName("a switch runs the outgoing session's hooks but never ends it on the server")
    fun switchRunsHooksWithoutEndingTheSession() =
        runTest {
            val repository = signedIn()
            givenOtherAccountRows()
            var hookRan = false
            signOutHooks += SignOutHook { hookRan = true }

            repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID)

            hookRan shouldBe true
            coVerify(exactly = 0) { apiFacade.reportSessionEnded() }
        }

    @Test
    @DisplayName("the outgoing account's browse cache goes, its unsynced changes stay")
    fun switchForgetsTheOutgoingCache() =
        runTest {
            val repository = signedIn()
            givenOtherAccountRows()

            repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID)

            coVerify { itemDao.deleteBrowseCache(SERVER_ID, ItemSource.BROWSE_CACHE) }
            coVerify { userDataDao.deleteSynced(USER_ID) }
        }

    @Test
    @DisplayName("a switch stops the outgoing identity being current before its data is purged")
    fun switchInvalidatesBeforePurging() =
        runTest {
            val repository = signedIn()
            givenOtherAccountRows()

            repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID)

            coVerifyOrder {
                apiClientProvider.clearSession()
                userDataDao.deleteSynced(USER_ID)
                apiClientProvider.useSession(OTHER_ADDRESS, "other-token", any())
            }
        }

    @Test
    @DisplayName("a token the server says belongs to somebody else is refused and forgotten")
    fun tokenOfAnotherUserIsRefused() =
        runTest {
            val repository = signedIn()
            givenOtherAccountRows()
            coEvery { apiFacade.getCurrentUserWith(OTHER_ADDRESS, "other-token") } returns
                mockk<UserDto> { every { id } returns UUID.fromString("00000000-0000-0000-0000-0000000000ff") }
            val before = repository.sessionState.value

            repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID) shouldBe SwitchResult.NeedsSignIn

            coVerify(exactly = 1) { secureCredentialStore.forget(OTHER_SERVER_ID, OTHER_USER_ID) }
            repository.sessionState.value shouldBe before
        }

    @Test
    @DisplayName("an account with no held token needs a sign-in and leaves the session alone")
    fun switchWithoutTokenNeedsSignIn() =
        runTest {
            val repository = signedIn()
            val before = repository.sessionState.value
            coEvery { secureCredentialStore.readAccount(OTHER_SERVER_ID, OTHER_USER_ID) } returns null

            repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID) shouldBe SwitchResult.NeedsSignIn

            repository.sessionState.value shouldBe before
        }

    @Test
    @DisplayName("a token the server refuses is forgotten, and the session is left alone")
    fun refusedTokenIsForgotten() =
        runTest {
            val repository = signedIn()
            val before = repository.sessionState.value
            givenOtherAccountRows()
            coEvery { apiFacade.getCurrentUserWith(OTHER_ADDRESS, "other-token") } throws InvalidStatusException(401)

            repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID) shouldBe SwitchResult.NeedsSignIn

            coVerify(exactly = 1) { secureCredentialStore.forget(OTHER_SERVER_ID, OTHER_USER_ID) }
            repository.sessionState.value shouldBe before
        }

    @Test
    @DisplayName("a stored version below the minimum does not stop a switch: it may be stale since an upgrade")
    fun outdatedStoredVersionStillSwitches() =
        runTest {
            val repository = signedIn()
            givenOtherAccountRows()
            coEvery { serverDao.getServer(OTHER_SERVER_ID) } returns
                ServerEntity(id = OTHER_SERVER_ID, name = "test-server-2", version = "10.11.11")

            repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID) shouldBe SwitchResult.Switched

            coVerify { apiClientProvider.useSession(OTHER_ADDRESS, "other-token", any()) }
        }

    @Test
    @DisplayName("an unreachable server does not stop a switch: the token is not known to be bad")
    fun unreachableServerStillSwitches() =
        runTest {
            val repository = signedIn()
            givenOtherAccountRows()
            coEvery { apiFacade.getCurrentUserWith(OTHER_ADDRESS, "other-token") } throws IOException("offline")

            repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID) shouldBe SwitchResult.Switched

            coVerify(exactly = 0) { secureCredentialStore.forget(any(), any()) }
        }

    @Test
    @DisplayName("A to B to A ends on an identity that differs from the first A, so in-flight A work is refused")
    fun roundTripMintsAFreshIdentity() =
        runTest {
            val repository = signedIn()
            val first = sessionStateHolder.identity
            givenOtherAccountRows()
            coEvery { secureCredentialStore.readAccount(SERVER_ID, USER_ID) } returns storedSession
            coEvery { apiFacade.getCurrentUserWith(SERVER_ADDRESS, ACCESS_TOKEN) } returns
                mockk<UserDto> { every { id } returns USER_ID }

            repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID) shouldBe SwitchResult.Switched
            repository.switchTo(SERVER_ID, USER_ID) shouldBe SwitchResult.Switched

            val last = sessionStateHolder.identity
            last shouldNotBe first
            last?.isSameAccountAs(first ?: SessionIdentity(SERVER_ID, USER_ID)) shouldBe true
        }

    @Test
    @DisplayName("two sign-outs in a row end the session on the server once")
    fun doubleTapSignsOutOnce() =
        runTest {
            val repository = signedIn()

            val first = async { repository.signOut() }
            val second = async { repository.signOut() }
            first.await()
            second.await()

            coVerify(exactly = 1) { apiFacade.reportSessionEnded() }
            coVerify(exactly = 1) { secureCredentialStore.clear() }
        }

    @Test
    @DisplayName("two switches to the same account in a row leave the outgoing session once")
    fun doubleTapSwitchesOnce() =
        runTest {
            val repository = signedIn()
            givenOtherAccountRows()
            var hookRuns = 0
            signOutHooks += SignOutHook { hookRuns++ }

            val first = async { repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID) }
            val second = async { repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID) }

            first.await() shouldBe SwitchResult.Switched
            second.await() shouldBe SwitchResult.Switched
            hookRuns shouldBe 1
            coVerify(exactly = 1) { secureCredentialStore.save(otherStored) }
        }

    @Test
    @DisplayName("switching to the account already active does nothing")
    fun switchToSelfIsANoOp() =
        runTest {
            val repository = signedIn()

            repository.switchTo(SERVER_ID, USER_ID) shouldBe SwitchResult.Switched

            coVerify(exactly = 0) { secureCredentialStore.readAccount(any(), any()) }
        }

    @Test
    @DisplayName("a completed switch is announced once; a no-op or refused one is not")
    fun switchIsAnnouncedOnlyWhenItHappens() =
        runTest {
            val repository = signedIn()
            givenOtherAccountRows()

            repository.switched.test {
                repository.switchTo(SERVER_ID, USER_ID)
                expectNoEvents()

                repository.switchTo(OTHER_SERVER_ID, OTHER_USER_ID)
                val notice = awaitItem()
                notice.userId shouldBe OTHER_USER_ID
                notice.serverId shouldBe OTHER_SERVER_ID
                expectNoEvents()
            }
        }

    @Test
    @DisplayName("a sign-in over another account runs its hooks and forgets its cache, keeping its token")
    fun leaveForSignInKeepsTheOutgoingToken() =
        runTest {
            val repository = signedIn()
            var hookRan = false
            signOutHooks += SignOutHook { hookRan = true }

            repository.leaveForSignIn(SessionIdentity(OTHER_SERVER_ID, OTHER_USER_ID))

            hookRan shouldBe true
            coVerifyOrder {
                apiClientProvider.clearSession()
                itemDao.deleteBrowseCache(SERVER_ID, ItemSource.BROWSE_CACHE)
            }
            coVerify(exactly = 0) { secureCredentialStore.clear() }
            coVerify(exactly = 0) { secureCredentialStore.forget(any(), any()) }
        }

    @Test
    @DisplayName("signing in again as the active account leaves nothing behind to forget")
    fun leaveForSignInAsSelfIsANoOp() =
        runTest {
            val repository = signedIn()
            var hookRan = false
            signOutHooks += SignOutHook { hookRan = true }

            repository.leaveForSignIn(SessionIdentity(SERVER_ID, USER_ID))

            hookRan shouldBe false
            coVerify(exactly = 0) { itemDao.deleteBrowseCache(any(), any()) }
        }
}
