package dev.jellyboost.data.userdata

import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.session.SessionGate
import dev.jellyboost.core.network.toSdkDateTime
import dev.jellyboost.data.cache.CacheFixtures
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_A
import dev.jellyboost.data.cache.CacheFixtures.NOW
import dev.jellyboost.data.cache.CacheFixtures.uuid
import dev.jellyboost.data.cache.RecordingTransactionRunner
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * The real write path and the real sender over a `user_data` fake that runs the same statements, and a server
 * whose endpoints keep [serverState] the way Jellyfin does: [IDENTITY_A] is signed in and online, the clock moves
 * only when a test moves it, and the sender's scope is eager, so a write online has been sent by the time it
 * returns unless an endpoint holds it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class UserDataSenderHarness {
    protected val rows = FakeUserDataDao()
    protected val downloadDao = mockk<DownloadDao>()
    protected val itemDao = mockk<ItemDao>()
    protected val apiClient = mockk<ApiClient>()
    protected val playStateApi = mockk<PlayStateApi>()
    protected val userLibraryApi = mockk<UserLibraryApi>()
    protected val itemsApi = mockk<ItemsApi>()
    protected val syncScheduler = mockk<UserDataSyncScheduler>(relaxUnitFun = true)
    protected val eventBus = UserDataEventBus()
    protected val clock = MutableClock(NOW)
    protected val transactionRunner = RecordingTransactionRunner()

    /** Who is signed in: what [sessionGate] answers and what [sessionRepository]'s state says. */
    protected var current: SessionIdentity? = IDENTITY_A
        set(value) {
            field = value
            session.value = value.asSessionState()
        }

    /** Each account's user data per item on its server, keyed by user and item; unknown items are blank. */
    protected val serverState = mutableMapOf<Pair<UUID, UUID>, UserItemDataDto>()
    protected val sessionGate = mockk<SessionGate> { every { currentIdentity() } answers { current } }
    private val session = MutableStateFlow(IDENTITY_A.asSessionState())
    protected val sessionRepository = mockk<SessionRepository> { every { sessionState } returns session }
    protected val connection = MutableStateFlow(ConnectionState.ONLINE)
    private val connectionState = mockk<ConnectionStateProvider> { every { state } returns connection }

    /** Where the sender runs; a test cancels it to stand for a process going away mid-push. */
    protected val senderScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())

    protected val syncer =
        UserDataSyncer(
            userDataDao = rows,
            apiClient = apiClient,
            sessionGate = sessionGate,
            sessionRepository = sessionRepository,
            eventBus = eventBus,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(),
            connectionState = connectionState,
            scheduler = syncScheduler,
            scope = senderScope,
        )

    protected val repository =
        UserDataRepositoryImpl(
            userDataDao = rows,
            sessionRepository = sessionRepository,
            eventBus = eventBus,
            transactionRunner = transactionRunner,
            downloadOwners = DownloadOwners(downloadDao, itemDao, CacheFixtures.mapper),
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(),
            sender = syncer,
        )

    @BeforeEach
    fun stubEndpoints() {
        mockkStatic("org.jellyfin.sdk.api.client.extensions.ApiClientExtensionsKt")
        every { apiClient.playStateApi } returns playStateApi
        every { apiClient.userLibraryApi } returns userLibraryApi
        every { apiClient.itemsApi } returns itemsApi
        coEvery { downloadDao.get(any(), any()) } returns null
        coEvery { itemDao.getItem(any(), any()) } returns null
        coEvery { userLibraryApi.getItem(any(), any()) } answers {
            item(stateOf(arg(1), arg(0)), arg(0))
        }
        coEvery { playStateApi.markPlayedItem(any(), any(), any()) } answers {
            val datePlayed = arg<LocalDateTime?>(2) ?: clock.now.toSdkDateTime()
            onServer(arg(1), arg(0)) { it.copy(played = true, playbackPositionTicks = 0L, lastPlayedDate = datePlayed) }
        }
        coEvery { playStateApi.markUnplayedItem(any(), any()) } answers {
            onServer(arg(1), arg(0)) { it.copy(played = false) }
        }
        coEvery { userLibraryApi.markFavoriteItem(any(), any()) } answers {
            onServer(arg(1), arg(0)) { it.copy(isFavorite = true) }
        }
        coEvery { userLibraryApi.unmarkFavoriteItem(any(), any()) } answers {
            onServer(arg(1), arg(0)) { it.copy(isFavorite = false) }
        }
        coEvery { itemsApi.updateItemUserData(any(), any(), any()) } answers {
            val sent = arg<UpdateUserItemDataDto>(2)
            onServer(arg(1), arg(0)) {
                it.copy(
                    played = sent.played ?: it.played,
                    isFavorite = sent.isFavorite ?: it.isFavorite,
                    playbackPositionTicks = sent.playbackPositionTicks ?: it.playbackPositionTicks,
                    lastPlayedDate = sent.lastPlayedDate ?: it.lastPlayedDate,
                )
            }
        }
    }

    private fun stateOf(
        userId: UUID?,
        itemId: UUID,
    ): UserItemDataDto = serverState[userId to itemId] ?: serverData().copy(itemId = itemId)

    private fun onServer(
        userId: UUID?,
        itemId: UUID,
        change: (UserItemDataDto) -> UserItemDataDto,
    ): Response<UserItemDataDto> {
        val next = change(stateOf(userId, itemId))
        if (userId != null) serverState[userId to itemId] = next
        return Response(content = next, status = 200, headers = emptyMap())
    }

    @AfterEach
    fun tearDownHarness() {
        senderScope.cancel()
        unmockkAll()
    }

    /** What [identity]'s server holds for [itemId] from now on, until a push changes it. */
    protected fun serverHolds(
        data: UserItemDataDto,
        identity: SessionIdentity = IDENTITY_A,
        itemId: UUID = ITEM,
    ) {
        serverState[identity.userId to itemId] = data.copy(itemId = itemId)
    }

    protected fun serverNow(
        identity: SessionIdentity = IDENTITY_A,
        itemId: UUID = ITEM,
    ): UserItemDataDto = stateOf(identity.userId, itemId)

    protected fun item(
        data: UserItemDataDto?,
        itemId: UUID = ITEM,
    ) = Response(
        content = BaseItemDto(id = itemId, type = BaseItemKind.MOVIE, userData = data),
        status = 200,
        headers = emptyMap(),
    )

    protected fun serverData(
        isFavorite: Boolean = false,
        played: Boolean = false,
        lastPlayed: Instant? = null,
        position: Long = 0L,
    ) = UserItemDataDto(
        playbackPositionTicks = position,
        playCount = 0,
        isFavorite = isFavorite,
        played = played,
        lastPlayedDate = lastPlayed?.toSdkDateTime(),
        key = "key",
        itemId = ITEM,
    )

    protected fun userDataResponse() = Response(content = serverData(), status = 200, headers = emptyMap())

    protected companion object {
        val ITEM: UUID = uuid(1)
        val OTHER_ITEM: UUID = uuid(2)
        const val POSITION = 9_000_000_000L
        const val THIRTY_MINUTES = 18_000_000_000L
        const val NINETY_MINUTES = 54_000_000_000L
    }
}

