package dev.jellyboost.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Languages page and both pickers leave once the server says the surface is gone, and only then. */
@RunWith(AndroidJUnit4::class)
class LeaveWhenGoneTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun notKnowingYetNeverLeaves_aConfirmedAbsenceLeavesOnce() {
        var gone by mutableStateOf(false)
        var left = 0
        rule.setContent { LeaveWhenGone(gone = gone, onGone = { left++ }) }
        rule.waitForIdle()
        assertEquals(0, left)

        gone = true
        rule.waitForIdle()
        assertEquals(1, left)

        rule.waitForIdle()
        assertEquals("leaving is not repeated on recomposition", 1, left)
    }
}
