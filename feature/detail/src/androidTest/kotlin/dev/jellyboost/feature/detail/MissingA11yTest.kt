package dev.jellyboost.feature.detail

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.ui.theme.JellyfinTheme
import dev.jellyboost.feature.detail.missing.EpisodeEntry
import dev.jellyboost.feature.detail.missing.MissingBadge
import dev.jellyboost.feature.detail.missing.MissingEpisodeRow
import dev.jellyboost.feature.detail.missing.MissingHeader
import dev.jellyboost.feature.detail.missing.MissingHeaderBar
import dev.jellyboost.feature.detail.missing.SeasonCard
import dev.jellyboost.feature.detail.missing.SeasonPlaceholderCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The greyed season cards and episode rows: one stop that says what is missing, Request a stop of its own that
 * names the episode, a download's progress as a range, and every case clean under ATF. Device-only.
 */
@RunWith(AndroidJUnit4::class)
class MissingA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val checks by lazy { DetailAccessibilityChecks(rule) }

    @Before
    fun enableAccessibilityChecks() {
        checks.install()
    }

    private fun episode(
        requestable: Boolean,
        badge: MissingBadge? = null,
        progress: Float? = null,
    ) = EpisodeEntry.Placeholder(
        season = 2,
        episode = 3,
        name = "Chestnut",
        airDate = null,
        upcoming = false,
        requestable = requestable,
        badge = badge,
        progress = progress,
        inFlight = false,
    )

    @Test
    fun aRequestableEpisodeHasRequestAsItsOnlyStopAndItNamesTheEpisode() {
        val requested = mutableListOf<Pair<Int, Int>>()
        rule.setContent {
            JellyfinTheme {
                MissingEpisodeRow(entry = episode(requestable = true), strip = false, onRequest = { s, e ->
                    requested +=
                        s to e
                })
            }
        }

        rule.onAllNodes(hasClickAction()).assertCountEquals(1)
        rule
            .onNodeWithContentDescription(
                rule.activity.getString(R.string.detail_missing_request_spoken, 3, "Chestnut"),
            ).performClick()
        rule.waitForIdle()
        assertEquals(listOf(2 to 3), requested)
        checks.assertClean()
    }

    @Test
    fun aDownloadingEpisodeSaysItsProgress() {
        rule.setContent {
            JellyfinTheme {
                MissingEpisodeRow(
                    entry = episode(requestable = false, badge = MissingBadge.Downloading(40), progress = 0.4f),
                    strip = true,
                    onRequest = { _, _ -> },
                )
            }
        }
        val ranged =
            rule
                .onAllNodes(
                    androidx.compose.ui.test.SemanticsMatcher
                        .keyIsDefined(SemanticsProperties.ProgressBarRangeInfo),
                ).fetchSemanticsNodes()
        assertNotNull(ranged.singleOrNull()?.config?.getOrNull(SemanticsProperties.ProgressBarRangeInfo))
        checks.assertClean()
    }

    @Test
    fun aPlaceholderSeasonCardIsOneStopAndTheHeaderBarIsClean() {
        val asked = mutableListOf<Int>()
        rule.setContent {
            JellyfinTheme {
                androidx.compose.foundation.layout.Column {
                    SeasonPlaceholderCard(
                        card =
                            SeasonCard.Placeholder(
                                seasonNumber = 3,
                                name = null,
                                episodeCount = 10,
                                badge = MissingBadge.Missing,
                                requestable = true,
                                inFlight = false,
                            ),
                        onRequest = { asked += it },
                    )
                    MissingHeaderBar(
                        header = MissingHeader(count = 2, wholeSeason = false, inFlight = false),
                        onRequestAll = {},
                        onRequestSeason = {},
                    )
                }
            }
        }

        rule.onAllNodes(hasClickAction()).assertCountEquals(2)
        checks.assertClean()
    }

    @Test
    fun theTextKeepsItsWidthBesideRequestInTheStripAndTheStackedCard() {
        val requestable = episode(requestable = true)
        val playBuild = episode(requestable = false, badge = MissingBadge.Missing)
        val layout = mutableStateOf(true to requestable)
        rule.setContent {
            JellyfinTheme {
                // A phone-wide column for the stacked card; the strip card has its own width.
                Box(modifier = Modifier.width(PHONE_WIDTH)) {
                    MissingEpisodeRow(entry = layout.value.second, strip = layout.value.first, onRequest = { _, _ -> })
                }
            }
        }

        val title = rule.activity.getString(R.string.detail_missing_episode_title, 3, "Chestnut")
        for (case in listOf(true to requestable, false to requestable, true to playBuild, false to playBuild)) {
            layout.value = case
            rule.waitForIdle()
            rule.onNode(hasContentDescription(title, substring = true)).assertWidthIsAtLeast(MIN_TEXT_WIDTH)
            checks.assertClean()
        }
    }

    private companion object {
        val PHONE_WIDTH = 360.dp

        /** The text column must keep room for a title: the Request button once squeezed it to nothing. */
        val MIN_TEXT_WIDTH = 96.dp
    }
}
