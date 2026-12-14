package dev.jellyboost.feature.downloads

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.ui.theme.JellyfinTheme
import dev.jellyboost.data.downloads.model.DownloadItem
import dev.jellyboost.data.downloads.model.DownloadKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Downloads tab's provenance surfaces: a group header's "From …" segment and a held queue row. */
@RunWith(AndroidJUnit4::class)
class MultiServerDownloadsTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun groupHeaderSpeaksItsSubtitleThenTheServerInOneNode() {
        rule.setContent {
            Themed {
                GroupHeader(
                    title = "Westworld",
                    kind = DownloadKind.SERIES,
                    itemCount = 2,
                    bytesOnDisk = 1_000L,
                    expanded = false,
                    onToggle = {},
                    subtitle = "Season 1",
                    serverName = "Lake house",
                )
            }
        }

        rule.onNode(hasText("Season 1 · From Lake house")).assertExists()
    }

    @Test
    fun groupHeaderWithNoSubtitleShowsTheServerAlone() {
        rule.setContent {
            Themed {
                GroupHeader(
                    title = "Rumours",
                    kind = DownloadKind.MUSIC,
                    itemCount = 2,
                    bytesOnDisk = 1_000L,
                    expanded = false,
                    onToggle = {},
                    serverName = "Lake house",
                )
            }
        }

        rule.onNode(hasText("From Lake house")).assertExists()
    }

    @Test
    fun heldRowSpeaksItsWaitingStatusCompact() = assertHeldRowSpeaks(compact = true)

    @Test
    fun heldRowSpeaksItsWaitingStatusWide() = assertHeldRowSpeaks(compact = false)

    private fun assertHeldRowSpeaks(compact: Boolean) {
        rule.setContent {
            Themed { QueueRow(held(), 0.4f, null, NO_ACTIONS, compact = compact) }
        }
        rule.onNode(hasContentDescription("Waiting for Lake house", substring = true)).assertExists()
    }

    private fun held(): DownloadItem =
        DownloadItem(
            itemId = "1",
            serverId = "other-server",
            title = "Arrival",
            seriesName = null,
            status = DownloadStatus.DOWNLOADING,
            bytesDownloaded = 400L,
            bytesTotal = 1_000L,
            bytesOnDisk = 0L,
            queuePosition = 0,
            foreign = true,
            serverName = "Lake house",
        )

    @Composable
    private fun Themed(content: @Composable () -> Unit) = JellyfinTheme(content = content)

    private companion object {
        val NO_ACTIONS =
            DownloadsActions(
                onMoveUp = { _, _ -> },
                onMoveDown = { _, _ -> },
                onPause = { _, _ -> },
                onResume = { _, _ -> },
                onDelete = { _, _ -> },
                onSelectTab = {},
                onToggleGroup = {},
            )
    }
}
