package dev.jellyboost.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.network.languages.LanguageCulture
import dev.jellyboost.feature.settings.languages.CulturesStatus
import dev.jellyboost.feature.settings.languages.LanguagePickerActions
import dev.jellyboost.feature.settings.languages.LanguagePickerUiState
import dev.jellyboost.feature.settings.languages.LanguagesPage
import dev.jellyboost.feature.settings.languages.LanguagesStatus
import dev.jellyboost.feature.settings.languages.LanguagesUiState
import dev.jellyboost.feature.settings.languages.MetadataLanguagePicker
import dev.jellyboost.feature.settings.languages.TrackOfferDialog
import dev.jellyboost.feature.settings.languages.TrackOfferUiState
import dev.jellyboost.feature.settings.languages.UnderstoodLanguagesPicker
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Languages page, both pickers and the track-language question, swept by ATF at the default scale and at
 * 2.0, plus the semantics ATF cannot judge: a picker row is one radio or checkbox target carrying its state.
 */
@RunWith(AndroidJUnit4::class)
class LanguagesA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val checks by lazy { SettingsAccessibilityChecks(rule) }

    private val picker =
        LanguagePickerUiState(
            present = true,
            online = true,
            known = true,
            metadataLanguage = "fr",
            libraryLanguages = listOf("en"),
            understoodLanguages = listOf("fr", "en"),
            cultures =
                listOf(
                    LanguageCulture("fr", "fre", "French"),
                    LanguageCulture("en", "eng", "English"),
                    LanguageCulture("de", "ger", "German"),
                    LanguageCulture("ja", "jpn", "Japanese"),
                ),
            culturesStatus = CulturesStatus.READY,
        )

    @Before
    fun enableAccessibilityChecks() {
        checks.install()
    }

    @Test
    fun theLanguagesPagePasses() {
        rule.setContent { TestViewport(width = COMPACT_WIDTH) { LanguagesPageUnderTest(languages()) } }
        checks.assertClean()
    }

    @Test
    fun theLanguagesPageStillPassesAtDoubleTheFontScale() {
        rule.setContent { TestViewport(width = COMPACT_WIDTH, fontScale = 2f) { LanguagesPageUnderTest(languages()) } }
        checks.assertClean()
    }

    @Test
    fun offlineBothRowsAreDisabledAndSaySo() {
        val offline = languages().copy(status = LanguagesStatus.OFFLINE)
        rule.setContent { TestViewport(width = COMPACT_WIDTH) { LanguagesPageUnderTest(offline) } }

        val label = rule.activity.getString(R.string.settings_languages_language)
        rule.onNodeWithText(label, substring = true).assertIsNotEnabled()
        checks.assertClean()
    }

    @Test
    fun theLanguagePickerPassesAndItsRowsAreRadios() {
        rule.setContent {
            TestViewport(width = COMPACT_WIDTH, fontScale = 2f) {
                MetadataLanguagePicker(state = picker, actions = LanguagePickerActions())
            }
        }
        checks.assertClean()

        val group = rule.activity.getString(R.string.settings_languages_picker_group)
        val node =
            rule
                .onNodeWithContentDescription(
                    choiceRowDescription(group, "German", supportingText = null, actionHint = null),
                ).fetchSemanticsNode()
        assertEquals(Role.RadioButton, node.config.getOrNull(SemanticsProperties.Role))
        assertEquals(false, node.config.getOrNull(SemanticsProperties.Selected))
    }

    @Test
    fun theUnderstoodPickerPassesAndEachRowOwnsItsCheckbox() {
        rule.setContent {
            TestViewport(width = COMPACT_WIDTH, fontScale = 2f) {
                UnderstoodLanguagesPicker(state = picker, actions = LanguagePickerActions())
            }
        }
        checks.assertClean()

        val node = rule.onNodeWithText("French").fetchSemanticsNode()
        assertEquals(Role.Checkbox, node.config.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.On, node.config.getOrNull(SemanticsProperties.ToggleableState))
        rule.onNodeWithText("German").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun theTrackLanguageQuestionPasses() {
        rule.setContent {
            TestViewport(width = COMPACT_WIDTH) {
                TrackOfferDialog(
                    offer = TrackOfferUiState(language = "fr", audio = true, subtitles = true),
                    onAccept = {},
                    onDecline = {},
                )
            }
        }
        checks.assertClean()
    }

    private fun languages(): LanguagesUiState = checkNotNull(TEST_STATE.languages)

    @Composable
    private fun LanguagesPageUnderTest(languages: LanguagesUiState) {
        Column { LanguagesPage(languages = languages, onAcceptOffer = {}, onDeclineOffer = {}) }
    }

    private companion object {
        val COMPACT_WIDTH = 400.dp
    }
}
