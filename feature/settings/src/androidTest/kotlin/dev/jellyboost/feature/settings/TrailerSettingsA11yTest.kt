package dev.jellyboost.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.ui.theme.JellyfinTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Trailer previews section: two switch rows that each are one toggleable 48 dp target, the mobile-data one
 * disabled while trailers are off, and the section clean under ATF in both states. Device-only.
 */
@RunWith(AndroidJUnit4::class)
class TrailerSettingsA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val checks by lazy { SettingsAccessibilityChecks(rule) }
    private val switches = mutableStateOf(TrailerSwitches(enabled = true, onMobileData = false))

    @Before
    fun enableAccessibilityChecks() {
        checks.install()
        rule.setContent {
            JellyfinTheme {
                Column {
                    TrailerSection(
                        trailers = switches.value,
                        onTrailerPreviews = { switches.value = switches.value.copy(enabled = it) },
                        onTrailerPreviewsOnMobileData = { switches.value = switches.value.copy(onMobileData = it) },
                    )
                }
            }
        }
    }

    private fun row(label: Int) = rule.onNodeWithText(rule.activity.getString(label), substring = true)

    @Test
    fun bothSwitchesAreOneToggleableTargetCarryingTheirState() {
        listOf(R.string.settings_trailers, R.string.settings_trailers_mobile_data).forEach { label ->
            val node = row(label).fetchSemanticsNode()
            assertEquals(Role.Switch, node.config.getOrNull(SemanticsProperties.Role))
            row(label).assertHeightIsAtLeast(48.dp)
        }
        assertEquals(
            ToggleableState.On,
            row(R.string.settings_trailers).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState),
        )
        checks.assertClean()
    }

    @Test
    fun mobileDataIsDisabledWhileTrailersAreOff() {
        row(R.string.settings_trailers_mobile_data).assertIsEnabled()

        row(R.string.settings_trailers).performClick()
        rule.waitForIdle()

        row(R.string.settings_trailers_mobile_data).assertIsNotEnabled()
        checks.assertClean()
    }
}
