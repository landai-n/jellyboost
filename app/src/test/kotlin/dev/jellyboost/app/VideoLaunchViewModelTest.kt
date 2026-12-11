package dev.jellyboost.app

import app.cash.turbine.test
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.Routes
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.syncplay.SyncPlayGroupHandle
import dev.jellyboost.core.common.syncplay.SyncPlaySession
import dev.jellyboost.data.JellyfinRepository
import dev.jellyboost.feature.detail.VideoPlayLauncher
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

/**
 * The Downloads tab and the home hero hand their video taps here. The device walk of 2026-12-11 found
 * the Downloads row opening a solo player while in a group — transport routed to the group, nothing
 * queued for it, a Play button that only ever sent `Unpause`.
 */
class VideoLaunchViewModelTest {
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    private val activeGroup = MutableStateFlow<SyncPlayGroupHandle?>(null)
    private val session =
        mockk<SyncPlaySession>(relaxed = true) {
            every { activeGroup } returns this@VideoLaunchViewModelTest.activeGroup
            coEvery { playForGroup(any(), any()) } returns true
        }
    private val repository = mockk<JellyfinRepository>()
    private val viewModel = VideoLaunchViewModel(VideoPlayLauncher(repository, session))

    @Test
    fun `a downloaded episode with no group opens the player exactly as before`() =
        runTest {
            viewModel.openPlayer.test {
                viewModel.play(EPISODE_2, RESUME_TICKS, episode(EPISODE_2))

                awaitItem() shouldBe Routes.Player(itemId = EPISODE_2, startPositionTicks = RESUME_TICKS)
            }
            coVerify(exactly = 0) { session.playForGroup(any(), any()) }
            confirmVerified(repository)
        }

    @Test
    fun `a row whose cached item was wiped still opens with no group, without asking the server`() =
        runTest {
            // Offline is the common case here, and offline there is no group to ask about.
            viewModel.openPlayer.test {
                viewModel.play(EPISODE_2, 0L, item = null)

                awaitItem() shouldBe Routes.Player(itemId = EPISODE_2)
            }
            confirmVerified(repository)
        }

    @Test
    fun `a downloaded episode in a group is played for the group and opens nothing here`() =
        runTest {
            activeGroup.value = SyncPlayGroupHandle(id = "group-1", name = "Film night", participantCount = 2)
            coEvery { repository.getSeriesEpisodes(SERIES_ID) } returns
                AppResult.Success(listOf(episode(EPISODE_1), episode(EPISODE_2), episode(EPISODE_3)))

            viewModel.groupPlayRequested.test {
                viewModel.play(EPISODE_2, RESUME_TICKS, episode(EPISODE_2))

                awaitItem()
            }
            coVerify(exactly = 1) { session.playForGroup(listOf(EPISODE_2, EPISODE_3), RESUME_TICKS) }
            // The player is opened by the group's answer (`SyncPlayLaunchEffect`), not by this tap.
            viewModel.openPlayer.test { expectNoEvents() }
        }

    @Test
    fun `a group play the server never got says so, and opens nothing`() =
        runTest {
            activeGroup.value = SyncPlayGroupHandle(id = "group-1", name = "Film night", participantCount = 2)
            coEvery { session.playForGroup(any(), any()) } returns false
            coEvery { repository.getSeriesEpisodes(SERIES_ID) } returns AppResult.Success(listOf(episode(EPISODE_2)))

            viewModel.groupPlayRefused.test {
                viewModel.play(EPISODE_2, RESUME_TICKS, episode(EPISODE_2))

                awaitItem()
            }
            viewModel.groupPlayRequested.test { expectNoEvents() }
            viewModel.openPlayer.test { expectNoEvents() }
        }

    private fun episode(id: String) =
        JellyfinItem(id = id, name = "Episode $id", type = ItemType.EPISODE, seriesId = SERIES_ID)

    private companion object {
        const val SERIES_ID = "series-1"
        const val EPISODE_1 = "episode-1"
        const val EPISODE_2 = "episode-2"
        const val EPISODE_3 = "episode-3"

        /** Jellyfin ticks — 90 seconds in. */
        const val RESUME_TICKS = 900_000_000L
    }
}
