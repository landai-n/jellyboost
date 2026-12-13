package dev.jellyboost.core.ui.component

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.ui.R
import dev.jellyboost.core.ui.a11y.AccessibilityChecks
import dev.jellyboost.core.ui.theme.JellyfinTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The leaving card is one stop that says title, season or year, and countdown, with Keep it and ∞ as stops of
 * their own; the detail ∞ is a toggle with a spoken state; a panel line says its season and countdown and
 * announces a change. Device-only: Compose semantics are invisible to static lint.
 */
@RunWith(AndroidJUnit4::class)
class LeavingA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val checks by lazy { AccessibilityChecks(rule) }

    @Before
    fun enableAccessibilityChecks() {
        checks.install()
    }

    @Test
    fun theCardIsOneSentenceAndItsButtonsAreTheirOwnStops() {
        var opened = 0
        rule.setContent {
            JellyfinTheme {
                LeavingCard(model = CARD, nowEpochMillis = NOW, onOpen = { opened++ }, onKeep = {}, onKeepForever = {})
            }
        }

        val specials = rule.activity.getString(R.string.prune_specials)
        val tomorrow = rule.activity.getString(R.string.prune_leaves_tomorrow)
        rule.onAllNodes(hasClickAction()).assertCountEquals(3)
        rule.onAllNodes(hasContentDescription("$TITLE, $specials, $tomorrow")).assertCountEquals(1)
        // The drawn title and countdown are silent: the sentence already says them.
        rule.onAllNodesWithText(TITLE).assertCountEquals(0)
        rule.onNodeWithContentDescription("$TITLE, $specials, $tomorrow").performClick()
        rule.waitForIdle()
        assertEquals(1, opened)
        checks.assertClean()
    }

    @Test
    fun theToggleSaysWhetherTheTitleIsKeptAndAnnouncesTheChange() {
        val kept = mutableStateOf(false)
        rule.setContent {
            JellyfinTheme {
                KeepForeverToggle(
                    kept = kept.value,
                    busy = false,
                    online = true,
                    onToggle = { kept.value = !kept.value },
                )
            }
        }

        val label = rule.activity.getString(R.string.prune_keep_forever)
        val toggle = rule.onNodeWithContentDescription(label)
        toggle.performClick()
        rule.waitForIdle()

        val node = toggle.fetchSemanticsNode()
        assertEquals(Role.Switch, node.config.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.On, node.config.getOrNull(SemanticsProperties.ToggleableState))
        assertEquals(
            rule.activity.getString(R.string.prune_kept_forever),
            node.config.getOrNull(SemanticsProperties.StateDescription),
        )
        assertEquals(LiveRegionMode.Polite, node.config.getOrNull(SemanticsProperties.LiveRegion))
        checks.assertClean()
    }

    @Test
    fun aPanelLineSaysItsSeasonAndCountdownAndAnnouncesIt() {
        rule.setContent {
            JellyfinTheme {
                LeavingPanel(
                    lines = listOf(LINE),
                    online = true,
                    nowEpochMillis = NOW,
                    onKeep = {},
                    onKeepForever = {},
                )
            }
        }

        val today = rule.activity.getString(R.string.prune_leaves_today)
        val line = rule.onNodeWithContentDescription("Season 2, $today").fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, line.config.getOrNull(SemanticsProperties.LiveRegion))
        rule.onAllNodes(hasClickAction()).assertCountEquals(2)
        checks.assertClean()
    }

    private companion object {
        const val NOW = 1_000_000_000L
        const val DAY = 86_400_000L
        const val TITLE = "Night Shift"

        val CARD =
            LeavingCardModel(
                noticeId = "n1",
                itemId = "i1",
                title = TITLE,
                isSeason = true,
                seasonNumber = 0,
                year = null,
                imageUrl = null,
                pruneAtEpochMillis = NOW + DAY,
                showKeep = true,
                showKeepForever = true,
                keeping = false,
                keepingForever = false,
                online = true,
            )

        val LINE =
            LeavingPanelLine(
                noticeId = "n2",
                seasonLabel = "Season 2",
                pruneAtEpochMillis = NOW + DAY / 2,
                showKeep = true,
                showKeepForever = true,
            )
    }
}