internal class MutableClock(
    var now: Instant,
) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId?): Clock = this

    override fun instant(): Instant = now
}

/** `user_data` as its statements read it: keyed by item and user, the drain filtered by server and user. */
internal class FakeUserDataDao : UserDataDao {
    private val table = mutableMapOf<Pair<UUID, UUID>, UserDataEntity>()

    fun row(
        itemId: UUID,
        owner: SessionIdentity,
    ): UserDataEntity? = table[itemId to owner.userId]

    fun all(): List<UserDataEntity> = table.values.toList()

    override suspend fun upsert(userData: UserDataEntity) {
        table[userData.itemId to userData.userId] = userData
    }

    override suspend fun upsertAll(userData: List<UserDataEntity>) = userData.forEach { upsert(it) }

    override suspend fun getPendingSyncIds(
        itemIds: List<UUID>,
        userId: UUID,
    ): List<UUID> =
        table.values
            .filter { it.userId == userId && it.itemId in itemIds && it.toBeSynced }
            .map { it.itemId }

    override suspend fun getUserData(
        itemId: UUID,
        userId: UUID,
    ): UserDataEntity? = table[itemId to userId]

    override suspend fun getUserDataFor(
        itemIds: List<UUID>,
        userId: UUID,
    ): List<UserDataEntity> = table.values.filter { it.userId == userId && it.itemId in itemIds }

    override suspend fun getDownloadOwnersUserData(
        serverId: UUID,
        itemIds: List<UUID>,
    ): List<UserDataEntity> = error("Not read by the write path")

    override suspend fun getPendingSync(
        serverId: UUID,
        userId: UUID,
    ): List<UserDataEntity> =
        table.values
            .filter { it.serverId == serverId && it.userId == userId && it.toBeSynced }
            .sortedBy(UserDataEntity::updatedAt)

    override suspend fun countPendingSync(
        serverId: UUID,
        userId: UUID,
    ): Int = getPendingSync(serverId, userId).size

