package dev.jellyboost.core.network

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.database.TransactionRunner
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.dao.ServerDao
import dev.jellyboost.core.database.dao.UserDao
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.database.entities.ServerAddressEntity
import dev.jellyboost.core.database.entities.ServerEntity
import dev.jellyboost.core.database.entities.UserEntity
import dev.jellyboost.core.datastore.SavedAccountKey
import dev.jellyboost.core.datastore.SecureCredentialStore
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class SavedAccountsRepositoryTest {
    private val serverDao = mockk<ServerDao>(relaxed = true)
    private val userDao = mockk<UserDao>(relaxed = true)
    private val userDataDao = mockk<UserDataDao>(relaxed = true)
    private val itemDao = mockk<ItemDao>(relaxed = true)
    private val downloadDao = mockk<DownloadDao>(relaxed = true)
    private val store = mockk<SecureCredentialStore>(relaxed = true)
    private val holder = SessionStateHolder()
    private val transactions =
        object : TransactionRunner {
            var opened = 0

            override suspend fun <T> inTransaction(block: suspend () -> T): T {
                opened++
                return block()
            }
        }

    private val repository =
        SavedAccountsRepository(
            serverDao = serverDao,
            userDao = userDao,
            userDataDao = userDataDao,
            itemDao = itemDao,
            downloadDao = downloadDao,
            secureCredentialStore = store,
            sessionStateHolder = holder,
            transactionRunner = transactions,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    // ---- assemble ------------------------------------------------------------------------------

    @Test
    fun `the active server comes first, then the most recently used, and serverless rows are dropped`() {
        val servers =
            listOf(
                ServerEntity(id = HOME, name = "Home", version = null),
                ServerEntity(id = CABIN, name = "Cabin", version = null),
                ServerEntity(id = KEPT_FOR_DOWNLOADS, name = "Old", version = null),
            )
        val users =
            listOf(
                user(SAM, HOME, "Sam", used = 10),
                user(ALEX, CABIN, "Alex", used = 50),
                user(JO, HOME, "Jo", used = 40),
            )

        val saved =
            assemble(
                servers = servers,
                addresses = listOf(ServerAddressEntity(id = 1, serverId = HOME, address = "http://192.168.1.10:8096")),
                users = users,
                tokens = setOf(SavedAccountKey(HOME, SAM), SavedAccountKey(CABIN, ALEX)),
                active = SessionIdentity(HOME, SAM),
            )

        saved.map { it.name } shouldBe listOf("Home", "Cabin")
        saved.first().accounts.map { it.name } shouldBe listOf("Sam", "Jo")
        saved.first().accounts.map { it.canSwitchDirectly } shouldBe listOf(true, false)
        saved.first().address shouldBe "http://192.168.1.10:8096"
        saved[1].address shouldBe null
    }

    @Test
    fun `signed out, servers order by last use alone`() {
        val saved =
            assemble(
                servers =
                    listOf(
                        ServerEntity(id = HOME, name = "Home", version = null),
                        ServerEntity(id = CABIN, name = "Cabin", version = null),
                    ),
                addresses = emptyList(),
                users = listOf(user(SAM, HOME, "Sam", used = 10), user(ALEX, CABIN, "Alex", used = 50)),
                tokens = emptySet(),
                active = null,
            )

        saved.map { it.name } shouldBe listOf("Cabin", "Home")
        saved.flatMap { it.accounts }.none { it.isActive } shouldBe true
    }

    // ---- forgetting ----------------------------------------------------------------------------

    @Test
    fun `the active account cannot be forgotten`() =
        runTest {
            signIn(HOME, SAM)

            repository.forgetAccount(HOME, SAM).shouldBeInstanceOf<AppResult.Failure>()

            coVerify(exactly = 0) { store.forget(any(), any()) }
        }

    @Test
    fun `forgetting an account drops its token and synced state but keeps its pending changes`() =
        runTest {
            signIn(HOME, SAM)
            coEvery { userDao.getUsersForServer(CABIN) } returns emptyList()
            coEvery { downloadDao.itemIds(CABIN) } returns emptyList()

            repository.forgetAccount(CABIN, ALEX) shouldBe AppResult.Success(Unit)

            coVerify { store.forget(CABIN, ALEX) }
            coVerify { userDataDao.deleteSynced(ALEX) }
            coVerify { userDao.deleteUser(ALEX) }
            coVerify { serverDao.deleteServer(CABIN) }
            transactions.opened shouldBe 1
        }

    @Test
    fun `the active server cannot be forgotten`() =
        runTest {
            signIn(HOME, SAM)

            repository.forgetServer(HOME).shouldBeInstanceOf<AppResult.Failure>()

            coVerify(exactly = 0) { store.forgetServer(any()) }
        }

    @Test
    fun `a forgotten server keeps its row while its downloads remain, so they can still be named`() =
        runTest {
            signIn(HOME, SAM)
            coEvery { userDao.getUsersForServer(CABIN) } returns listOf(user(ALEX, CABIN, "Alex", used = 1))
            coEvery { downloadDao.itemIds(CABIN) } returns listOf(UUID.randomUUID())

            repository.forgetServer(CABIN) shouldBe AppResult.Success(Unit)

            coVerify { store.forgetServer(CABIN) }
            coVerify { userDataDao.deleteSynced(ALEX) }
            coVerify { itemDao.deleteBrowseCache(CABIN, ItemSource.BROWSE_CACHE) }
            coVerify { userDao.deleteUsersOf(CABIN) }
            coVerify(exactly = 0) { serverDao.deleteServer(any()) }
        }

    @Test
    fun `forgetting bumps the credentials version so the lists re-read the held tokens`() =
        runTest {
            val before = holder.credentialsVersion.value
            coEvery { userDao.getUsersForServer(any()) } returns emptyList()

            repository.forgetAccount(CABIN, ALEX)

            (holder.credentialsVersion.value > before) shouldBe true
        }

    @Test
    fun `no account rows means no saved servers`() {
        assemble(
            servers = listOf(ServerEntity(id = HOME, name = "Home", version = null)),
            addresses = emptyList(),
            users = emptyList(),
            tokens = emptySet(),
            active = null,
        ).shouldBeEmpty()
    }

    private fun signIn(
        serverId: UUID,
        userId: UUID,
    ) {
        holder.update(
            SessionState.LoggedIn(
                serverId = serverId,
                userId = userId,
                userName = "Sam",
                serverName = "test-server",
                serverVersion = null,
            ),
        )
    }

    private fun user(
        id: UUID,
        serverId: UUID,
        name: String,
        used: Long,
    ) = UserEntity(
        id = id,
        serverId = serverId,
        name = name,
        primaryImageTag = null,
        lastUsedAt = Instant.ofEpochSecond(used),
    )

    private companion object {
        val HOME: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000a")
        val CABIN: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000b")
        val KEPT_FOR_DOWNLOADS: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000c")
        val SAM: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val ALEX: UUID = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val JO: UUID = UUID.fromString("00000000-0000-0000-0000-000000000003")
    }
}
