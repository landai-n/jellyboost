package dev.jellyboost.data.userdata

import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.data.cache.CacheFixtures.IDENTITY_A
import dev.jellyboost.data.cache.CacheFixtures.NOW
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.junit.jupiter.api.Test

/**
 * What one sender may send and when it gives up on a row: an unfetched push's body, the server gone for a while,
 * a row refused over and over, and a stop the server already applied — through the real write path, the real
 * sender and a server that keeps what it is sent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class UserDataSenderLimitsScenarioTest : UserDataSenderHarness() {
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
    fun `a write starts a refused row's streak afresh, so an old streak never rests it in seconds`() =
        runTest {
            // Two refused runs from an earlier streak, the first two hours ago.
            rows.upsert(
                UserDataEntity(
                    itemId = ITEM,
                    userId = IDENTITY_A.userId,
                    serverId = IDENTITY_A.serverId,
                    toBeSynced = true,
                    dirtyFields = UserDataEntity.FAVORITE,
                    isFavorite = true,
                    favoriteChangedAt = NOW.minusSeconds(7_200),
                    updatedAt = NOW.minusSeconds(7_200),
                    syncFailures = 2,
                    syncFailingSince = NOW.minusSeconds(7_200),
                ),
            )
            coEvery { userLibraryApi.getItem(any(), any()) } throws InvalidStatusException(status = 500)

            repository.setFavorite(ITEM.toString(), favorite = false)
            repeat(2) { run ->
                clock.now = NOW.plusSeconds(TICK_SECONDS * (run + 1))
                syncer.sync(IDENTITY_A) shouldBe SyncOutcome.RETRY
            }

            val refused = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            refused.syncFailures shouldBe 3
            refused.syncFailingSince shouldBe NOW
            refused.syncRetryAfter shouldBe null
        }

    @Test
    fun `a position a stop report carried starts the streak afresh too`() =
        runTest {
            rows.upsert(
                UserDataEntity(
                    itemId = ITEM,
                    userId = IDENTITY_A.userId,
                    serverId = IDENTITY_A.serverId,
                    toBeSynced = true,
                    dirtyFields = UserDataEntity.FAVORITE,
                    isFavorite = true,
                    favoriteChangedAt = NOW.minusSeconds(7_200),
                    updatedAt = NOW.minusSeconds(7_200),
                    syncFailures = 2,
                    syncFailingSince = NOW.minusSeconds(7_200),
                ),
            )

            repository.setReportedPosition(ITEM.toString(), POSITION)

            val written = rows.row(ITEM, IDENTITY_A).shouldNotBeNull()
            written.syncFailures shouldBe 0
            written.syncFailingSince shouldBe null
            written.syncRetryAfter shouldBe null
        }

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

    private companion object {
        const val TICK_SECONDS = 5L
        const val MINUTE_OF_TICKS = 12
    }
}
