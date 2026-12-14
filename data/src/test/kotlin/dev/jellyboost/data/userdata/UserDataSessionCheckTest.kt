package dev.jellyboost.data.userdata

import dev.jellyboost.core.database.entities.UserDataEntity
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.Response
import org.jellyfin.sdk.api.client.exception.InvalidStatusException
import org.jellyfin.sdk.model.api.UserDto
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.IOException
import java.util.UUID

/**
 * The `GET /Users/Me` a run makes when `403`s are all it saw: what each answer does to the refused rows, to the
 * rows behind them and to the online stretch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class UserDataSessionCheckTest : UserDataSyncerFixture() {
    @ParameterizedTest
    @ValueSource(ints = [UNAUTHORIZED, BAD_GATEWAY, TRANSPORT])
    fun `a session check that cannot go through starts the online stretch again`(answer: Int) =
        runTest {
            lonelyRefusalThen { failWith(answer) }

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            // Written inside the stretch the failed check ended: no longer vouched for, so it is fetched first.
            coVerify(exactly = 1) { userLibraryApi.getItem(otherItemUuid, userId) }
            // Never counted by the failed check; counted once, in the second run, after the heart vouched for it.
            stored.getValue(itemUuid to userId).syncFailures shouldBe 1
        }

    @Test
    fun `a session check the server accepts leaves the stretch as it was`() =
        runTest {
            lonelyRefusalThen { Response(content = mockk<UserDto>(), status = 200, headers = emptyMap()) }

            syncer.sync(identity) shouldBe SyncOutcome.RETRY

            // Still vouched for: the heart goes through its own endpoint, with no fetch.
            coVerify(exactly = 0) { userLibraryApi.getItem(otherItemUuid, any()) }
            coVerify(exactly = 1) { userLibraryApi.markFavoriteItem(otherItemUuid, userId) }
            stored.getValue(itemUuid to userId).syncFailures shouldBe 2
        }

    @Test
    fun `a switch during the session check voids it and ends the run as a switch, counting nothing`() =
        runTest {
            pending(row(lastPlayedDate = now))
            coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 403)
            coEvery { userApi.getCurrentUser() } answers {
                every { sessionGate.currentIdentity() } returns otherIdentity
                Response(content = mockk<UserDto>(), status = 200, headers = emptyMap())
            }

            // Like a row whose answer lands after a switch: no backoff of this account's is carried over.
            syncer.sync(identity) shouldBe SyncOutcome.IDENTITY_CHANGED

            coVerify(exactly = 1) { userApi.getCurrentUser() }
            stored.getValue(itemUuid to userId).syncFailures shouldBe 0
        }

    @ParameterizedTest
    @ValueSource(ints = [OK, UNAUTHORIZED])
    fun `two 403s in a row stop the run before a healthy row behind them, whatever the check, and it goes first next`(
        check: Int,
    ) = runTest {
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
        coEvery { userApi.getCurrentUser() } answers {
            if (check == OK) {
                Response(content = mockk<UserDto>(), status = 200, headers = emptyMap())
            } else {
                failWith(check)
            }
        }

        // The second 403 before any accepted row is what stops it; the check only decides what they count.
        syncer.sync(identity) shouldBe SyncOutcome.RETRY

        coVerify(exactly = 0) { userLibraryApi.getItem(third, any()) }
        stored.getValue(third to userId).toBeSynced shouldBe true

        syncer.sync(identity) shouldBe SyncOutcome.RETRY

        coVerify(exactly = 1) { userLibraryApi.getItem(third, userId) }
        stored.getValue(third to userId).toBeSynced shouldBe false
    }

    /**
     * A first run whose only row is refused with a `403` and whose session check answers [check], at ten seconds
     * in; then a heart written at five seconds, inside the stretch that started at [now], and a second run.
     */
    private suspend fun lonelyRefusalThen(check: () -> Response<UserDto>) {
        pending(row(lastPlayedDate = now))
        // Listed as the statements leave the rows, run after run.
        coEvery { userDataDao.getPendingSync(serverId, userId) } answers {
            stored.values.filter { it.toBeSynced }.sortedBy { it.updatedAt }
        }
        coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 403)
        coEvery { userApi.getCurrentUser() } answers { check() }
        clock.now = now.plusSeconds(10)
        syncer.sync(identity) shouldBe SyncOutcome.RETRY

        stored[otherItemUuid to userId] =
            row(itemId = otherItemUuid, isFavorite = true, updatedAt = now.plusSeconds(5))
                .copy(dirtyFields = UserDataEntity.FAVORITE, favoriteChangedAt = now.plusSeconds(5))
        serverUserData(lastPlayedDate = null)
        coEvery { userLibraryApi.getItem(itemUuid, userId) } throws InvalidStatusException(status = 403)
        clock.now = now.plusSeconds(20)
    }

    private fun failWith(answer: Int): Nothing =
        if (answer == TRANSPORT) throw IOException("unreachable") else throw InvalidStatusException(status = answer)

    private companion object {
        const val OK = 200
        const val UNAUTHORIZED = 401
        const val BAD_GATEWAY = 502

        /** Stands for a transport failure among the statuses. */
        const val TRANSPORT = 0
    }
}