    override suspend fun clearPendingSync(
        itemId: UUID,
        userId: UUID,
        syncedAt: Instant,
    ): Int {
        val row = table[itemId to userId]?.takeIf { !it.updatedAt.isAfter(syncedAt) } ?: return 0
        table[itemId to userId] = row.copy(toBeSynced = false, dirtyFields = 0).failuresCleared()
        return 1
    }

    override suspend fun settleSent(
        itemId: UUID,
        userId: UUID,
        owed: Int,
        taken: Int,
        playedAt: Instant?,
        playStateAt: Instant?,
        favoriteAt: Instant?,
        played: Boolean,
        isFavorite: Boolean,
        positionTicks: Long,
        lastPlayedDate: Instant?,
        takeLastPlayed: Boolean,
    ): Int {
        val row = table[itemId to userId]?.takeIf { it.dirtyFields != 0 } ?: return 0
        table[itemId to userId] =
            row.settledAs(
                owed = owed,
                taken = taken,
                read = Stamps(playedAt, playStateAt, favoriteAt),
                server = ServerUserData(played, isFavorite, positionTicks, lastPlayedDate),
                takeLastPlayed = takeLastPlayed,
            )
        return 1
    }

    override suspend fun recordSyncFailure(
        itemId: UUID,
        userId: UUID,
        readAt: Instant,
        now: Instant,
        limit: Int,
        spanStartedBy: Instant,
        retryAfter: Instant,
    ): Int {
        val row = table[itemId to userId]?.takeIf { it.updatedAt == readAt && it.toBeSynced } ?: return 0
        table[itemId to userId] = row.failedOnce(now, limit, spanStartedBy, retryAfter)
        return 1
    }

    override suspend fun deleteSynced(userId: UUID) = error("Not part of a write or a drain")
}

internal data class Stamps(
    val playedAt: Instant?,
    val playStateAt: Instant?,
    val favoriteAt: Instant?,
)

/** `UserDataSql.SETTLE_SENT` on one row. */
internal fun UserDataEntity.settledAs(
    owed: Int,
    taken: Int,
    read: Stamps,
    server: ServerUserData,
    takeLastPlayed: Boolean,
): UserDataEntity {
    val playedUnwritten = playedChangedAt == read.playedAt
    val positionUnwritten = playStateChangedAt == read.playStateAt
    val favoriteUnwritten = favoriteChangedAt == read.favoriteAt
    var unwritten = 0
    if (playedUnwritten) unwritten = unwritten or UserDataEntity.PLAYED
    if (positionUnwritten) unwritten = unwritten or UserDataEntity.POSITION
    if (favoriteUnwritten) unwritten = unwritten or UserDataEntity.FAVORITE

    fun takes(field: Int) = taken and field != 0

    val mask = dirtyFields and (owed and unwritten).inv()
    return copy(
        played = if (takes(UserDataEntity.PLAYED) && playedUnwritten) server.played else played,
        isFavorite = if (takes(UserDataEntity.FAVORITE) && favoriteUnwritten) server.isFavorite else isFavorite,
        playbackPositionTicks =
            if (takes(UserDataEntity.POSITION) && positionUnwritten) {
                server.playbackPositionTicks
            } else {
                playbackPositionTicks
            },
        lastPlayedDate = if (takeLastPlayed && positionUnwritten) server.lastPlayedDate else lastPlayedDate,
        dirtyFields = mask,
        toBeSynced = mask != 0,
    ).failuresCleared()
}

internal fun UserDataEntity.failuresCleared(): UserDataEntity =
    copy(syncFailures = 0, syncRetryAfter = null, syncFailingSince = null)

/** `UserDataSql.RECORD_SYNC_FAILURE` on one row, its guard already passed. */
internal fun UserDataEntity.failedOnce(
    now: Instant,
    limit: Int,
    spanStartedBy: Instant,
    retryAfter: Instant,
): UserDataEntity {
    val since = syncFailingSince ?: now
    return copy(
        syncFailures = syncFailures + 1,
        syncFailingSince = since,
        syncRetryAfter = if (syncFailures + 1 >= limit && !since.isAfter(spanStartedBy)) retryAfter else syncRetryAfter,
    )
}

private fun SessionIdentity?.asSessionState(): SessionState =
    this?.let {
        SessionState.LoggedIn(
            serverId = it.serverId,
            userId = it.userId,
            userName = "casey",
            serverName = "test-server",
            serverVersion = "10.11.0",
            generation = it.generation,
        )
    } ?: SessionState.LoggedOut
