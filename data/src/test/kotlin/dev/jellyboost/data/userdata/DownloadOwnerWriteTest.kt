package dev.jellyboost.data.userdata

import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.DownloadEntity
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
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_B
import dev.jellyboost.data.cache.CacheFixtures.NOW
import dev.jellyboost.data.cache.CacheFixtures.SERVER_B
import dev.jellyboost.data.cache.CacheFixtures.uuid
import dev.jellyboost.data.cache.RecordingTransactionRunner
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.Response
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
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
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * Another server's download, written while [IDENTITY_A] is signed in: the row goes to [IDENTITY_B], the
 * account its download row names, stays pending through A's drains, and is pushed by B's own drain.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadOwnerWriteTest {
    private val rows = FakeUserDataDao()
    private val downloadDao = mockk<DownloadDao>()
    private val itemDao = mockk<ItemDao>()
    private val apiClient = mockk<ApiClient>()
    private val playStateApi = mockk<PlayStateApi>()
    private val userLibraryApi = mockk<UserLibraryApi>()
    private val itemsApi = mockk<ItemsApi>()
    private val syncScheduler = mockk<UserDataSyncScheduler>(relaxUnitFun = true)
    private val eventBus = UserDataEventBus()
    private val transactionRunner = RecordingTransactionRunner()
    private val clock = MutableClock(NOW)
    private val syncLock = UserDataSyncLock()

    private var current: SessionIdentity? = IDENTITY_A
    private val sessionGate = mockk<SessionGate> { every { currentIdentity() } answers { current } }
    private val sessionRepository =
        mockk<SessionRepository> {
            every { sessionState } answers {
                MutableStateFlow(
                    current?.let {
                        SessionState.LoggedIn(
                            serverId = it.serverId,
                            userId = it.userId,
                            userName = "casey",
                            serverName = "test-server",
                            serverVersion = "10.11.0",
                        )
                    } ?: SessionState.LoggedOut,
                )
            }
        }
    private val connection = MutableStateFlow(ConnectionState.ONLINE)
    private val connectionState = mockk<ConnectionStateProvider> { every { state } returns connection }

    private val repository =
        UserDataRepositoryImpl(
            userDataDao = rows,
            apiClient = apiClient,
            sessionRepository = sessionRepository,
            sessionGate = sessionGate,
            eventBus = eventBus,
            syncScheduler = syncScheduler,
            connectionState = connectionState,
            transactionRunner = transactionRunner,
            downloadOwners = DownloadOwners(downloadDao, itemDao, CacheFixtures.mapper),
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(),
            syncLock = syncLock,
        )

    private val syncer =
        UserDataSyncer(
            userDataDao = rows,
            apiClient = apiClient,
            sessionGate = sessionGate,
            eventBus = eventBus,
            clock = clock,
            ioDispatcher = UnconfinedTestDispatcher(),
            syncLock = syncLock,
        )

    @BeforeEach
    fun setUp() {
        mockkStatic("org.jellyfin.sdk.api.client.extensions.ApiClientExtensionsKt")
        every { apiClient.playStateApi } returns playStateApi
        every { apiClient.userLibraryApi } returns userLibraryApi
        every { apiClient.itemsApi } returns itemsApi
        coEvery { downloadDao.get(any(), any()) } returns null
        coEvery { downloadDao.get(SERVER_B, ITEM) } returns download(IDENTITY_B)
        coEvery { itemDao.getItem(any(), any()) } returns null
        coEvery { playStateApi.markPlayedItem(any(), any(), any()) } returns userDataResponse()
        coEvery { playStateApi.markUnplayedItem(any(), any()) } returns userDataResponse()
        coEvery { userLibraryApi.markFavoriteItem(any(), any()) } returns userDataResponse()
        coEvery { userLibraryApi.unmarkFavoriteItem(any(), any()) } returns userDataResponse()
        coEvery { itemsApi.updateItemUserData(any(), any(), any()) } returns userDataResponse()
    }

    @AfterEach
    fun tearDown() = unmockkAll()

    // ---- the write -----------------------------------------------------------------------------

    @Test
    fun `a position is filed under the account the download row names, pending, and sent nowhere`() =
        runTest {
            eventBus.changes.test {
                val result = writePosition(POSITION)

                result.shouldBeInstanceOf<AppResult.Success<UserData>>().value.playbackPositionTicks shouldBe POSITION
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }

            val row = rows.row(ITEM, IDENTITY_B).shouldNotBeNull()
            row.serverId shouldBe SERVER_B
            row.toBeSynced shouldBe true
            row.playbackPositionTicks shouldBe POSITION
            rows.row(ITEM, IDENTITY_A).shouldBeNull()
            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            verify(exactly = 0) { syncScheduler.enqueue() }
        }

    @Test
    fun `watched and favourite are filed the same way`() =
        runTest {
            write(UserDataRepository.Write.Favorite(true))
            write(UserDataRepository.Write.Played(true))

            val row = rows.row(ITEM, IDENTITY_B).shouldNotBeNull()
            row.isFavorite shouldBe true
            row.played shouldBe true
            row.lastPlayedDate shouldBe NOW
            row.dirtyFields shouldBe (UserDataEntity.FAVORITE or UserDataEntity.PLAYED or UserDataEntity.POSITION)
            coVerify(exactly = 0) { userLibraryApi.markFavoriteItem(any(), any()) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
        }

    @Test
    fun `no download of the item from that server refuses the write`() =
        runTest {
            coEvery { downloadDao.get(SERVER_B, ITEM) } returns null

            val result = writePosition(POSITION)

            result.shouldBeInstanceOf<AppResult.Failure>().error.shouldBeInstanceOf<AppError.NotFound>()
            rows.all().shouldBeEmpty()
        }

    @Test
    fun `the signed-in server's download of the same id is not the owner's`() =
        runTest {
            coEvery { downloadDao.get(IDENTITY_A.serverId, ITEM) } returns download(IDENTITY_A)
            coEvery { downloadDao.get(SERVER_B, ITEM) } returns null

            writePosition(POSITION).shouldBeInstanceOf<AppResult.Failure>()

            rows.all().shouldBeEmpty()
        }

    @Test
    fun `the owner is read inside the write's transaction`() =
        runTest {
            val depths = mutableListOf<Int>()
            coEvery { downloadDao.get(SERVER_B, ITEM) } answers {
                depths += transactionRunner.depth
                download(IDENTITY_B)
            }

            writePosition(POSITION)

            depths shouldBe listOf(1)
            transactionRunner.opened shouldBe 1
        }

    @Test
    fun `a first write starts from what the owner's server last said, so a favourite is not cleared`() =
        runTest {
            coEvery { itemDao.getItem(SERVER_B, ITEM) } returns
                CacheFixtures.entity(
                    CacheFixtures.movieDto(ITEM, "Arrival").copy(userData = serverData(isFavorite = true)),
                    serverId = SERVER_B,
                )

            writePosition(POSITION)

            val row = rows.row(ITEM, IDENTITY_B).shouldNotBeNull()
            row.isFavorite shouldBe true
            row.playbackPositionTicks shouldBe POSITION
        }

    @Test
    fun `an owner row already on the device is edited, not replaced`() =
        runTest {
            rows.upsert(pendingRow(IDENTITY_B, ITEM).copy(isFavorite = true, toBeSynced = false))

            writePosition(POSITION)

            rows.row(ITEM, IDENTITY_B).shouldNotBeNull().isFavorite shouldBe true
            coVerify(exactly = 0) { itemDao.getItem(any(), any()) }
        }

    // ---- the drain -----------------------------------------------------------------------------

    @Test
    fun `a row written for another account survives this account's drains and is pushed after a switch`() =
        runTest {
            writePosition(POSITION)
            // A's own pending row, gone from A's server: the 404 abandons it and only it.
            rows.upsert(pendingRow(IDENTITY_A, OTHER_ITEM))
            coEvery { userLibraryApi.getItem(OTHER_ITEM, IDENTITY_A.userId) } throws InvalidStatusException(404)

            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            rows.row(OTHER_ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
            rows.row(ITEM, IDENTITY_B).shouldNotBeNull().toBeSynced shouldBe true
            coVerify(exactly = 0) { userLibraryApi.getItem(ITEM, any()) }
            coVerify(exactly = 0) { itemsApi.updateItemUserData(ITEM, any(), any()) }

            current = IDENTITY_B
            coEvery { userLibraryApi.getItem(ITEM, IDENTITY_B.userId) } returns
                Response(
                    content = BaseItemDto(id = ITEM, type = BaseItemKind.MOVIE, userData = serverData()),
                    status = 200,
                    headers = emptyMap(),
                )
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(ITEM, IDENTITY_B.userId, capture(pushed)) } returns
                userDataResponse()

            syncer.sync(IDENTITY_B) shouldBe SyncOutcome.DRAINED

            pushed.captured.playbackPositionTicks shouldBe POSITION
            rows.row(ITEM, IDENTITY_B).shouldNotBeNull().toBeSynced shouldBe false
        }

    @Test
    fun `a write for the owner is published on its own feed, keyed by the owner's server`() =
        runTest {
            repository.downloadOwnerChanges(SERVER_B.toString()).test {
                writePosition(POSITION)

                val change = awaitItem()
                change.itemId shouldBe ITEM.toString()
                change.userData.playbackPositionTicks shouldBe POSITION
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a heart toggled after the item was watched on the web leaves it watched when the owner's drain pushes`() =
        runTest {
            // Downloaded unwatched; watched to the end elsewhere an hour before the heart is tapped here.
            coEvery { itemDao.getItem(SERVER_B, ITEM) } returns
                CacheFixtures.entity(
                    CacheFixtures.movieDto(ITEM, "Arrival").copy(userData = serverData()),
                    serverId = SERVER_B,
                )
            write(UserDataRepository.Write.Favorite(true))

            val pushed = drainAsOwner(server = serverData(played = true, lastPlayed = NOW.minusSeconds(3_600)))

            coVerify(exactly = 0) { playStateApi.markUnplayedItem(any(), any()) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_B.userId) }
            pushed.played shouldBe true
            pushed.isFavorite shouldBe true
            val settled = rows.row(ITEM, IDENTITY_B).shouldNotBeNull()
            settled.played shouldBe true
            settled.toBeSynced shouldBe false
            settled.dirtyFields shouldBe 0
        }

    @Test
    fun `a position written for the owner pushes the position and leaves played and favourite to the server`() =
        runTest {
            writePosition(POSITION)

            val pushed =
                drainAsOwner(
                    server = serverData(played = true, isFavorite = true, lastPlayed = NOW.minusSeconds(3_600)),
                )

            coVerify(exactly = 0) { playStateApi.markUnplayedItem(any(), any()) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.unmarkFavoriteItem(any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.markFavoriteItem(any(), any()) }
            pushed.playbackPositionTicks shouldBe POSITION
            pushed.played shouldBe true
            pushed.isFavorite shouldBe true
        }

    @Test
    fun `a heart tapped for the owner survives the owner playing the item elsewhere before the drain`() =
        runTest {
            write(UserDataRepository.Write.Favorite(true))

            val pushed = drainAsOwner(server = serverData(played = true, lastPlayed = NOW.plusSeconds(3_600)))

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_B.userId) }
            coVerify(exactly = 0) { playStateApi.markUnplayedItem(any(), any()) }
            pushed.isFavorite shouldBe true
            pushed.played shouldBe true
            val settled = rows.row(ITEM, IDENTITY_B).shouldNotBeNull()
            settled.isFavorite shouldBe true
            settled.played shouldBe true
            settled.toBeSynced shouldBe false
        }

    // ---- the signed-in account's own row, around an immediate push ---------------------------------

    @Test
    fun `an online heart leaves an offline watch pending, and the drain still sends the watch`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPlayed(ITEM.toString(), played = true)
            connection.value = ConnectionState.ONLINE
            repository.setFavorite(ITEM.toString(), favorite = true)

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            val owed = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            owed.toBeSynced shouldBe true
            owed.dirtyFields shouldBe (UserDataEntity.PLAYED or UserDataEntity.POSITION)
            verify(exactly = 1) { syncScheduler.enqueue() }

            val server = serverData(isFavorite = true)
            coEvery { userLibraryApi.getItem(ITEM, IDENTITY_A.userId) } returns
                Response(
                    content = BaseItemDto(id = ITEM, type = BaseItemKind.MOVIE, userData = server),
                    status = 200,
                    headers = emptyMap(),
                )
            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { playStateApi.markPlayedItem(ITEM, IDENTITY_A.userId, any()) }
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(any(), any()) }
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.toBeSynced shouldBe false
            settled.played shouldBe true
            settled.isFavorite shouldBe true
        }

    // ---- most-recent-wins on this device's own play-state write -------------------------------------

    @Test
    fun `an online heart after a newer play on the web leaves the web's position on the server`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            connection.value = ConnectionState.ONLINE
            clock.now = NOW.plusSeconds(7_200)
            val watchedOnTheWeb = NOW.plusSeconds(3_600)
            serverHoldsForA(serverData(isFavorite = true, lastPlayed = watchedOnTheWeb, position = NINETY_MINUTES))

            repository.setFavorite(ITEM.toString(), favorite = true)
            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 0) {
                itemsApi.updateItemUserData(
                    ITEM,
                    IDENTITY_A.userId,
                    match { it.playbackPositionTicks == THIRTY_MINUTES },
                )
            }
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.playbackPositionTicks shouldBe NINETY_MINUTES
            settled.isFavorite shouldBe true
            settled.toBeSynced shouldBe false
        }

    @Test
    fun `an offline heart after a newer play on the web pushes the heart and takes the web's position`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            clock.now = NOW.plusSeconds(7_200)
            repository.setFavorite(ITEM.toString(), favorite = true)
            connection.value = ConnectionState.ONLINE
            serverHoldsForA(serverData(lastPlayed = NOW.plusSeconds(3_600), position = NINETY_MINUTES))
            val pushed = slot<UpdateUserItemDataDto>()
            coEvery { itemsApi.updateItemUserData(ITEM, IDENTITY_A.userId, capture(pushed)) } returns userDataResponse()

            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) }
            pushed.captured.playbackPositionTicks shouldBe NINETY_MINUTES
            pushed.captured.isFavorite shouldBe true
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.playbackPositionTicks shouldBe NINETY_MINUTES
            settled.toBeSynced shouldBe false
        }

    // ---- an online push and a running drain ---------------------------------------------------------

    @Test
    fun `an online heart landing while the drain pushes the row is neither reset on the server nor lost here`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            connection.value = ConnectionState.ONLINE
            val fetched = CompletableDeferred<Unit>()
            coEvery { userLibraryApi.getItem(ITEM, IDENTITY_A.userId) } coAnswers {
                fetched.await()
                Response(
                    content = BaseItemDto(id = ITEM, type = BaseItemKind.MOVIE, userData = serverData()),
                    status = 200,
                    headers = emptyMap(),
                )
            }
            val sent = mutableListOf<String>()
            coEvery { itemsApi.updateItemUserData(ITEM, IDENTITY_A.userId, any()) } coAnswers {
                sent += "full state, favourite=${thirdArg<UpdateUserItemDataDto>().isFavorite}"
                userDataResponse()
            }
            coEvery { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) } coAnswers {
                sent += "heart"
                userDataResponse()
            }

            // The drain takes the row and waits on the server's state, fetched before the heart.
            val drain = async { syncer.sync(IDENTITY_A) }
            runCurrent()
            clock.now = NOW.plusSeconds(60)
            launch { repository.setFavorite(ITEM.toString(), favorite = true) }
            runCurrent()
            fetched.complete(Unit)
            advanceUntilIdle()

            drain.await() shouldBe SyncOutcome.DRAINED
            sent shouldContainExactly listOf("full state, favourite=false", "heart")
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.isFavorite shouldBe true
            settled.toBeSynced shouldBe false
        }

    @Test
    fun `watched and a heart pushed back to back send watched once`() =
        runTest {
            val watchedSent = CompletableDeferred<Unit>()
            coEvery { playStateApi.markPlayedItem(ITEM, IDENTITY_A.userId, any()) } coAnswers {
                watchedSent.await()
                userDataResponse()
            }

            launch { repository.setPlayed(ITEM.toString(), played = true) }
            runCurrent()
            clock.now = NOW.plusSeconds(60)
            launch { repository.setFavorite(ITEM.toString(), favorite = true) }
            runCurrent()
            watchedSent.complete(Unit)
            advanceUntilIdle()

            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.NOTHING_PENDING
            coVerify(exactly = 1) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(any(), any()) }
        }

    // ---- a field written again while its push is out --------------------------------------------------

    @Test
    fun `a heart, an unheart and a heart again while the first is out never send the unheart`() =
        runTest {
            val firstOut = CompletableDeferred<Unit>()
            // The third push fails.
            val sent = favouriteCalls(firstOut, failing = 3)

            tapHeart(true, at = NOW)
            tapHeart(false, at = NOW.plusSeconds(1))
            tapHeart(true, at = NOW.plusSeconds(2))
            firstOut.complete(Unit)
            advanceUntilIdle()

            // The second push sends the row as it is by then: the last tap, not the one it was queued for.
            sent shouldContainExactly listOf("heart", "heart", "heart")
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().isFavorite shouldBe true
            serverHoldsForA(serverData(isFavorite = true))
            syncer.sync(IDENTITY_A)
            sent.contains("unheart") shouldBe false
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
        }

    @Test
    fun `the same three taps stay owed for the drain when the later pushes are cancelled`() =
        runTest {
            val firstOut = CompletableDeferred<Unit>()
            val sent = favouriteCalls(firstOut, failing = null)

            tapHeart(true, at = NOW)
            val later = Job()
            tapHeart(false, at = NOW.plusSeconds(1), job = later)
            tapHeart(true, at = NOW.plusSeconds(2), job = later)
            // The screen goes while both wait for the lock behind the first push.
            later.cancel()
            firstOut.complete(Unit)
            advanceUntilIdle()

            val owed = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            owed.toBeSynced shouldBe true
            owed.dirtyFields shouldBe UserDataEntity.FAVORITE
            verify(atLeast = 1) { syncScheduler.enqueue() }

            serverHoldsForA(serverData(isFavorite = true))
            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            sent shouldContainExactly listOf("heart", "heart")
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.isFavorite shouldBe true
            settled.toBeSynced shouldBe false
        }

    /** Records each favourite call; the first waits for [firstOut], the [failing]th fails. */
    private fun favouriteCalls(
        firstOut: CompletableDeferred<Unit>,
        failing: Int?,
    ): List<String> {
        val sent = mutableListOf<String>()
        coEvery { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) } coAnswers {
            sent += "heart"
            val nth = sent.count { it == "heart" }
            if (nth == 1) firstOut.await()
            if (nth == failing) throw IOException("lost")
            userDataResponse()
        }
        coEvery { userLibraryApi.unmarkFavoriteItem(ITEM, IDENTITY_A.userId) } coAnswers {
            sent += "unheart"
            userDataResponse()
        }
        return sent
    }

    private fun kotlinx.coroutines.test.TestScope.tapHeart(
        favorite: Boolean,
        at: Instant,
        job: Job? = null,
    ) {
        clock.now = at
        if (job == null) {
            launch { repository.setFavorite(ITEM.toString(), favorite) }
        } else {
            launch(job) { repository.setFavorite(ITEM.toString(), favorite) }
        }
        runCurrent()
    }

    private fun serverHoldsForA(data: UserItemDataDto) {
        coEvery { userLibraryApi.getItem(ITEM, IDENTITY_A.userId) } returns
            Response(
                content = BaseItemDto(id = ITEM, type = BaseItemKind.MOVIE, userData = data),
                status = 200,
                headers = emptyMap(),
            )
    }

    /** Switches to the owner and drains with [server] as its server's state; answers what the merge pushed. */
    private suspend fun drainAsOwner(server: UserItemDataDto): UpdateUserItemDataDto {
        current = IDENTITY_B
        coEvery { userLibraryApi.getItem(ITEM, IDENTITY_B.userId) } returns
            Response(
                content = BaseItemDto(id = ITEM, type = BaseItemKind.MOVIE, userData = server),
                status = 200,
                headers = emptyMap(),
            )
        val pushed = slot<UpdateUserItemDataDto>()
        coEvery { itemsApi.updateItemUserData(ITEM, IDENTITY_B.userId, capture(pushed)) } returns userDataResponse()

        syncer.sync(IDENTITY_B) shouldBe SyncOutcome.DRAINED
        return pushed.captured
    }

    private suspend fun writePosition(ticks: Long) = write(UserDataRepository.Write.Position(ticks))

    private suspend fun write(change: UserDataRepository.Write) =
        repository.writeForDownloadOwner(SERVER_B.toString(), ITEM.toString(), change)

    private fun download(owner: SessionIdentity) =
        DownloadEntity(
            itemId = ITEM,
            serverId = owner.serverId,
            userId = owner.userId,
            status = DownloadStatus.DOWNLOADED,
            directoryName = "Arrival",
            itemName = "Arrival",
            createdAt = NOW,
            updatedAt = NOW,
        )

    private fun pendingRow(
        owner: SessionIdentity,
        itemId: UUID,
    ) = UserDataEntity(
        itemId = itemId,
        userId = owner.userId,
        serverId = owner.serverId,
        playbackPositionTicks = 1L,
        toBeSynced = true,
        updatedAt = NOW.minusSeconds(60),
    )

    private fun serverData(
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

    private fun userDataResponse() = Response(content = serverData(), status = 200, headers = emptyMap())

    private companion object {
        val ITEM: UUID = uuid(1)
        val OTHER_ITEM: UUID = uuid(2)
        const val POSITION = 9_000_000_000L
        const val THIRTY_MINUTES = 18_000_000_000L
        const val NINETY_MINUTES = 54_000_000_000L
    }
}

