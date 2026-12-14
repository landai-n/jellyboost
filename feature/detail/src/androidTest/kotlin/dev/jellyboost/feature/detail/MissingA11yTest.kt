package dev.jellyboost.feature.detail

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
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
}
