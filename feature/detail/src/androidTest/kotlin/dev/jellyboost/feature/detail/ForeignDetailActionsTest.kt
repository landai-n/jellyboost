package dev.jellyboost.feature.detail

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.ui.theme.JellyfinTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Another server's download page: an absent action is no node at all, not a disabled one. */
@RunWith(AndroidJUnit4::class)
class ForeignDetailActionsTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun watchedFavouriteAndDownloadAreAbsentAndRemoveStays() {
        setContent(onDownload = {})

        action(R.string.detail_mark_watched).assertDoesNotExist()
        action(R.string.detail_add_favorite).assertDoesNotExist()
        action(R.string.detail_download_remove).assertExists()
    }

    @Test
    fun noDownloadButtonWithoutAFinishedDownload() {
        setContent(onDownload = null)

        action(R.string.detail_download_remove).assertDoesNotExist()
        action(R.string.detail_download).assertDoesNotExist()
    }

    /** Compact draws icon buttons named by their description, wide a labelled pill for the download. */
    private fun action(label: Int): SemanticsNodeInteraction {
        val text = rule.activity.getString(label)
        return rule.onNode(hasContentDescription(text).or(hasText(text)))
    }

    private fun setContent(onDownload: (() -> Unit)?) {
        rule.setContent {
            JellyfinTheme {
                ItemDetailContent(
                    state =
                        ItemDetailUiState(
                            isLoading = false,
                            item = MOVIE,
                            downloadState = DownloadState.Downloaded,
                            ownerServerId = OWNER,
                        ),
                    onRetry = {},
                    onItemClick = {},
                    onPlay = {},
                    actions =
                        DetailActionHandlers(
                            onPlay = {},
                            onDownload = onDownload,
                            onToggleWatched = null,
                            onToggleFavorite = null,
                        ),
                )
            }
        }
    }

    private companion object {
        const val OWNER = "11111111-1111-1111-1111-111111111111"
        val MOVIE = JellyfinItem(id = "movie-1", name = "Arrival", type = ItemType.MOVIE)
    }
}
