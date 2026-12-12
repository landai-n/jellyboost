package dev.jellyboost.core.network

import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.dao.ServerDao
import dev.jellyboost.core.database.dao.ServerScopeDao
import dev.jellyboost.core.database.dao.UserDao
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.ServerAddressEntity
import dev.jellyboost.core.database.entities.ServerEntity
import dev.jellyboost.core.database.entities.UserEntity
import dev.jellyboost.core.datastore.HomeLayoutStore
import dev.jellyboost.core.datastore.SecureCredentialStore
import dev.jellyboost.core.datastore.StoredSession
import dev.jellyboost.core.network.TestFixtures.ACCESS_TOKEN
import dev.jellyboost.core.network.TestFixtures.SERVER_ADDRESS
import dev.jellyboost.core.network.TestFixtures.SERVER_ID
import dev.jellyboost.core.network.TestFixtures.SERVER_NAME
import dev.jellyboost.core.network.TestFixtures.SERVER_VERSION
import dev.jellyboost.core.network.TestFixtures.USER_ID
import dev.jellyboost.core.network.TestFixtures.USER_NAME
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.jellyfin.sdk.model.api.UserDto
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** The doubles and fixtures every `SessionRepository` test class builds its repository from. */
internal abstract class SessionRepositoryFixtures {
    protected val apiFacade = mockk<JellyfinApiFacade>(relaxed = true)
    protected val apiClientProvider = mockk<ApiClientProvider>(relaxed = true)
    protected val serverDao = mockk<ServerDao>(relaxed = true)
    protected val userDao = mockk<UserDao>(relaxed = true)
    protected val userDataDao = mockk<UserDataDao>(relaxed = true)
    protected val itemDao = mockk<ItemDao>(relaxed = true)
    protected val secureCredentialStore = mockk<SecureCredentialStore>(relaxed = true)
    protected val homeLayoutStore = mockk<HomeLayoutStore>(relaxed = true)
    protected val serverScopeDao = mockk<ServerScopeDao>(relaxed = true)
    protected val sessionStateHolder = SessionStateHolder()
    protected val signOutHooks = linkedSetOf<SignOutHook>()

    protected val storedSession =
        StoredSession(serverId = SERVER_ID, userId = USER_ID, accessToken = ACCESS_TOKEN)

    /**
     * A plain [SupervisorJob] on the test scheduler stands in for `@ApplicationScope`. Deliberately *not*
     * `runTest`'s `backgroundScope`: work launched there is invisible to [advanceUntilIdle], and a sign-out
     * that outlives its caller is precisely what these tests step through.
     */
    protected fun TestScope.repository() =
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

    protected fun givenCompleteDatabaseRows() {
        every { secureCredentialStore.consumeLostSession() } returns false
        coEvery { serverDao.getServer(SERVER_ID) } returns
            ServerEntity(id = SERVER_ID, name = SERVER_NAME, version = SERVER_VERSION)
        coEvery { serverDao.getAddresses(SERVER_ID) } returns
            listOf(ServerAddressEntity(id = 1, serverId = SERVER_ID, address = SERVER_ADDRESS))
        coEvery { userDao.getUser(USER_ID) } returns
            UserEntity(id = USER_ID, serverId = SERVER_ID, name = USER_NAME, primaryImageTag = null)
    }

    protected val otherStored =
        StoredSession(serverId = OTHER_SERVER_ID, userId = OTHER_USER_ID, accessToken = "other-token")

    protected fun givenOtherAccountRows() {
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

    protected suspend fun TestScope.signedIn(): SessionRepository {
        val repository = repository()
        coEvery { secureCredentialStore.read() } returns storedSession
        givenCompleteDatabaseRows()
        repository.restoreSession()
        advanceUntilIdle()
        return repository
    }

    protected companion object {
        val FIXED_CLOCK: Clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)
        val OTHER_SERVER_ID: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000b2")
        val OTHER_USER_ID: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000c3")
        const val OTHER_ADDRESS = "http://192.168.1.10:8097"
    }
}
