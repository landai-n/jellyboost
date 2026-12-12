package dev.jellyboost.core.network

import app.cash.turbine.test
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.dao.ServerDao
import dev.jellyboost.core.database.dao.ServerScopeDao
import dev.jellyboost.core.database.dao.UserDao
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.database.entities.ServerAddressEntity
import dev.jellyboost.core.database.entities.ServerEntity
import dev.jellyboost.core.database.entities.UserEntity
import dev.jellyboost.core.datastore.HomeLayoutStore
import dev.jellyboost.core.datastore.SecureCredentialStore
import dev.jellyboost.core.datastore.StoredSession
import dev.jellyboost.core.network.TestFixtures.ACCESS_TOKEN
import dev.jellyboost.core.network.TestFixtures.IDENTITY
import dev.jellyboost.core.network.TestFixtures.SERVER_ADDRESS
import dev.jellyboost.core.network.TestFixtures.SERVER_ID
import dev.jellyboost.core.network.TestFixtures.SERVER_NAME
import dev.jellyboost.core.network.TestFixtures.SERVER_VERSION
import dev.jellyboost.core.network.TestFixtures.USER_ID
import dev.jellyboost.core.network.TestFixtures.USER_NAME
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
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.api.UserDto
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class SessionRepositoryTest {
    private val apiFacade = mockk<JellyfinApiFacade>(relaxed = true)
    private val apiClientProvider = mockk<ApiClientProvider>(relaxed = true)
    private val serverDao = mockk<ServerDao>(relaxed = true)
    private val userDao = mockk<UserDao>(relaxed = true)
    private val userDataDao = mockk<UserDataDao>(relaxed = true)
    private val itemDao = mockk<ItemDao>(relaxed = true)
    private val secureCredentialStore = mockk<SecureCredentialStore>(relaxed = true)
    private val homeLayoutStore = mockk<HomeLayoutStore>(relaxed = true)
    private val serverScopeDao = mockk<ServerScopeDao>(relaxed = true)
    private val sessionStateHolder = SessionStateHolder()
    private val signOutHooks = linkedSetOf<SignOutHook>()

    private val storedSession =
        StoredSession(serverId = SERVER_ID, userId = USER_ID, accessToken = ACCESS_TOKEN)

    /**
     * A plain [SupervisorJob] on the test scheduler stands in for `@ApplicationScope`. Deliberately *not*
     * `runTest`'s `backgroundScope`: work launched there is invisible to [advanceUntilIdle], and a sign-out
     * that outlives its caller is precisely what these tests step through.
     */
    private fun TestScope.repository() =
        SessionRepository(
            apiFacade = apiFacade,
            apiClientProvider = apiClientProvider,
            serverDao = serverDao,
            userDao = userDao,
            userDataDao = userDataDao,
            itemDao = itemDao,
            secureCredentialStore = secureCredentialStore,
            sessionStateHolder = sessionStateHolder,
            homeLayoutStore = homeLayoutStore,
            legacyRowClaimer = LegacyRowClaimer(serverScopeDao),
            signOutHooks = signOutHooks,
            appScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
            clock = FIXED_CLOCK,
        )

    private fun givenCompleteDatabaseRows() {
        every { secureCredentialStore.consumeLostSession() } returns false
        coEvery { serverDao.getServer(SERVER_ID) } returns
            ServerEntity(id = SERVER_ID, name = SERVER_NAME, version = SERVER_VERSION)
        coEvery { serverDao.getAddresses(SERVER_ID) } returns
            listOf(ServerAddressEntity(id = 1, serverId = SERVER_ID, address = SERVER_ADDRESS))
        coEvery { userDao.getUser(USER_ID) } returns
            UserEntity(id = USER_ID, serverId = SERVER_ID, name = USER_NAME, primaryImageTag = null)
    }

    @Test
    @DisplayName("session state starts Unknown so the splash screen can wait for the restore")
    fun startsUnknown() =
        runTest {
            repository().sessionState.value shouldBe SessionState.Unknown
        }

    @Test
    @DisplayName("a stored session with matching rows restores as LoggedIn, without any network call")
    fun restoresStoredSession() =
        runTest {
            val repository = repository()
            coEvery { secureCredentialStore.read() } returns storedSession
            givenCompleteDatabaseRows()

            repository.sessionState.test {
                awaitItem() shouldBe SessionState.Unknown

                repository.restoreSession()

                awaitItem() shouldBe
                    SessionState.LoggedIn(
                        serverId = SERVER_ID,
                        userId = USER_ID,
                        userName = USER_NAME,
                        serverName = SERVER_NAME,
                        serverVersion = SERVER_VERSION,
                    )
                cancelAndIgnoreRemainingEvents()
            }

            coVerify(exactly = 1) { apiClientProvider.useSession(SERVER_ADDRESS, ACCESS_TOKEN, IDENTITY) }
            coVerify(exactly = 0) { secureCredentialStore.clear() }
        }

    @Test
    @DisplayName("an empty credential store restores as LoggedOut and touches nothing")
    fun restoreWithoutStoredSession() =
        runTest {
            val repository = repository()
            coEvery { secureCredentialStore.read() } returns null

            repository.restoreSession()

            repository.sessionState.value shouldBe SessionState.LoggedOut
            coVerify(exactly = 0) { serverDao.getServer(any()) }
            coVerify(exactly = 0) { apiClientProvider.useSession(any(), any(), any()) }
        }

    @Test
    @DisplayName("a stored token whose database rows are gone is discarded")
    fun restoreWithMissingDatabaseRows() =
        runTest {
            val repository = repository()
            coEvery { secureCredentialStore.read() } returns storedSession
            coEvery { serverDao.getServer(SERVER_ID) } returns null
            coEvery { serverDao.getAddresses(SERVER_ID) } returns emptyList()
            coEvery { userDao.getUser(USER_ID) } returns null

            repository.restoreSession()

            coVerify(exactly = 1) { secureCredentialStore.clear() }
            coVerify(exactly = 0) { apiClientProvider.useSession(any(), any(), any()) }
            repository.sessionState.value shouldBe SessionState.LoggedOut
        }

    @Test
    @DisplayName("a stored session with a user row but no address is discarded")
    fun restoreWithMissingAddress() =
        runTest {
            val repository = repository()
            coEvery { secureCredentialStore.read() } returns storedSession
            coEvery { serverDao.getServer(SERVER_ID) } returns
                ServerEntity(id = SERVER_ID, name = SERVER_NAME, version = SERVER_VERSION)
            coEvery { serverDao.getAddresses(SERVER_ID) } returns emptyList()
            coEvery { userDao.getUser(USER_ID) } returns
                UserEntity(id = USER_ID, serverId = SERVER_ID, name = USER_NAME, primaryImageTag = null)

            repository.restoreSession()

            coVerify(exactly = 1) { secureCredentialStore.clear() }
            repository.sessionState.value shouldBe SessionState.LoggedOut
        }

    @Test
    @DisplayName("a first run is not reported as a session the user lost")
    fun firstRunIsNotALoss() =
        runTest {
            val repository = repository()
            coEvery { secureCredentialStore.read() } returns null

            repository.restoreSession()

            repository.consumeInvoluntarySignOut() shouldBe false
        }

    @Test
    @DisplayName("a credential store that had to wipe itself is reported as an involuntary sign-out")
    fun wipedStoreIsAnInvoluntarySignOut() =
        runTest {
            val repository = repository()
            // The store answers `null` after recreating an undecryptable file, exactly as a first run does —
            // so it says separately that it destroyed something.
            coEvery { secureCredentialStore.read() } returns null
            every { secureCredentialStore.consumeLostSession() } returns true

            repository.restoreSession()

            repository.sessionState.value shouldBe SessionState.LoggedOut
            repository.consumeInvoluntarySignOut() shouldBe true
        }

    @Test
    @DisplayName("a transient storage failure signs this run out and says so")
    fun transientFailureIsAnInvoluntarySignOut() =
        runTest {
            val repository = repository()
            coEvery { secureCredentialStore.read() } throws IOException("volume busy")

            repository.restoreSession()

            repository.sessionState.value shouldBe SessionState.LoggedOut
            repository.consumeInvoluntarySignOut() shouldBe true
            // The stored session is *not* the casualty of a busy disk.
            coVerify(exactly = 0) { secureCredentialStore.clear() }
        }

    @Test
    @DisplayName("a stored token whose rows are gone is reported as an involuntary sign-out")
    fun missingRowsAreAnInvoluntarySignOut() =
        runTest {
            val repository = repository()
            coEvery { secureCredentialStore.read() } returns storedSession
            coEvery { serverDao.getServer(SERVER_ID) } returns null

            repository.restoreSession()

            repository.consumeInvoluntarySignOut() shouldBe true
        }

    @Test
    @DisplayName("the involuntary-sign-out flag is one-shot")
    fun involuntarySignOutIsConsumed() =
        runTest {
            val repository = repository()
            coEvery { secureCredentialStore.read() } throws IOException("volume busy")

            repository.restoreSession()

            repository.consumeInvoluntarySignOut() shouldBe true
            // A rotation must not make the auth screen accuse the store a second time.
            repository.consumeInvoluntarySignOut() shouldBe false
        }

    @Test
    @DisplayName("signing out is not an involuntary sign-out")
    fun signOutIsVoluntary() =
        runTest {
            val repository = repository()
            repository.signOut()

            repository.consumeInvoluntarySignOut() shouldBe false
        }

    @Test
    @DisplayName("signing out clears the credential store and the API client")
    fun signOutClearsEverything() =
        runTest {
            val repository = repository()
            repository.signOut()

            coVerify(exactly = 1) { apiFacade.reportSessionEnded() }
            coVerify(exactly = 1) { secureCredentialStore.clear() }
            coVerify(exactly = 1) { apiClientProvider.clearSession() }
            repository.sessionState.value shouldBe SessionState.LoggedOut
        }

    @Test
    @DisplayName("signing out clears the home layout cache, so the next user cannot see the last one's (audit ARCH-12)")
    fun signOutClearsTheHomeLayoutCache() =
        runTest {
            val repository = repository()
            repository.signOut()

            verify(exactly = 1) { homeLayoutStore.clear() }
        }

    @Test
    @DisplayName("signing out still completes when the server cannot be told about it")
    fun signOutSurvivesServerFailure() =
        runTest {
            val repository = repository()
            coEvery { apiFacade.reportSessionEnded() } throws IOException("offline")

            repository.signOut()

            coVerify(exactly = 1) { secureCredentialStore.clear() }
            coVerify(exactly = 1) { apiClientProvider.clearSession() }
            repository.sessionState.value shouldBe SessionState.LoggedOut
        }

    /** Signs in for real first, because the cleanup is keyed on the session that is still current. */
    private suspend fun SessionRepository.signInThenOut() {
        coEvery { secureCredentialStore.read() } returns storedSession
        givenCompleteDatabaseRows()
        restoreSession()
        signOut()
    }

    @Test
    @DisplayName("signing out drops this user's synced user-data rows")
    fun signOutDropsSyncedUserData() =
        runTest {
            repository().signInThenOut()

            coVerify(exactly = 1) { userDataDao.deleteSynced(USER_ID) }
        }

    @Test
    @DisplayName("signing out keeps the rows the server has never accepted, so they can still be pushed")
    fun signOutKeepsPendingUserData() =
        runTest {
            repository().signInThenOut()

            // `deleteSynced` is the whole guarantee: a `toBeSynced` row is the only copy of a change made
            // offline. Nothing may delete the table wholesale.
            coVerify(exactly = 0) { userDataDao.getPendingSync(any(), any()) }
            coVerify(exactly = 1) { userDataDao.deleteSynced(any()) }
        }

    @Test
    @DisplayName("signing out wipes the browse cache, so the next account cannot read it")
    fun signOutWipesTheBrowseCache() =
        runTest {
            repository().signInThenOut()

            // The `items` table is keyed by item and server, not by user: on a shared tablet the previous
            // account's cached browsing would otherwise serve the next one's offline read path.
            coVerify(exactly = 1) { itemDao.deleteBrowseCache(SERVER_ID, ItemSource.BROWSE_CACHE) }
        }

    @Test
    @DisplayName("signing out of one server leaves every other server's cached browsing alone")
    fun signOutIsScopedToTheOutgoingServer() =
        runTest {
            repository().signInThenOut()

            // The device-wide wipe is for a sign-out with no session only; with one, another server's rows
            // belong to an account that may be switched back to offline.
            coVerify(exactly = 0) { itemDao.deleteAllBrowseCache(any()) }
            coVerify(exactly = 0) { itemDao.deleteBrowseCache(neq(SERVER_ID), any()) }
        }

    @Test
    @DisplayName("a restore attributes the pre-existing rows before anything sees LoggedIn")
    fun restoreClaimsLegacyRowsBeforePublishing() =
        runTest {
            val repository = repository()
            coEvery { secureCredentialStore.read() } returns storedSession
            givenCompleteDatabaseRows()
            var stateDuringClaim: SessionState? = null
            coEvery { serverScopeDao.claimLegacyRows(SERVER_ID, USER_ID) } coAnswers {
                stateDuringClaim = repository.sessionState.value
            }

            repository.restoreSession()

            // Published first, a reader would scope its query to an identity that owns nothing yet.
            stateDuringClaim shouldBe SessionState.Unknown
            coVerify(exactly = 1) { serverScopeDao.claimLegacyRows(SERVER_ID, USER_ID) }
        }

    @Test
    @DisplayName("rows that cannot be attributed right now do not cost the user their session")
    fun restoreSurvivesAClaimFailure() =
        runTest {
            val repository = repository()
            coEvery { secureCredentialStore.read() } returns storedSession
            givenCompleteDatabaseRows()
            coEvery { serverScopeDao.claimLegacyRows(any(), any()) } throws IOException("volume busy")

            repository.restoreSession()

            (repository.sessionState.value is SessionState.LoggedIn) shouldBe true
            coVerify(exactly = 0) { secureCredentialStore.clear() }
        }

    @Test
    @DisplayName("signing out never touches a downloaded item's row")
    fun signOutKeepsDownloads() =
        runTest {
            repository().signInThenOut()

            // Deleting one would orphan the files on disk; removing downloads is a separate explicit choice.
            coVerify(exactly = 0) { itemDao.deleteDownloadsNotIn(any(), any(), any()) }
            coVerify(exactly = 0) { itemDao.deleteBrowseCache(any(), ItemSource.DOWNLOAD) }
            coVerify(exactly = 0) { itemDao.deleteAllBrowseCache(ItemSource.DOWNLOAD) }
        }

    @Test
    @DisplayName("the local data is gone before anything sees the LoggedOut state")
    fun cleanupHappensBeforeLoggedOut() =
        runTest {
            val repository = repository()
            var stateDuringCleanup: SessionState? = null
            coEvery { itemDao.deleteBrowseCache(any(), any()) } coAnswers {
                stateDuringCleanup = repository.sessionState.value
                0
            }

            repository.signInThenOut()

            // Still LoggedIn while it runs — which supplies the user id, and stops an observer of the
            // transition from reading a half-cleared database.
            (stateDuringCleanup is SessionState.LoggedIn) shouldBe true
            repository.sessionState.value shouldBe SessionState.LoggedOut
        }

    @Test
    @DisplayName("a database that cannot be cleared still signs the user out")
    fun signOutSurvivesCleanupFailure() =
        runTest {
            val repository = repository()
            coEvery { itemDao.deleteBrowseCache(any(), any()) } throws IOException("volume busy")

            repository.signInThenOut()

            coVerify(exactly = 1) { apiClientProvider.clearSession() }
            repository.sessionState.value shouldBe SessionState.LoggedOut
        }

    @Test
    @DisplayName("signing out with no session still wipes the shared browse cache")
    fun signOutWithoutSessionStillWipesTheCache() =
        runTest {
            // No user id to scope `user_data` by, but the item cache is not user-scoped and must still go.
            repository().signOut()

            coVerify(exactly = 1) { itemDao.deleteAllBrowseCache(ItemSource.BROWSE_CACHE) }
            coVerify(exactly = 0) { userDataDao.deleteSynced(any()) }
        }

    @Test
    @DisplayName("sign-out hooks run before the server revokes the token, so their requests can still authenticate")
    fun signOutHooksRunBeforeRevocation() =
        runTest {
            val repository = repository()
            val hook = mockk<SignOutHook>()
            coEvery { hook.onSignOut() } returns Unit
            signOutHooks += hook

            repository.signOut()

            coVerifyOrder {
                hook.onSignOut()
                apiFacade.reportSessionEnded()
            }
        }

    @Test
    @DisplayName("a failing sign-out hook never blocks the sign-out itself")
    fun signOutSurvivesHookFailure() =
        runTest {
            val repository = repository()
            val hook = SignOutHook { throw IOException("group leave failed") }
            signOutHooks += hook

            repository.signOut()

            coVerify(exactly = 1) { apiFacade.reportSessionEnded() }
            coVerify(exactly = 1) { secureCredentialStore.clear() }
            repository.sessionState.value shouldBe SessionState.LoggedOut
        }

    @Test
    @DisplayName("a caller that goes away mid-goodbye does not take the sign-out with it")
    fun signOutSurvivesCallerCancellation() =
        runTest {
            val repository = repository()
            val goodbyeStarted = CompletableDeferred<Unit>()
            val serverAnswers = CompletableDeferred<Unit>()
            coEvery { apiFacade.reportSessionEnded() } coAnswers {
                goodbyeStarted.complete(Unit)
                serverAnswers.await()
            }

            val caller = launch { repository.signOut() }
            goodbyeStarted.await()
            caller.cancel()
            serverAnswers.complete(Unit)
            advanceUntilIdle()

            // Cancelling the *caller* must not cancel the teardown between revoking the token and clearing
            // the credentials — that would leave the user signed in against a dead session.
            coVerify(exactly = 1) { secureCredentialStore.clear() }
            coVerify(exactly = 1) { apiClientProvider.clearSession() }
            repository.sessionState.value shouldBe SessionState.LoggedOut
        }

    @Test
    @DisplayName("a server that never answers costs the sign-out the goodbye timeout, not the session")
    fun signOutGivesUpOnAnUnreachableServer() =
        runTest {
            val repository = repository()
            // An unreachable host: the request neither answers nor fails, it just hangs.
            coEvery { apiFacade.reportSessionEnded() } coAnswers { awaitCancellation() }

            val startedAt = currentTime
            repository.signOut()

            currentTime - startedAt shouldBe SessionRepository.SERVER_GOODBYE_TIMEOUT.inWholeMilliseconds
            coVerify(exactly = 1) { secureCredentialStore.clear() }
            coVerify(exactly = 1) { apiClientProvider.clearSession() }
            repository.sessionState.value shouldBe SessionState.LoggedOut
        }

    @Test
    @DisplayName("a sign-out hook that hangs is cut short rather than allowed to strand the user")
    fun signOutGivesUpOnAHangingHook() =
        runTest {
            val repository = repository()
            signOutHooks += SignOutHook { awaitCancellation() }

            repository.signOut()

            currentTime shouldBe SessionRepository.SERVER_GOODBYE_TIMEOUT.inWholeMilliseconds
            coVerify(exactly = 1) { secureCredentialStore.clear() }
            repository.sessionState.value shouldBe SessionState.LoggedOut
        }

    // ---- switching accounts -------------------------------------------------------------------

    private val otherStored =
        StoredSession(serverId = OTHER_SERVER_ID, userId = OTHER_USER_ID, accessToken = "other-token")

    private fun givenOtherAccountRows() {
        coEvery { secureCredentialStore.readAccount(OTHER_SERVER_ID, OTHER_USER_ID) } returns otherStored
        coEvery { serverDao.getServer(OTHER_SERVER_ID) } returns
            ServerEntity(id = OTHER_SERVER_ID, name = "test-server-2", version = SERVER_VERSION)
        coEvery { serverDao.getAddresses(OTHER_SERVER_ID) } returns
            listOf(ServerAddressEntity(id = 2, serverId = OTHER_SERVER_ID, address = OTHER_ADDRESS))
        coEvery { userDao.getUser(OTHER_USER_ID) } returns
            UserEntity(id = OTHER_USER_ID, serverId = OTHER_SERVER_ID, name = "Alex", primaryImageTag = null)
        coEvery { apiFacade.getCurrentUserWith(OTHER_ADDRESS, "other-token") } returns
            mockk<UserDto> { every { id } returns OTHER_USER_ID }
    }

    private suspend fun TestScope.signedIn(): SessionRepository {
        val repository = repository()
        coEvery { secureCredentialStore.read() } returns storedSession
        givenCompleteDatabaseRows()
        repository.restoreSession()
        advanceUntilIdle()
        return repository
    }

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
            coVerify { itemDao.deleteBrowseCache(SERVER_ID, ItemSource.BROWSE_CACHE) }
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

    private companion object {
        val FIXED_CLOCK: Clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)
        val OTHER_SERVER_ID: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000b2")
        val OTHER_USER_ID: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000c3")
        const val OTHER_ADDRESS = "http://192.168.1.10:8097"
    }
}