private class MutableClock(
    var now: Instant,
) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId?): Clock = this

    override fun instant(): Instant = now
}

/** `user_data` as its statements read it: keyed by item and user, the drain filtered by server and user. */
private class FakeUserDataDao : UserDataDao {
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

    override suspend fun getPendingRow(
        itemId: UUID,
        userId: UUID,
    ): UserDataEntity? = table[itemId to userId]?.takeIf { it.toBeSynced }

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
        table[itemId to userId] = row.copy(toBeSynced = false, dirtyFields = 0)
        return 1
    }

    override suspend fun settlePushedFields(
        itemId: UUID,
        userId: UUID,
        sent: Int,
        playedAt: Instant?,
        playStateAt: Instant?,
        favoriteAt: Instant?,
    ): Int {
        val row = table[itemId to userId]?.takeIf { it.toBeSynced && it.dirtyFields != 0 } ?: return 0
        table[itemId to userId] = row.settled(sent, playedAt, playStateAt, favoriteAt)
        return 1
    }

    override suspend fun adoptUnchangedFields(
        itemId: UUID,
        userId: UUID,
        syncedAt: Instant,
        played: Boolean,
        isFavorite: Boolean,
        positionTicks: Long,
        lastPlayedDate: Instant?,
    ): Int {
        val row = table[itemId to userId]?.takeIf { !it.updatedAt.isAfter(syncedAt) } ?: return 0
        table[itemId to userId] =
            row.copy(
                played = played,
                isFavorite = isFavorite,
                playbackPositionTicks = positionTicks,
                lastPlayedDate = lastPlayedDate,
            )
        return 1
    }

    override suspend fun deleteSynced(userId: UUID) = error("Not part of a write or a drain")
}

/** `UserDataSql.SETTLE_PUSHED_FIELDS` on one row: each sent field not written since its stamp leaves the mask. */
internal fun UserDataEntity.settled(
    sent: Int,
    playedAt: Instant?,
    playStateAt: Instant?,
    favoriteAt: Instant?,
): UserDataEntity {
    var unwritten = 0
    if (playedChangedAt == playedAt) unwritten = unwritten or (sent and UserDataEntity.PLAYED)
    if (playStateChangedAt == playStateAt) unwritten = unwritten or (sent and UserDataEntity.POSITION)
    if (favoriteChangedAt == favoriteAt) unwritten = unwritten or (sent and UserDataEntity.FAVORITE)
    val owed = dirtyFields and unwritten.inv()
    return copy(dirtyFields = owed, toBeSynced = owed != 0)
}
