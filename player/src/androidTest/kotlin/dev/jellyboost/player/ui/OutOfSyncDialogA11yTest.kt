package dev.jellyboost.player.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.ui.theme.JellyfinTheme
import dev.jellyboost.player.R
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Out of sync confirmation: its title, its question and its two buttons, clean under ATF. Device-only. */
@RunWith(AndroidJUnit4::class)
class OutOfSyncDialogA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val checks by lazy { PlayerAccessibilityChecks(rule) }

    @Before
    fun enableAccessibilityChecks() {
        checks.install()
    }

    @Test
    fun theDialogAsksAndRemoveItConfirms() {
        var confirmed = 0
        var dismissed = 0
        rule.setContent {
            JellyfinTheme { OutOfSyncDialog(onConfirm = { confirmed++ }, onDismiss = { dismissed++ }) }
        }

        rule.onNodeWithText(rule.activity.getString(R.string.player_out_of_sync)).assertExists()
        rule.onNodeWithText(rule.activity.getString(R.string.player_out_of_sync_text)).assertExists()
        rule.onNodeWithText(rule.activity.getString(R.string.player_out_of_sync_confirm)).performClick()
        rule.waitForIdle()

        assertEquals(1, confirmed)
        assertEquals(0, dismissed)
    }
}
