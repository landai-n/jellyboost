package dev.jellyboost.player.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.ui.theme.JellyfinTheme
import dev.jellyboost.player.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The pill over an intro says which intro is playing **on the button a screen reader focuses**, not on a
 * wrapper it never lands on, and says it again, politely, when the next intro starts.
 *
 * Device-only: Compose semantics are invisible to static lint.
 */
@RunWith(AndroidJUnit4::class)
class SkipIntrosButtonA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun theButtonItselfSaysWhichIntroIsPlaying() {
        rule.setContent {
            JellyfinTheme { SkipIntrosButton(intro = IntroProgress(number = 1, count = 2), onClick = {}) }
        }

        rule.onAllNodes(hasClickAction()).assertCountEquals(1)
        val button = rule.onNodeWithText(label()).fetchSemanticsNode()
        assertEquals(Role.Button, button.config.getOrNull(SemanticsProperties.Role))
        assertEquals(playing(1, 2), button.config.getOrNull(SemanticsProperties.StateDescription))
        // Polite: an offer over a trailer still playing, not an interruption.
        assertEquals(LiveRegionMode.Polite, button.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test
    fun theNextIntroIsSaidOnTheSameButton() {
        val intro = mutableStateOf(IntroProgress(number = 1, count = 2))
        var skipped = 0
        rule.setContent {
            JellyfinTheme { SkipIntrosButton(intro = intro.value, onClick = { skipped++ }) }
        }

        intro.value = IntroProgress(number = 2, count = 2)
        rule.waitForIdle()

        val button = rule.onNodeWithText(label())
        assertEquals(
            playing(2, 2),
            button.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        button.performClick()
        rule.waitForIdle()
        assertEquals(1, skipped)
    }

    private fun label() = rule.activity.getString(R.string.player_skip_to_film)

    private fun playing(
        number: Int,
        count: Int,
    ) = rule.activity.getString(R.string.player_intro_playing, number, count)
}
