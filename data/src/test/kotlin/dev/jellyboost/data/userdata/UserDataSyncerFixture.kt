package dev.jellyboost.data.userdata

import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.session.SessionGate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.Response
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.api.client.extensions.userApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.api.operations.ItemsApi
import org.jellyfin.sdk.api.operations.PlayStateApi
import org.jellyfin.sdk.api.operations.UserApi
import org.jellyfin.sdk.api.operations.UserLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UserDto
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID

/**
 * What [UserDataSyncerTest] and [UserDataSyncerFieldsTest] share: a mocked DAO whose reads see its own writes
 * ([stored]), a mocked SDK, one signed-in identity online, a fixed clock, and a non-UTC default zone, since the
 * SDK's `LocalDateTime` fields serialise through `ZoneId.systemDefault()` and a comparison treating them as UTC
 * is silently wrong by the device's offset.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class UserDataSyncerFixture {
    protected val userDataDao = mockk<UserDataDao>()
    protected val apiClient = mockk<ApiClient>()
    protected val playStateApi = mockk<PlayStateApi>()
    protected val userLibraryApi = mockk<UserLibraryApi>()
    protected val itemsApi = mockk<ItemsApi>()
    protected val userApi = mockk<UserApi>()
    protected val eventBus = UserDataEventBus()
    protected val sessionGate = mockk<SessionGate>()
    protected val scheduler = mockk<UserDataSyncScheduler>(relaxUnitFun = true)
    private val connectionState =
        mockk<ConnectionStateProvider> { every { state } returns MutableStateFlow(ConnectionState.ONLINE) }

    /** `user_data` as the mocked statements leave it, keyed by item and user. */
    protected val stored = mutableMapOf<Pair<UUID, UUID>, UserDataEntity>()

    protected val userId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    protected val serverId = UUID.fromString("44444444-4444-4444-4444-444444444444")
    protected val identity = SessionIdentity(serverId = serverId, userId = userId)

    /** Another account on another server, holding a pending row for the **same** item id. */
    protected val otherIdentity =
        SessionIdentity(
            serverId = UUID.fromString("55555555-5555-5555-5555-555555555555"),
            userId = UUID.fromString("66666666-6666-6666-6666-666666666666"),
        )
    protected val itemUuid = UUID.fromString("22222222-2222-2222-2222-222222222222")
    protected val otherItemUuid = UUID.fromString("33333333-3333-3333-3333-333333333333")

    protected val now: Instant = Instant.parse("2026-07-29T10:00:00Z")
    protected val clock = MutableClock(now)

    private val sessionRepository =
        mockk<SessionRepository> {
            every { sessionState } returns
                MutableStateFlow(
                    SessionState.LoggedIn(
                        serverId = serverId,
                        userId = userId,
                        userName = "casey",
                        serverName = "test-server",
                        serverVersion = "10.11.0",
                    ),
                )
        }

    protected val syncer =
        UserDataSyncer(
            userDataDao = userDataDao,
            apiClient = apiClient,
            sessionGate = sessionGate,
            sessionRepository = sessionRepository,
            eventBus = eventBus,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(),
            connectionState = connectionState,
            scheduler = scheduler,
            scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher()),
        )

    protected val originalTimeZone: TimeZone = TimeZone.getDefault()

    @BeforeEach
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone(TEST_ZONE))
        mockkStatic("org.jellyfin.sdk.api.client.extensions.ApiClientExtensionsKt")
        every { apiClient.playStateApi } returns playStateApi
        every { apiClient.userLibraryApi } returns userLibraryApi
        every { apiClient.itemsApi } returns itemsApi
        every { apiClient.userApi } returns userApi
        // The session check a run makes when 403s are all it saw: the session is fine.
        coEvery { userApi.getCurrentUser() } returns
            Response(content = mockk<UserDto>(), status = 200, headers = emptyMap())
        every { sessionGate.currentIdentity() } returns identity

        coEvery { userDataDao.upsert(any()) } answers {
            val row = firstArg<UserDataEntity>()
            stored[row.itemId to row.userId] = row
        }
        coEvery { userDataDao.clearPendingSync(any(), any(), any()) } answers {
            val key = firstArg<UUID>() to secondArg<UUID>()
            stored[key]?.let {
                stored[key] = it.copy(toBeSynced = false, dirtyFields = 0).failuresCleared()
            }
            1
        }
        coEvery { userDataDao.recordSyncFailure(any(), any(), any(), any(), any(), any(), any()) } answers {
            val key = arg<UUID>(0) to arg<UUID>(1)
            stored[key]?.takeIf { it.updatedAt == arg<Instant>(2) && it.toBeSynced }?.let {
                stored[key] = it.failedOnce(now = arg(3), limit = arg(4), spanStartedBy = arg(5), retryAfter = arg(6))
            }
            1
        }
        coEvery {
            userDataDao.settleSent(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            val key = arg<UUID>(0) to arg<UUID>(1)
            stored[key]?.let {
                stored[key] =
                    it.settledAs(
                        owed = arg(2),
                        taken = arg(3),
                        read = Stamps(arg(4), arg(5), arg(6)),
                        server = ServerUserData(arg(7), arg(8), arg(9), arg(10)),
                        takeLastPlayed = arg(11),
                    )
            }
            1
        }
        coEvery { playStateApi.markPlayedItem(any(), any(), any()) } returns userDataResponse()
        coEvery { playStateApi.markUnplayedItem(any(), any()) } returns userDataResponse()
        coEvery { userLibraryApi.markFavoriteItem(any(), any()) } returns userDataResponse()
        coEvery { userLibraryApi.unmarkFavoriteItem(any(), any()) } returns userDataResponse()
        coEvery { itemsApi.updateItemUserData(any(), any(), any()) } returns userDataResponse()
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
        TimeZone.setDefault(originalTimeZone)
    }

    protected fun pending(vararg rows: UserDataEntity) {
        coEvery { userDataDao.getPendingSync(serverId, userId) } returns rows.toList()
        readsBack(rows.toList())
    }

    /** Answers each identity with its own rows only, as the `serverId`/`userId` predicate does. */
    protected fun pendingForBoth(vararg rows: UserDataEntity) {
        coEvery { userDataDao.getPendingSync(any(), any()) } answers {
            rows.filter { it.serverId == firstArg<UUID>() && it.userId == secondArg<UUID>() }
        }
        readsBack(rows.toList())
    }

    /** The drain reads each row again under the lock: as [rows] left it, then as the statements did. */
    protected fun readsBack(rows: List<UserDataEntity>) {
        rows.forEach { stored[it.itemId to it.userId] = it }
        coEvery { userDataDao.getUserData(any(), any()) } answers { stored[firstArg<UUID>() to secondArg<UUID>()] }
    }

    protected fun serverUserData(
        lastPlayedDate: Instant?,
        playbackPositionTicks: Long = 0L,
        played: Boolean = false,
        isFavorite: Boolean = false,
    ) {
        coEvery { userLibraryApi.getItem(any(), any()) } returns
            itemResponse(
                serverData(
                    lastPlayedDate = lastPlayedDate,
                    playbackPositionTicks = playbackPositionTicks,
                    played = played,
                    isFavorite = isFavorite,
                ),
            )
    }

    protected fun serverData(
        lastPlayedDate: Instant?,
        playbackPositionTicks: Long = 0L,
        played: Boolean = false,
        isFavorite: Boolean = false,
    ) = UserItemDataDto(
        playbackPositionTicks = playbackPositionTicks,
        playCount = 0,
        isFavorite = isFavorite,
        played = played,
        key = "key",
        itemId = itemUuid,
        // Written the way the SDK's zone-aware serializer would have deserialised it.
        lastPlayedDate = lastPlayedDate?.let { LocalDateTime.ofInstant(it, ZoneId.of(TEST_ZONE)) },
    )

    @Suppress("LongParameterList")
    protected fun row(
        itemId: UUID = itemUuid,
        played: Boolean = false,
        isFavorite: Boolean = false,
        playbackPositionTicks: Long = 0L,
        lastPlayedDate: Instant? = null,
        updatedAt: Instant = now,
        owner: SessionIdentity = identity,
    ) = UserDataEntity(
        itemId = itemId,
        userId = owner.userId,
        serverId = owner.serverId,
        played = played,
        isFavorite = isFavorite,
        playbackPositionTicks = playbackPositionTicks,
        lastPlayedDate = lastPlayedDate,
        toBeSynced = true,
        updatedAt = updatedAt,
    )

    protected fun itemResponse(userData: UserItemDataDto?) =
        Response(
            content = BaseItemDto(id = itemUuid, type = BaseItemKind.MOVIE, userData = userData),
            status = 200,
            headers = emptyMap(),
        )

    protected fun userDataResponse() =
        Response(
            content = serverData(lastPlayedDate = null),
            status = 200,
            headers = emptyMap(),
        )

    protected companion object {
        /** A fixed non-UTC zone with a non-zero offset all year round. */
        const val TEST_ZONE = "Europe/Paris"
    }
}
