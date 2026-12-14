package dev.jellyboost.data.userdata

import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.dao.LibraryViewDao
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.session.SessionGate
import dev.jellyboost.data.cache.BrowseCacheWriter
import dev.jellyboost.data.cache.CacheFixtures
import io.kotest.matchers.shouldBe
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.Response
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.api.operations.ItemsApi
import org.jellyfin.sdk.api.operations.PlayStateApi
import org.jellyfin.sdk.api.operations.UserLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * The bug needs both halves to bite, so both run against one shared `user_data` store: an item
 * marked played in-app and later unmarked from jellyfin-web was re-marked played on the server,
 * because `setPosition`'s push carried a *full* state built from a row no read had refreshed. The push now goes
 * through the one sender, which is part of the shared store too.
 *
 * The rule: **a server read is authoritative unless a local write is still waiting to be pushed.**
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StaleUserDataRegressionTest {
    private val itemDao = mockk<ItemDao>()
    private val libraryViewDao = mockk<LibraryViewDao>()
    private val userDataDao = mockk<UserDataDao>()
    private val sessionRepository = mockk<SessionRepository>()
    private val sessionGate = mockk<SessionGate>()
    private val apiClient = mockk<ApiClient>()
    private val itemsApi = mockk<ItemsApi>()
    private val userLibraryApi = mockk<UserLibraryApi>()
    private val playStateApi = mockk<PlayStateApi>()
    private val syncScheduler = mockk<UserDataSyncScheduler>(relaxUnitFun = true)
    private val connectionState = mockk<ConnectionStateProvider>()
    private val clock = Clock.fixed(NOW, ZoneOffset.UTC)

    /** In memory: both halves of the fix read and write the same rows. Keyed like the table. */
    private val stored = mutableMapOf<Pair<UUID, UUID>, UserDataEntity>()

    private val pushed = slot<UpdateUserItemDataDto>()

    @BeforeEach
    fun setUp() {
        mockkStatic("org.jellyfin.sdk.api.client.extensions.ApiClientExtensionsKt")
        every { apiClient.itemsApi } returns itemsApi
        every { apiClient.userLibraryApi } returns userLibraryApi
        every { apiClient.playStateApi } returns playStateApi
        coEvery { itemsApi.updateItemUserData(any(), any(), capture(pushed)) } returns userDataResponse()
        coEvery { userLibraryApi.markFavoriteItem(any(), any()) } returns userDataResponse()
        coEvery { playStateApi.markUnplayedItem(any(), any()) } returns userDataResponse()
        // What the server says when the sender asks: unplayed, no favourite, never played.
        coEvery { userLibraryApi.getItem(ITEM_ID, USER_ID) } returns
            Response(content = movieWithUserData(played = false), status = 200, headers = emptyMap())

        every { sessionRepository.sessionState } returns
            MutableStateFlow(
                SessionState.LoggedIn(
                    serverId = SERVER_ID,
                    userId = USER_ID,
                    userName = "casey",
                    serverName = "home",
                    serverVersion = "10.11.0",
                ),
            )

        every { sessionGate.currentIdentity() } returns IDENTITY

        // The regression is about what a push carries, so the repository is exercised online.
        every { connectionState.state } returns MutableStateFlow(ConnectionState.ONLINE)

        coEvery { itemDao.getCacheKeys(SERVER_ID, any()) } returns emptyList()
        coEvery { itemDao.upsert(any()) } just Runs
        coEvery { libraryViewDao.upsert(any()) } just Runs

        coEvery { userDataDao.getUserData(any(), any()) } answers { stored[firstArg<UUID>() to secondArg<UUID>()] }
        coEvery { userDataDao.getPendingSync(SERVER_ID, USER_ID) } answers {
            stored.values.filter { it.toBeSynced }.sortedBy(UserDataEntity::updatedAt)
        }
        coEvery { userDataDao.upsert(any<UserDataEntity>()) } answers {
            firstArg<UserDataEntity>().let { stored[it.itemId to it.userId] = it }
        }
        coEvery { userDataDao.upsertAll(any()) } answers {
            firstArg<List<UserDataEntity>>().forEach { stored[it.itemId to it.userId] = it }
        }
        coEvery { userDataDao.getPendingSyncIds(any(), any()) } answers {
            firstArg<List<UUID>>().filter { stored[it to secondArg<UUID>()]?.toBeSynced == true }
        }
        settlesByStamp()
        coEvery { userDataDao.clearPendingSync(any(), any(), any()) } answers {
            val row = stored[firstArg<UUID>() to secondArg<UUID>()]
            if (row != null && !row.updatedAt.isAfter(thirdArg())) {
                stored[row.itemId to row.userId] = row.copy(toBeSynced = false)
                1
            } else {
                0
            }
        }
    }

    /** `UserDataSql.SETTLE_SENT` over [stored]. */
    private fun settlesByStamp() {
        coEvery {
            userDataDao.settleSent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            val row = stored[firstArg<UUID>() to secondArg<UUID>()]
            if (row != null) {
                stored[row.itemId to row.userId] =
                    row.settledAs(
                        owed = arg(2),
                        taken = arg(3),
                        read = Stamps(arg(4), arg(5), arg(6)),
                        server = ServerUserData(arg(7), arg(8), arg(9), arg(10)),
                        takeLastPlayed = arg(11),
                    )
                1
            } else {
                0
            }
        }
    }

    @AfterEach
    fun tearDown() = unmockkAll()

    @Test
    fun `a server read corrects a stale row, so the next position write stops resurrecting it`() =
        runTest {
            stored[ITEM_ID to USER_ID] = row(played = true, toBeSynced = false)

            // Unmarked in jellyfin-web; the next read in the app says so.
            writer(this).writeItems(IDENTITY, listOf(movieWithUserData(played = false)))

            stored.getValue(ITEM_ID to USER_ID).played shouldBe false

            repository(this).setPosition(ITEM_ID.toString(), positionTicks = 50_000_000L)

            pushed.captured.played shouldBe false
            pushed.captured.playbackPositionTicks shouldBe 50_000_000L
        }

    @Test
    fun `a favourite the server has not accepted yet survives a read and is still pushed`() =
        runTest {
            // A local favourite write that never reached the server.
            stored[ITEM_ID to USER_ID] = row(isFavorite = true, toBeSynced = true)

            // A read whose response predates it must not roll it back.
            writer(this).writeItems(IDENTITY, listOf(movieWithUserData(played = false, isFavorite = false)))

            stored.getValue(ITEM_ID to USER_ID).isFavorite shouldBe true
            stored.getValue(ITEM_ID to USER_ID).toBeSynced shouldBe true

            repository(this).setPosition(ITEM_ID.toString(), positionTicks = 50_000_000L)

            pushed.captured.isFavorite shouldBe true
            stored.getValue(ITEM_ID to USER_ID).toBeSynced shouldBe false
        }

    // ---- collaborators --------------------------------------------------------------------------

    private fun writer(scope: TestScope) =
        BrowseCacheWriter(
            itemDao = itemDao,
            libraryViewDao = libraryViewDao,
            userDataDao = userDataDao,
            sessionGate = sessionGate,
            mapper = CacheFixtures.mapper,
            maintenance = CacheFixtures.maintenance(scope, itemDao, clock),
            clock = clock,
            transactionRunner = CacheFixtures.directTransactionRunner,
            scope = scope,
        )

    private fun repository(scope: TestScope): UserDataRepositoryImpl {
        val eventBus = UserDataEventBus()
        return UserDataRepositoryImpl(
            userDataDao = userDataDao,
            sessionRepository = sessionRepository,
            eventBus = eventBus,
            transactionRunner = CacheFixtures.directTransactionRunner,
            downloadOwners = mockk(),
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(scope.testScheduler),
            sender =
                UserDataSyncer(
                    userDataDao = userDataDao,
                    apiClient = apiClient,
                    sessionGate = sessionGate,
                    sessionRepository = sessionRepository,
                    eventBus = eventBus,
                    clock = clock,
                    ioDispatcher = UnconfinedTestDispatcher(scope.testScheduler),
                    connectionState = connectionState,
                    scheduler = syncScheduler,
                    scope = scope.backgroundScope,
                ),
        )
    }

    private fun row(
        played: Boolean = false,
        isFavorite: Boolean = false,
        toBeSynced: Boolean,
    ) = UserDataEntity(
        itemId = ITEM_ID,
        userId = USER_ID,
        serverId = SERVER_ID,
        played = played,
        isFavorite = isFavorite,
        toBeSynced = toBeSynced,
        updatedAt = NOW.minusSeconds(86_400),
    )

    private fun movieWithUserData(
        played: Boolean,
        isFavorite: Boolean = false,
    ): BaseItemDto =
        BaseItemDto(
            id = ITEM_ID,
            type = BaseItemKind.MOVIE,
            name = "Citizen Vigilante",
            userData =
                UserItemDataDto(
                    playbackPositionTicks = 0L,
                    playCount = 0,
                    isFavorite = isFavorite,
                    played = played,
                    key = ITEM_ID.toString(),
                    itemId = ITEM_ID,
                ),
        )

    private fun userDataResponse() =
        Response(
            content =
                UserItemDataDto(
                    playbackPositionTicks = 0L,
                    playCount = 0,
                    isFavorite = false,
                    played = false,
                    key = ITEM_ID.toString(),
                    itemId = ITEM_ID,
                ),
            status = 200,
            headers = emptyMap(),
        )

    private companion object {
        val NOW: Instant = Instant.parse("2026-07-28T10:00:00Z")
        val USER_ID: UUID = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val SERVER_ID: UUID = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val IDENTITY = SessionIdentity(serverId = SERVER_ID, userId = USER_ID)
        val ITEM_ID: UUID = UUID.fromString("22222222-2222-2222-2222-222222222222")
    }
}
