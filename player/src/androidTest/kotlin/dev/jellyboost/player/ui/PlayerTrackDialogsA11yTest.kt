package dev.jellyboost.player.ui

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeAccessibilityValidator
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult.AccessibilityCheckResultType
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import dev.jellyboost.core.ui.theme.JellyfinTheme
import dev.jellyboost.player.R
import dev.jellyboost.player.tracks.TrackEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Each picker row is one stop: a merged radio button whose spoken sentence names what it plays, with the selected
 * state on the same node. The "Off" row that still plays a forced track says so, since the row itself only reads
 * "Off". ATF runs on every click, against the dialog's own window.
 */
@RunWith(AndroidJUnit4::class)
class PlayerTrackDialogsA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val subtitleEntries =
        listOf(
            TrackEntry(
                index = 3,
                indexes = listOf(-1, 3),
                language = null,
                fallbackName = "",
                off = true,
                forcedLanguage = "fr",
            ),
            TrackEntry(index = 4, indexes = listOf(4), language = "en", fallbackName = "English"),
        )

    private val audioEntries =
        listOf(
            TrackEntry(index = 1, indexes = listOf(1), language = "en", fallbackName = "English"),
            TrackEntry(index = 2, indexes = listOf(2), language = "fr", fallbackName = "French"),
        )

    @Test
    fun everySubtitleRowIsOneSelectableSentence() {
        installAccessibilityChecks()
        var picked: Int? = Int.MIN_VALUE
        rule.setContent {
            JellyfinTheme {
                PlayerSubtitleDialog(
                    entries = subtitleEntries,
                    selectedIndex = 3,
                    onSelect = { picked = it },
                    onDismiss = {},
                )
            }
        }

        val names = LanguageNamer(rule.activity.resources.configuration.locales[0])
        val off = rule.activity.getString(R.string.player_track_subtitles_off_forced_spoken, names.name("fr"))
        val english = rule.activity.getString(R.string.player_track_subtitles_spoken, names.name("en"))

        val offNode = rule.onNodeWithContentDescription(off).fetchSemanticsNode()
        assertEquals(true, offNode.config.getOrNull(SemanticsProperties.Selected))
        assertEquals(Role.RadioButton, offNode.config.getOrNull(SemanticsProperties.Role))

        val englishRow = rule.onNodeWithContentDescription(english)
        assertEquals(false, englishRow.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
        englishRow.performClick()
        rule.waitForIdle()
        assertEquals(4, picked)
    }

    @Test
    fun everyAudioRowIsOneSelectableSentence() {
        installAccessibilityChecks()
        var picked = 0
        rule.setContent {
            JellyfinTheme {
                PlayerAudioDialog(entries = audioEntries, selectedIndex = 1, onSelect = { picked = it }, onDismiss = {})
            }
        }

        val names = LanguageNamer(rule.activity.resources.configuration.locales[0])
        val french = rule.activity.getString(R.string.player_track_audio_spoken, names.name("fr"))
        val english = rule.activity.getString(R.string.player_track_audio_spoken, names.name("en"))

        assertEquals(
            true,
            rule
                .onNodeWithContentDescription(
                    english,
                ).fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Selected),
        )
        rule.onNodeWithContentDescription(english).performClick()
        rule.waitForIdle()
        assertEquals("the selected row stands for its whole language; a tap on it changes nothing", 0, picked)

        rule.onNodeWithContentDescription(french).performClick()
        rule.waitForIdle()
        assertEquals(2, picked)
    }

    private fun installAccessibilityChecks() {
        val validator = AccessibilityValidator().setRunChecksFromRootView(true).setThrowExceptionFor(null)
        rule.setComposeAccessibilityValidator(
            object : ComposeAccessibilityValidator {
                override fun check(view: View) {
                    val failures =
                        validator
                            .checkAndReturnResults(view)
                            .filter { it.type == AccessibilityCheckResultType.ERROR }
                            .filterNot {
                                it.view?.javaClass?.name == COMPOSE_HOST_VIEW &&
                                    it.sourceCheckClass.simpleName == SPEAKABLE_TEXT_CHECK
                            }
                    assertTrue(
                        failures.joinToString("\n") { "${it.view?.javaClass?.name} :: ${it.message}" },
                        failures.isEmpty(),
                    )
                }
            },
        )
    }

    private companion object {
        const val COMPOSE_HOST_VIEW = "androidx.compose.ui.platform.AndroidComposeView"
        const val SPEAKABLE_TEXT_CHECK = "SpeakableTextPresentCheck"
    }
}
