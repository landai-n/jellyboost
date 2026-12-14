package dev.jellyboost.data.userdata

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException
import java.time.Duration
import java.util.UUID

/**
 * Which failures end a run and which belong to one row: the server not there (unreachable, or a gateway or
 * overload status), or the session refused, fails every row alike; an error the server answers about one item is
 * that row's, and never holds back the rest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class UserDataSyncerFailureTest : UserDataSyncerFixture() {
    @Test
    fun `a server error on one row goes on to the rows behind it, and the run is retried`() =
        runTest {
            pending(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
            serverUserData(lastPlayedDate = null)
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 500)

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 1) { userLibraryApi.getItem(otherItemUuid, userId) }
            stored.getValue(otherItemUuid to userId).toBeSynced shouldBe false
            val kept = stored.getValue(itemUuid to userId)
            kept.toBeSynced shouldBe true
            kept.syncFailures shouldBe 1
        }

    @Test
    fun `a row the server always refuses never holds back the rows behind it, and rests after half an hour`() =
        runTest {
            val behind = row(itemId = otherItemUuid, lastPlayedDate = now, updatedAt = now.plusSeconds(1))
            pending(row(lastPlayedDate = now), behind)
            // Listed as the statements leave the rows, run after run.
            coEvery { userDataDao.getPendingSync(serverId, userId) } answers {
                stored.values.filter { it.toBeSynced }.sortedBy { it.updatedAt }
            }
            serverUserData(lastPlayedDate = null)
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 500)

            repeat(3) { run ->
                clock.now = now.plus(Duration.ofMinutes(20L * run))
                syncer.sync(identity) shouldBe SyncOutcome.RETRY
                // Written again behind the refused row before every run.
                stored[otherItemUuid to userId] = behind
            }
            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 3) { userLibraryApi.getItem(itemUuid, userId) }
            coVerify(exactly = 4) { userLibraryApi.getItem(otherItemUuid, userId) }
            val resting = stored.getValue(itemUuid to userId)
            resting.toBeSynced shouldBe true
            resting.syncFailures shouldBe 3
            resting.syncFailingSince shouldBe now
            resting.syncRetryAfter shouldBe now.plus(Duration.ofMinutes(40)).plus(Duration.ofHours(6))
        }

    @Test
    fun `refusals crowded into a few seconds never rest the row, however many`() =
        runTest {
            pending(row(lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 500)

            repeat(12) { run ->
                clock.now = now.plusSeconds(5L * run)
                syncer.sync(identity) shouldBe SyncOutcome.RETRY
            }

            coVerify(exactly = 12) { userLibraryApi.getItem(itemUuid, userId) }
            val kept = stored.getValue(itemUuid to userId)
            kept.syncFailures shouldBe 12
            kept.syncRetryAfter shouldBe null
        }

    @ParameterizedTest
    @ValueSource(ints = [408, 429, 502, 503, 504])
    fun `a gateway or overload status stops the run like the server not being there, and counts against no row`(
        status: Int,
    ) = runTest {
        pending(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
        coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = status)

        syncer.sync(identity) shouldBe SyncOutcome.RETRY

        coVerify(exactly = 0) { userLibraryApi.getItem(otherItemUuid, any()) }
        stored.getValue(itemUuid to userId).syncFailures shouldBe 0
    }

    @Test
    fun `a row left alone is tried again once its retry time has passed`() =
        runTest {
            pending(row(lastPlayedDate = now).copy(syncFailures = 3, syncRetryAfter = now.minusSeconds(1)))
            serverUserData(lastPlayedDate = null)

            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 1) { userLibraryApi.getItem(itemUuid, userId) }
            val settled = stored.getValue(itemUuid to userId)
            settled.toBeSynced shouldBe false
            settled.syncFailures shouldBe 0
            settled.syncRetryAfter shouldBe null
        }

    @Test
    fun `a 403 counts against its row once another row of the run goes through`() =
        runTest {
            pending(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
            serverUserData(lastPlayedDate = null)
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 403)

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 1) { userLibraryApi.getItem(otherItemUuid, userId) }
            stored.getValue(itemUuid to userId).syncFailures shouldBe 1
        }

    @Test
    fun `two 403s before any row goes through, the session itself refused, count nothing and go last next time`() =
        runTest {
            val third = UUID.fromString("77777777-7777-7777-7777-777777777777")
            pending(
                row(lastPlayedDate = now),
                row(itemId = otherItemUuid, lastPlayedDate = now, updatedAt = now.plusSeconds(1)),
                row(itemId = third, lastPlayedDate = now, updatedAt = now.plusSeconds(2)),
            )
            coEvery { userDataDao.getPendingSync(serverId, userId) } answers {
                stored.values.filter { it.toBeSynced }.sortedBy { it.updatedAt }
            }
            serverUserData(lastPlayedDate = null)
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 403)
            coEvery { userLibraryApi.getItem(otherItemUuid, userId) } throws InvalidStatusException(status = 403)
            coEvery { userApi.getCurrentUser() } throws InvalidStatusException(status = 403)

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 0) { userLibraryApi.getItem(third, any()) }
            coVerify(exactly = 1) { userApi.getCurrentUser() }
            stored.getValue(itemUuid to userId).syncFailures shouldBe 0
            stored.getValue(otherItemUuid to userId).syncFailures shouldBe 0

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerifyOrder {
                userLibraryApi.getItem(third, userId)
                userLibraryApi.getItem(itemUuid, userId)
                userLibraryApi.getItem(otherItemUuid, userId)
            }
            stored.getValue(third to userId).toBeSynced shouldBe false
            stored.getValue(itemUuid to userId).syncFailures shouldBe 1
            stored.getValue(otherItemUuid to userId).syncFailures shouldBe 1
        }

    @Test
    fun `two 403s before any row goes through, the session still allowed, count against their rows`() =
        runTest {
            pending(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(any(), userId) } throws InvalidStatusException(status = 403)

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 1) { userApi.getCurrentUser() }
            stored.getValue(itemUuid to userId).syncFailures shouldBe 1
            stored.getValue(otherItemUuid to userId).syncFailures shouldBe 1
        }

    @Test
    fun `a lone 403 row is counted once the session proves allowed, and rests after the window`() =
        runTest {
            pending(row(lastPlayedDate = now))
            coEvery { userDataDao.getPendingSync(serverId, userId) } answers {
                stored.values.filter { it.toBeSynced }.sortedBy { it.updatedAt }
            }
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 403)

            repeat(3) { run ->
                clock.now = now.plus(Duration.ofMinutes(20L * run))
                syncer.sync(identity) shouldBe SyncOutcome.RETRY
            }
            syncer.sync(identity) shouldBe SyncOutcome.DRAINED

            coVerify(exactly = 3) { userLibraryApi.getItem(itemUuid, userId) }
            val resting = stored.getValue(itemUuid to userId)
            resting.toBeSynced shouldBe true
            resting.syncFailures shouldBe 3
            resting.syncRetryAfter shouldBe now.plus(Duration.ofMinutes(40)).plus(Duration.ofHours(6))
        }

    @Test
    fun `a lone 403 whose session check is refused counts nothing and stops the run`() =
        runTest {
            pending(row(lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 403)
            coEvery { userApi.getCurrentUser() } throws InvalidStatusException(status = 401)

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 1) { userApi.getCurrentUser() }
            stored.getValue(itemUuid to userId).syncFailures shouldBe 0
        }

    @Test
    fun `a 403 vouched for by an accepted row needs no session check`() =
        runTest {
            pending(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
            serverUserData(lastPlayedDate = null)
            coEvery { userLibraryApi.getItem(otherItemUuid, userId) } throws InvalidStatusException(status = 403)

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 0) { userApi.getCurrentUser() }
            stored.getValue(otherItemUuid to userId).syncFailures shouldBe 1
        }

    @Test
    fun `a 401 stops the run, since the session itself was refused, and counts against no row`() =
        runTest {
            pending(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 401)

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 0) { userLibraryApi.getItem(otherItemUuid, any()) }
            stored.getValue(itemUuid to userId).syncFailures shouldBe 0
        }

    @Test
    fun `a transport failure counts against no row`() =
        runTest {
            pending(row(lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws IOException("offline")

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            stored.getValue(itemUuid to userId).syncFailures shouldBe 0
        }

    @Test
    fun `a push the server refuses counts against the row like a refused read`() =
        runTest {
            pending(row(lastPlayedDate = now), row(itemId = otherItemUuid, lastPlayedDate = now))
            serverUserData(lastPlayedDate = null)
            coEvery { itemsApi.updateItemUserData(itemUuid, userId, any()) } throws InvalidStatusException(status = 400)

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            coVerify(exactly = 1) { itemsApi.updateItemUserData(otherItemUuid, userId, any()) }
            stored.getValue(itemUuid to userId).syncFailures shouldBe 1
            stored.getValue(otherItemUuid to userId).toBeSynced shouldBe false
        }
}
