package dev.jellyboost.data.userdata

import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.session.SessionGate
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import java.util.UUID

/**
 * What [UserDataSyncerTest] and [UserDataSyncerFieldsTest] share: a mocked DAO and SDK, one signed-in identity, a
 * fixed clock, and a non-UTC default zone, since the SDK's `LocalDateTime` fields serialise through
 * `ZoneId.systemDefault()` and a comparison treating them as UTC is silently wrong by the device's offset.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class UserDataSyncerFixture {
    protected val userDataDao = mockk<UserDataDao>()
    protected val apiClient = mockk<ApiClient>()
    protected val playStateApi = mockk<PlayStateApi>()
    protected val userLibraryApi = mockk<UserLibraryApi>()
    protected val itemsApi = mockk<ItemsApi>()
    protected val eventBus = UserDataEventBus()
    protected val sessionGate = mockk<SessionGate>()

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
    protected val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    protected val syncer =
        UserDataSyncer(
            userDataDao = userDataDao,
            apiClient = apiClient,
            sessionGate = sessionGate,
            eventBus = eventBus,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

    protected val originalTimeZone: TimeZone = TimeZone.getDefault()

    @BeforeEach
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone(TEST_ZONE))
        mockkStatic("org.jellyfin.sdk.api.client.extensions.ApiClientExtensionsKt")
        every { apiClient.playStateApi } returns playStateApi
        every { apiClient.userLibraryApi } returns userLibraryApi
        every { apiClient.itemsApi } returns itemsApi
        every { sessionGate.currentIdentity() } returns identity

        coEvery { userDataDao.upsert(any()) } just Runs
        coEvery { userDataDao.clearPendingSync(any(), any(), any()) } returns 1
        coEvery { userDataDao.settlePushedFields(any(), any(), any(), any(), any(), any()) } returns 1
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

    /** The drain reads each row again under the lock; unchanged here. */
    protected fun readsBack(rows: List<UserDataEntity>) {
        coEvery { userDataDao.getUserData(any(), any()) } answers {
            rows.find { it.itemId == firstArg<UUID>() && it.userId == secondArg<UUID>() }
        }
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
