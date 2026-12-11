package dev.jellyboost.feature.detail

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.syncplay.SyncPlayGroupHandle
import dev.jellyboost.core.common.syncplay.SyncPlaySession
import dev.jellyboost.data.JellyfinRepository
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

/**
 * The shared decision every video entry point asks. The detail page's own group-play cases
 * (`ItemDetailGroupActionsTest`) run through this class too; these pin the cases only the surfaces
 * without an item of their own reach — a Downloads row whose cached item was wiped, above all.
 */
class VideoPlayLauncherTest {
    private val activeGroup = MutableStateFlow<SyncPlayGroupHandle?>(null)
    private val session =
        mockk<SyncPlaySession>(relaxed = true) {
            every { activeGroup } returns this@VideoPlayLauncherTest.activeGroup
            coEvery { playForGroup(any(), any()) } returns true
        }
    private val repository = mockk<JellyfinRepository>()
    private val launcher = VideoPlayLauncher(repository, session)

    @Test
    fun `with no group the caller opens the player and nobody else hears of it`() =
        runTest {
            launcher.launch(EPISODE_2, RESUME_TICKS, episode(EPISODE_2)) shouldBe VideoLaunch.OPEN_PLAYER

            coVerify(exactly = 0) { session.playForGroup(any(), any()) }
            // Offline with no group is the plain Downloads launch: it must not wait on the server.
            confirmVerified(repository)
        }

    @Test
    fun `in a group the play goes to the group, never to a local player`() =
        runTest {
            inAGroup()

            launcher.launch(MOVIE, RESUME_TICKS, movie()) shouldBe VideoLaunch.SENT_TO_GROUP

            coVerify(exactly = 1) { session.playForGroup(listOf(MOVIE), RESUME_TICKS) }
        }

    @Test
    fun `a group play that never reached the server is a refusal, not a request sent`() =
        runTest {
            inAGroup()
            coEvery { session.playForGroup(any(), any()) } returns false

            // Neither SENT_TO_GROUP (it was not) nor OPEN_PLAYER (a solo player in a group is the old bug).
            launcher.launch(MOVIE, RESUME_TICKS, movie()) shouldBe VideoLaunch.GROUP_REFUSED
        }

    @Test
    fun `an item the caller cannot describe is looked up, then expanded like any episode`() =
        runTest {
            // A Downloaded row whose item-cache row was wiped hands over the id alone.
            inAGroup()
            coEvery { repository.getItem(EPISODE_2) } returns AppResult.Success(episode(EPISODE_2))
            coEvery { repository.getSeriesEpisodes(SERIES_ID) } returns
                AppResult.Success(listOf(episode(EPISODE_1), episode(EPISODE_2), episode(EPISODE_3)))

            launcher.launch(EPISODE_2, RESUME_TICKS, item = null) shouldBe VideoLaunch.SENT_TO_GROUP

            coVerify(exactly = 1) { session.playForGroup(listOf(EPISODE_2, EPISODE_3), RESUME_TICKS) }
        }

    @Test
    fun `an item that cannot be looked up still goes to the group, on its own`() =
        runTest {
            inAGroup()
            coEvery { repository.getItem(EPISODE_2) } returns AppResult.Failure(AppError.Network())

            launcher.launch(EPISODE_2, 0L, item = null) shouldBe VideoLaunch.SENT_TO_GROUP

            coVerify(exactly = 1) { session.playForGroup(listOf(EPISODE_2), 0L) }
        }

    @Test
    fun `a caller's own copy of the item spares the lookup`() =
        runTest {
            inAGroup()

            launcher.launch(MOVIE, 0L, movie())

            coVerify(exactly = 0) { repository.getItem(any()) }
        }

    @Test
    fun `something no group queue can hold opens here, even in a group`() =
        runTest {
            inAGroup()
            val folder = JellyfinItem(id = FOLDER, name = "Extras", type = ItemType.FOLDER)

            launcher.launch(FOLDER, 0L, folder) shouldBe VideoLaunch.OPEN_PLAYER

            coVerify(exactly = 0) { session.playForGroup(any(), any()) }
        }

    private fun inAGroup() {
        activeGroup.value = SyncPlayGroupHandle(id = "group-1", name = "Film night", participantCount = 2)
    }

    private fun movie() = JellyfinItem(id = MOVIE, name = "Arrival", type = ItemType.MOVIE)

    private fun episode(id: String) =
        JellyfinItem(id = id, name = "Episode $id", type = ItemType.EPISODE, seriesId = SERIES_ID)

    private companion object {
        const val MOVIE = "movie-1"
        const val FOLDER = "folder-1"
        const val SERIES_ID = "series-1"
        const val EPISODE_1 = "episode-1"
        const val EPISODE_2 = "episode-2"
        const val EPISODE_3 = "episode-3"

        /** Jellyfin ticks — 90 seconds in. */
        const val RESUME_TICKS = 900_000_000L
    }
}
