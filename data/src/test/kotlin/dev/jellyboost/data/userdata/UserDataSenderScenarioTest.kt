package dev.jellyboost.data.userdata

import app.cash.turbine.test
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.data.cache.CacheFixtures
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_A
import dev.jellyboost.data.cache.CacheFixtures.NOW
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Instant

/**
 * The races two senders had, against the one sender that replaced them: each scenario is a review round's
 * finding, run through the real write path, the real sender and a server that keeps what it is sent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class UserDataSenderScenarioTest : UserDataSenderHarness() {
    // ---- most-recent-wins on this device's own play-state write ------------------------------------

    @Test
    fun `an online heart after a newer play on the web leaves the web's position on the server`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            connection.value = ConnectionState.ONLINE
            clock.now = NOW.plusSeconds(7_200)
            serverHolds(serverData(isFavorite = true, lastPlayed = NOW.plusSeconds(3_600), position = NINETY_MINUTES))

            repository.setFavorite(ITEM.toString(), favorite = true)

            coVerify(exactly = 0) {
                itemsApi.updateItemUserData(
                    ITEM,
                    IDENTITY_A.userId,
                    match { it.playbackPositionTicks == THIRTY_MINUTES },
                )
            }
            serverNow().playbackPositionTicks shouldBe NINETY_MINUTES
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.playbackPositionTicks shouldBe NINETY_MINUTES
            settled.isFavorite shouldBe true
            settled.toBeSynced shouldBe false
            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.NOTHING_PENDING
        }

    @Test
    fun `an offline heart after a newer play on the web pushes the heart and takes the web's position`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            clock.now = NOW.plusSeconds(7_200)
            repository.setFavorite(ITEM.toString(), favorite = true)
            connection.value = ConnectionState.ONLINE
            serverHolds(serverData(lastPlayed = NOW.plusSeconds(3_600), position = NINETY_MINUTES))

            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) }
            serverNow().playbackPositionTicks shouldBe NINETY_MINUTES
            serverNow().isFavorite shouldBe true
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.playbackPositionTicks shouldBe NINETY_MINUTES
            settled.toBeSynced shouldBe false
        }

    @Test
    fun `a position written at the very instant of the server's last play goes to the server`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            connection.value = ConnectionState.ONLINE
            serverHolds(serverData(lastPlayed = NOW, position = NINETY_MINUTES))

            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.playbackPositionTicks shouldBe NINETY_MINUTES
            settled.toBeSynced shouldBe false
        }

    // ---- a drain and a tap --------------------------------------------------------------------------

    @Test
    fun `an online heart leaves an offline watch pending when its run fails, and the drain still sends the watch`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPlayed(ITEM.toString(), played = true)
            connection.value = ConnectionState.ONLINE
            coEvery { userLibraryApi.getItem(ITEM, IDENTITY_A.userId) } throws IOException("unreachable")
            clock.now = NOW.plusSeconds(60)

            repository.setFavorite(ITEM.toString(), favorite = true)

            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.markFavoriteItem(any(), any()) }
            val owed = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            owed.toBeSynced shouldBe true
            owed.dirtyFields shouldBe UserDataEntity.ALL_FIELDS
            verify(exactly = 1) { syncScheduler.enqueue() }

            coEvery { userLibraryApi.getItem(ITEM, IDENTITY_A.userId) } returns item(serverNow())
            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { playStateApi.markPlayedItem(ITEM, IDENTITY_A.userId, any()) }
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) }
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.toBeSynced shouldBe false
            settled.played shouldBe true
            settled.isFavorite shouldBe true
        }

    @Test
    fun `a heart landing while the drain pushes the row is neither reset on the server nor lost here`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            connection.value = ConnectionState.ONLINE
            val fetched = CompletableDeferred<Unit>()
            coEvery { userLibraryApi.getItem(ITEM, IDENTITY_A.userId) } coAnswers {
                fetched.await()
                item(serverNow())
            }
            val sent = recordSends()

            // The drain takes the row and waits on the server's state, fetched before the heart.
            val drain = async { syncer.sync(IDENTITY_A) }
            runCurrent()
            clock.now = NOW.plusSeconds(60)
            launch { repository.setFavorite(ITEM.toString(), favorite = true) }
            runCurrent()
            fetched.complete(Unit)
            advanceUntilIdle()

            drain.await() shouldBe SyncOutcome.DRAINED
            // The drain's full state carries the favourite it read; the heart goes out next, from the row as it is.
            sent shouldContainExactly listOf("full state, favourite=false", "heart")
            serverNow().isFavorite shouldBe true
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.isFavorite shouldBe true
            settled.toBeSynced shouldBe false
        }

    @Test
    fun `watched and a heart tapped while it is out send watched once`() =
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

    // ---- a field written again while its push is out: A -> B -> A ------------------------------------

    @Test
    fun `a heart, an unheart and a heart again while the first is out never send the unheart`() =
        runTest {
            val firstOut = CompletableDeferred<Unit>()
            // The second push — the last one this burst makes — fails.
            val sent = favouriteCalls(firstOut, failing = 2)

            tapHeart(true, at = NOW)
            tapHeart(false, at = NOW.plusSeconds(1))
            tapHeart(true, at = NOW.plusSeconds(2))
            firstOut.complete(Unit)
            advanceUntilIdle()

            // The second push sends the row as it is by then: the last tap, not the one it was signalled by.
            sent shouldContainExactly listOf("heart", "heart")
            val owed = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            owed.isFavorite shouldBe true
            owed.dirtyFields shouldBe UserDataEntity.FAVORITE
            verify(exactly = 1) { syncScheduler.enqueue() }

            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            sent shouldContainExactly listOf("heart", "heart", "heart")
            serverNow().isFavorite shouldBe true
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
        }

    @Test
    fun `the same three taps stay owed for the drain when the last push is cancelled`() =
        runTest {
            val firstOut = CompletableDeferred<Unit>()
            val secondOut = CompletableDeferred<Unit>()
            val sent = favouriteCalls(firstOut, failing = null, secondOut = secondOut)

            tapHeart(true, at = NOW)
            tapHeart(false, at = NOW.plusSeconds(1))
            tapHeart(true, at = NOW.plusSeconds(2))
            firstOut.complete(Unit)
            advanceUntilIdle()
            // The process goes while the second push is out.
            senderScope.cancel()

            val owed = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            owed.toBeSynced shouldBe true
            owed.dirtyFields shouldBe UserDataEntity.FAVORITE

            secondOut.complete(Unit)
            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            sent shouldContainExactly listOf("heart", "heart", "heart")
            serverNow().isFavorite shouldBe true
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.isFavorite shouldBe true
            settled.toBeSynced shouldBe false
        }

    @Test
    fun `watched, unwatched and watched again while the first is out never send the unwatch`() =
        runTest {
            val firstOut = CompletableDeferred<Unit>()
            val sent = playedCalls(firstOut, failing = 2)

            tapWatched(true, at = NOW)
            tapWatched(false, at = NOW.plusSeconds(1))
            tapWatched(true, at = NOW.plusSeconds(2))
            firstOut.complete(Unit)
            advanceUntilIdle()

            sent shouldContainExactly listOf("watched", "watched")
            val owed = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            owed.played shouldBe true
            owed.toBeSynced shouldBe true
            verify(exactly = 1) { syncScheduler.enqueue() }

            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            sent shouldContainExactly listOf("watched", "watched", "watched")
            serverNow().played shouldBe true
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
        }

    @Test
    fun `the same watched taps stay owed for the drain when the last push is cancelled`() =
        runTest {
            val firstOut = CompletableDeferred<Unit>()
            val secondOut = CompletableDeferred<Unit>()
            val sent = playedCalls(firstOut, failing = null, secondOut = secondOut)

            tapWatched(true, at = NOW)
            tapWatched(false, at = NOW.plusSeconds(1))
            tapWatched(true, at = NOW.plusSeconds(2))
            firstOut.complete(Unit)
            advanceUntilIdle()
            senderScope.cancel()

            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe true

            secondOut.complete(Unit)
            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            sent shouldContainExactly listOf("watched", "watched", "watched")
            sent shouldNotContain "unwatched"
            serverNow().played shouldBe true
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.played shouldBe true
            settled.toBeSynced shouldBe false
        }

    // ---- round five: what the two senders' settles got wrong ------------------------------------------

    /** (a) A field the server won keeps the server's value though another field's write moved the row meanwhile. */
    @Test
    fun `a position the server won is written back though a heart landed during the round trip`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            connection.value = ConnectionState.ONLINE
            serverHolds(serverData(lastPlayed = NOW.plusSeconds(3_600), position = NINETY_MINUTES))
            val fetched = CompletableDeferred<Unit>()
            coEvery { userLibraryApi.getItem(ITEM, IDENTITY_A.userId) } coAnswers {
                fetched.await()
                item(serverNow())
            }

            val drain = async { syncer.sync(IDENTITY_A) }
            runCurrent()
            clock.now = NOW.plusSeconds(7_200)
            launch { repository.setFavorite(ITEM.toString(), favorite = true) }
            runCurrent()
            fetched.complete(Unit)
            advanceUntilIdle()

            drain.await() shouldBe SyncOutcome.DRAINED
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.playbackPositionTicks shouldBe NINETY_MINUTES
            settled.isFavorite shouldBe true
            settled.toBeSynced shouldBe false
            serverNow().playbackPositionTicks shouldBe NINETY_MINUTES
            serverNow().isFavorite shouldBe true
        }

    /** (b) A tick that landed while `markPlayedItem` was out is owed, and sent, not settled against that call. */
    @Test
    fun `a position tick landing while watched is out is sent after it, not marked sent by it`() =
        runTest {
            val watchedOut = CompletableDeferred<Unit>()
            coEvery { playStateApi.markPlayedItem(ITEM, IDENTITY_A.userId, any()) } coAnswers {
                watchedOut.await()
                userDataResponse()
            }

            launch { repository.setPlayed(ITEM.toString(), played = true) }
            runCurrent()
            clock.now = NOW.plusSeconds(5)
            repository.setPosition(ITEM.toString(), POSITION)
            watchedOut.complete(Unit)
            advanceUntilIdle()

            coVerify(exactly = 1) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 1) {
                itemsApi.updateItemUserData(ITEM, IDENTITY_A.userId, match { it.playbackPositionTicks == POSITION })
            }
            serverNow().playbackPositionTicks shouldBe POSITION
            val settled = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            settled.playbackPositionTicks shouldBe POSITION
            settled.toBeSynced shouldBe false
        }

    /** (c) A sender run signalled for a row a drain then settled finds nothing owed and sends nothing. */
    @Test
    fun `a run signalled for a row the drain has since settled sends nothing`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPosition(OTHER_ITEM.toString(), POSITION)
            clock.now = NOW.plusSeconds(1)
            repository.setFavorite(ITEM.toString(), favorite = true)
            connection.value = ConnectionState.ONLINE
            val otherFetched = CompletableDeferred<Unit>()
            coEvery { userLibraryApi.getItem(OTHER_ITEM, IDENTITY_A.userId) } coAnswers {
                otherFetched.await()
                item(serverNow(itemId = OTHER_ITEM), OTHER_ITEM)
            }

            // The drain has listed both rows and waits on the first; a tick on the second asks for a run.
            val drain = async { syncer.sync(IDENTITY_A) }
            runCurrent()
            clock.now = NOW.plusSeconds(2)
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            otherFetched.complete(Unit)
            advanceUntilIdle()

            drain.await() shouldBe SyncOutcome.DRAINED
            coVerify(exactly = 1) { userLibraryApi.getItem(ITEM, IDENTITY_A.userId) }
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) }
            coVerify(exactly = 1) { itemsApi.updateItemUserData(ITEM, IDENTITY_A.userId, any()) }
            serverNow().playbackPositionTicks shouldBe THIRTY_MINUTES
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
        }

    // ---- request volume -------------------------------------------------------------------------------

    @Test
    fun `playback ticks cost one request each once the server's state is known`() =
        runTest {
            repeat(TICKS) { tick ->
                clock.now = NOW.plusSeconds(TICK_SECONDS * tick)
                repository.setPosition(ITEM.toString(), POSITION + tick)
            }

            coVerify(exactly = 1) { userLibraryApi.getItem(any(), any()) }
            coVerify(exactly = TICKS) { itemsApi.updateItemUserData(ITEM, IDENTITY_A.userId, any()) }
            coVerify(exactly = 0) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.markFavoriteItem(any(), any()) }
            serverNow().playbackPositionTicks shouldBe POSITION + TICKS - 1
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
        }

    @Test
    fun `a tick written offline is checked against the server, and a later play elsewhere keeps its position`() =
        runTest {
            repository.setPosition(ITEM.toString(), POSITION)
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            clock.now = NOW.plusSeconds(TICK_SECONDS)
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            serverHolds(serverData(lastPlayed = NOW.plusSeconds(3_600), position = NINETY_MINUTES))
            clock.now = NOW.plusSeconds(7_200)
            connection.value = ConnectionState.ONLINE

            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 2) { userLibraryApi.getItem(any(), any()) }
            coVerify(exactly = 0) {
                itemsApi.updateItemUserData(
                    ITEM,
                    IDENTITY_A.userId,
                    match { it.playbackPositionTicks == THIRTY_MINUTES },
                )
            }
            serverNow().playbackPositionTicks shouldBe NINETY_MINUTES
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().playbackPositionTicks shouldBe NINETY_MINUTES
        }

    @Test
    fun `a tick written before the server went unreachable is checked against it when it answers again`() =
        runTest {
            repository.setPosition(ITEM.toString(), POSITION)
            clock.now = NOW.plusSeconds(TICK_SECONDS)
            coEvery { itemsApi.updateItemUserData(any(), any(), any()) } throws IOException("unreachable")
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            coEvery { itemsApi.updateItemUserData(any(), any(), any()) } returns userDataResponse()
            serverHolds(serverData(lastPlayed = NOW.plusSeconds(TICK_SECONDS + 1), position = NINETY_MINUTES))
            clock.now = NOW.plusSeconds(TICK_SECONDS * 2)

            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 2) { userLibraryApi.getItem(any(), any()) }
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().playbackPositionTicks shouldBe NINETY_MINUTES
        }

    @Test
    fun `an online heart or watched tap is sent through its own endpoint alone, with no fetch`() =
        runTest {
            clock.now = NOW.plusSeconds(1)
            repository.setFavorite(ITEM.toString(), favorite = true)
            clock.now = NOW.plusSeconds(2)
            repository.setPlayed(OTHER_ITEM.toString(), played = true)

            coVerify(exactly = 0) { userLibraryApi.getItem(any(), any()) }
            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) }
            coVerify(exactly = 1) { playStateApi.markPlayedItem(OTHER_ITEM, IDENTITY_A.userId, any()) }
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
            rows.row(OTHER_ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
        }

    @Test
    fun `a batch marked watched online costs one request per item and announces the played states once sent`() =
        runTest {
            val items = List(BATCH) { index -> CacheFixtures.uuid(100 + index) }
            eventBus.synced.test {
                items.forEachIndexed { index, item ->
                    clock.now = NOW.plusSeconds(1L + index)
                    repository.setPlayed(item.toString(), played = true)
                }

                val announced = mutableSetOf<String>()
                while (announced.size < BATCH) announced += awaitItem().playedItemIds
                announced shouldBe items.map { it.toString() }.toSet()
                cancelAndIgnoreRemainingEvents()
            }
            coVerify(exactly = BATCH) { playStateApi.markPlayedItem(any(), any(), any()) }
            coVerify(exactly = 0) { userLibraryApi.getItem(any(), any()) }
            coVerify(exactly = 0) { itemsApi.updateItemUserData(any(), any(), any()) }
        }

    @Test
    fun `a position settles as a position, never as a played state`() =
        runTest {
            eventBus.synced.test {
                repository.setPosition(ITEM.toString(), POSITION)

                val synced = awaitItem()
                synced.positionItemIds shouldBe setOf(ITEM.toString())
                synced.playedItemIds shouldBe emptySet()
                synced.userId shouldBe IDENTITY_A.userId
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a write that only reached the device announces nothing`() =
        runTest {
            eventBus.synced.test {
                connection.value = ConnectionState.OFFLINE_NO_NETWORK
                repository.setPlayed(ITEM.toString(), played = true)

                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a tick on a row that also owes a heart fetches the server's state`() =
        runTest {
            repository.setPosition(ITEM.toString(), POSITION)
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            clock.now = NOW.plusSeconds(TICK_SECONDS)
            repository.setFavorite(ITEM.toString(), favorite = true)
            connection.value = ConnectionState.ONLINE
            clock.now = NOW.plusSeconds(TICK_SECONDS * 2)

            repository.setPosition(ITEM.toString(), POSITION + 1)

            coVerify(exactly = 2) { userLibraryApi.getItem(any(), any()) }
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) }
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
        }

    // ---- what an unfetched push may carry ------------------------------------------------------------

    @Test
    fun `a first tick never sends the favourite or played state it did not change`() =
        runTest {
            // A listing snapshot, older than the heart and the watched mark made on another client since.
            rows.upsert(
                UserDataEntity(
                    itemId = ITEM,
                    userId = IDENTITY_A.userId,
                    serverId = IDENTITY_A.serverId,
                    updatedAt = NOW.minusSeconds(3_600),
                ),
            )
            serverHolds(serverData(isFavorite = true, played = true, lastPlayed = NOW.minusSeconds(60)))
            clock.now = NOW.plusSeconds(TICK_SECONDS)

            repository.setPosition(ITEM.toString(), POSITION)

            coVerify(exactly = 0) { userLibraryApi.getItem(any(), any()) }
            coVerify(exactly = 1) {
                itemsApi.updateItemUserData(
                    ITEM,
                    IDENTITY_A.userId,
                    match {
                        it.played == null &&
                            it.isFavorite == null &&
                            it.playbackPositionTicks == POSITION &&
                            it.lastPlayedDate != null
                    },
                )
            }
            serverNow().isFavorite shouldBe true
            serverNow().played shouldBe true
            serverNow().playbackPositionTicks shouldBe POSITION
        }

    // ---- the server not there for a while ------------------------------------------------------------

    @Test
    fun `a minute of 502s during playback parks nothing, and the heart goes out once the server is back`() =
        runTest {
            val gateway = InvalidStatusException(status = 502)
            coEvery { userLibraryApi.getItem(any(), any()) } throws gateway
            coEvery { userLibraryApi.markFavoriteItem(any(), any()) } throws gateway
            coEvery { itemsApi.updateItemUserData(any(), any(), any()) } throws gateway
            repository.setFavorite(ITEM.toString(), favorite = true)
            repeat(MINUTE_OF_TICKS) { tick ->
                clock.now = NOW.plusSeconds(TICK_SECONDS * (tick + 1))
                repository.setPosition(ITEM.toString(), POSITION + tick)
            }

            val waiting = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            waiting.toBeSynced shouldBe true
            waiting.syncFailures shouldBe 0
            waiting.syncRetryAfter shouldBe null

            stubEndpoints()
            clock.now = NOW.plusSeconds(TICK_SECONDS * (MINUTE_OF_TICKS + 1))
            repository.setPosition(ITEM.toString(), POSITION + MINUTE_OF_TICKS)

            serverNow().isFavorite shouldBe true
            serverNow().playbackPositionTicks shouldBe POSITION + MINUTE_OF_TICKS
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
        }

    // ---- a stop the server already applied -----------------------------------------------------------

    @Test
    fun `a stop past the server's resume threshold is not undone by the position it carried`() =
        runTest {
            repository.setPosition(ITEM.toString(), THIRTY_MINUTES)
            // The stop report at 95 %: the server marked it watched and cleared the resume point.
            serverHolds(serverData(played = true, lastPlayed = NOW.plusSeconds(1)))
            clock.now = NOW.plusSeconds(TICK_SECONDS)

            repository.setReportedPosition(ITEM.toString(), NINETY_MINUTES)
            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.NOTHING_PENDING

            coVerify(exactly = 1) { itemsApi.updateItemUserData(any(), any(), any()) }
            serverNow().played shouldBe true
            serverNow().playbackPositionTicks shouldBe 0L
            rows.row(ITEM, IDENTITY_A).shouldNotBeNull().toBeSynced shouldBe false
        }

    @Test
    fun `a stop made offline still owes its position, the only record of it`() =
        runTest {
            connection.value = ConnectionState.OFFLINE_NO_NETWORK
            repository.setPosition(ITEM.toString(), NINETY_MINUTES)
            connection.value = ConnectionState.ONLINE

            syncer.sync(IDENTITY_A) shouldBe SyncOutcome.DRAINED

            serverNow().playbackPositionTicks shouldBe NINETY_MINUTES
        }

    // ---- helpers -------------------------------------------------------------------------------------

    /** Records the full-state and heart calls, keeping the server's state. */
    private fun recordSends(): List<String> {
        val sent = mutableListOf<String>()
        coEvery { itemsApi.updateItemUserData(ITEM, IDENTITY_A.userId, any()) } coAnswers {
            val state = thirdArg<UpdateUserItemDataDto>()
            sent += "full state, favourite=${state.isFavorite}"
            serverHolds(
                serverNow().copy(
                    isFavorite = state.isFavorite ?: false,
                    playbackPositionTicks = state.playbackPositionTicks ?: 0L,
                ),
            )
            userDataResponse()
        }
        coEvery { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) } coAnswers {
            sent += "heart"
            serverHolds(serverNow().copy(isFavorite = true))
            userDataResponse()
        }
        return sent
    }

    /**
     * Records each favourite call, keeping the server's state: the first waits for [firstOut], the second for
     * [secondOut] when given, the [failing]th fails.
     */
    private fun favouriteCalls(
        firstOut: CompletableDeferred<Unit>,
        failing: Int?,
        secondOut: CompletableDeferred<Unit>? = null,
    ): List<String> {
        val sent = mutableListOf<String>()
        coEvery { userLibraryApi.markFavoriteItem(ITEM, IDENTITY_A.userId) } coAnswers {
            sent += "heart"
            val nth = sent.size
            if (nth == 1) firstOut.await()
            if (nth == 2) secondOut?.await()
            if (nth == failing) throw IOException("lost")
            serverHolds(serverNow().copy(isFavorite = true))
            userDataResponse()
        }
        coEvery { userLibraryApi.unmarkFavoriteItem(ITEM, IDENTITY_A.userId) } coAnswers {
            sent += "unheart"
            serverHolds(serverNow().copy(isFavorite = false))
            userDataResponse()
        }
        return sent
    }

    /** As [favouriteCalls], for the played endpoints. */
    private fun playedCalls(
        firstOut: CompletableDeferred<Unit>,
        failing: Int?,
        secondOut: CompletableDeferred<Unit>? = null,
    ): List<String> {
        val sent = mutableListOf<String>()
        coEvery { playStateApi.markPlayedItem(ITEM, IDENTITY_A.userId, any()) } coAnswers {
            sent += "watched"
            val nth = sent.size
            if (nth == 1) firstOut.await()
            if (nth == 2) secondOut?.await()
            if (nth == failing) throw IOException("lost")
            serverHolds(serverNow().copy(played = true, playbackPositionTicks = 0L, lastPlayedDate = thirdArg()))
            userDataResponse()
        }
        coEvery { playStateApi.markUnplayedItem(ITEM, IDENTITY_A.userId) } coAnswers {
            sent += "unwatched"
            serverHolds(serverNow().copy(played = false))
            userDataResponse()
        }
        return sent
    }

    private fun TestScope.tapHeart(
        favorite: Boolean,
        at: Instant,
    ) {
        clock.now = at
        launch { repository.setFavorite(ITEM.toString(), favorite) }
        runCurrent()
    }

    private fun TestScope.tapWatched(
        played: Boolean,
        at: Instant,
    ) {
        clock.now = at
        launch { repository.setPlayed(ITEM.toString(), played) }
        runCurrent()
    }

    private companion object {
        const val TICKS = 10
        const val BATCH = 40
        const val MINUTE_OF_TICKS = 12
        const val TICK_SECONDS = 5L
    }
}
