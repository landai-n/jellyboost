package dev.jellyboost.feature.detail

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.ui.theme.JellyfinTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Another server's download page, its actions built as the screen builds them: an absent action is no node at
 * all, not a disabled one.
 */
@RunWith(AndroidJUnit4::class)
class ForeignDetailActionsTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun watchedAndRemoveStayAndDownloadIsAbsent() {
        setContent()

        action(R.string.detail_mark_watched).assertExists()
        action(R.string.detail_download_remove).assertExists()
        action(R.string.detail_download).assertDoesNotExist()
    }

    @Test
    fun noDownloadButtonWithoutAFinishedDownload() {
        setContent(downloadState = DownloadState.Queued)

        action(R.string.detail_download_remove).assertDoesNotExist()
        action(R.string.detail_download).assertDoesNotExist()
        // No finished download, no row to name the account a watched state would be written for.
        action(R.string.detail_mark_watched).assertDoesNotExist()
    }

    @Test
    fun aForeignSeasonOffersNoWatchedOrFavourite() {
        setContent(item = SEASON, episodes = listOf(EPISODE))

        action(R.string.detail_mark_watched).assertDoesNotExist()
        action(R.string.detail_add_favorite).assertDoesNotExist()
    }

    @Test
    fun aForeignSeasonsEpisodesHaveNoLongClickAction() {
        setContent(downloadState = DownloadState.Queued, item = SEASON, episodes = listOf(EPISODE))

        val title = EPISODE.name
        rule.onNode(hasScrollAction()).performScrollToNode(hasText(title, substring = true))
        rule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
            .assertCountEquals(0)
    }

    /** Compact draws icon buttons named by their description, wide a labelled pill for the download. */
    private fun action(label: Int): SemanticsNodeInteraction {
        val text = rule.activity.getString(label)
        return rule.onNode(hasContentDescription(text).or(hasText(text)))
    }

    private fun setContent(
        downloadState: DownloadState = DownloadState.Downloaded,
        item: JellyfinItem = MOVIE,
        episodes: List<JellyfinItem> = emptyList(),
    ) {
        val state =
            ItemDetailUiState(
                isLoading = false,
                item = item,
                episodes = episodes,
                downloadState = downloadState,
                ownerServerId = OWNER,
            )
        rule.setContent {
            JellyfinTheme {
                ItemDetailContent(
                    state = state,
                    onRetry = {},
                    onItemClick = {},
                    onPlay = {},
                    actions =
                        foreignActions(
                            state = state,
                            onPlay = {},
                            onDownload = {},
                            onToggleWatched = {},
                            onToggleFavorite = {},
                        ),
                )
            }
        }
    }

    private companion object {
        const val OWNER = "11111111-1111-1111-1111-111111111111"
        val MOVIE = JellyfinItem(id = "movie-1", name = "Arrival", type = ItemType.MOVIE)
        val SEASON = JellyfinItem(id = "season-1", name = "Season 1", type = ItemType.SEASON, seriesId = "series-1")
        val EPISODE =
            JellyfinItem(
                id = "episode-1",
                name = "The Original",
                type = ItemType.EPISODE,
                seriesId = "series-1",
                seasonId = "season-1",
            )
    }
}
