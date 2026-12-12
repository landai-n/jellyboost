package dev.jellyboost.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import dev.jellyboost.feature.settings.languages.SaveFailure
import dev.jellyboost.feature.settings.languages.TrackOfferDialog
import dev.jellyboost.feature.settings.languages.TrackOfferUiState
import dev.jellyboost.feature.settings.languages.UnderstoodLanguagesPicker
import dev.jellyboost.feature.settings.languages.languageName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import dev.jellyboost.core.ui.R as CoreUiR

/**
 * The Languages page, both pickers and the track-language question, swept by ATF at the default scale and at
 * 2.0, plus the semantics ATF cannot judge: a picker row is one radio or checkbox target carrying its state, and
 * the states that change under the user (loading, failed, filter results, the question's progress) are live
 * regions. The question is drawn in a window of its own, so its sweep runs on a click inside that window.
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
            openedTicks = listOf("fr", "en"),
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
        showMetadataPicker(picker, fontScale = 1f)
        checks.assertClean()

        val group = rule.activity.getString(R.string.settings_languages_picker_group)
        val node =
            rule
                .onNodeWithContentDescription(
                    choiceRowDescription(group, name("de"), supportingText = null, actionHint = null),
                ).fetchSemanticsNode()
        assertEquals(Role.RadioButton, node.config.getOrNull(SemanticsProperties.Role))
        assertEquals(false, node.config.getOrNull(SemanticsProperties.Selected))
    }

    @Test
    fun theLanguagePickerStillPassesAtDoubleTheFontScale() {
        showMetadataPicker(picker, fontScale = 2f)
        checks.assertClean()
    }

    @Test
    fun theUnderstoodPickerPassesAndEachRowOwnsItsCheckbox() {
        showUnderstoodPicker(picker, fontScale = 1f)
        checks.assertClean()

        val node = rule.onNodeWithText(name("fr")).fetchSemanticsNode()
        assertEquals(Role.Checkbox, node.config.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.On, node.config.getOrNull(SemanticsProperties.ToggleableState))
        rule.onNodeWithText(name("de")).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun theUnderstoodPickerStillPassesAtDoubleTheFontScale() {
        showUnderstoodPicker(picker, fontScale = 2f)
        checks.assertClean()
    }

    @Test
    fun aTickMadeHereChecksItsRowWhereItIs() {
        showUnderstoodPicker(picker.copy(understoodLanguages = listOf("fr", "en", "de")), fontScale = 1f)

        val german = rule.onNodeWithText(name("de")).fetchSemanticsNode()
        assertEquals(ToggleableState.On, german.config.getOrNull(SemanticsProperties.ToggleableState))
        val all = rule.onNodeWithText(rule.activity.getString(R.string.settings_languages_all)).fetchSemanticsNode()
        assertTrue("the tick moved German out of All languages", german.boundsInRoot.top > all.boundsInRoot.top)
    }

    @Test
    fun theLoadingSpinnerIsNamedAndAnnounced() {
        showMetadataPicker(picker.copy(culturesStatus = CulturesStatus.LOADING), fontScale = 1f)

        rule
            .onNodeWithContentDescription(rule.activity.getString(CoreUiR.string.state_loading))
            .assertLiveRegion()
        checks.assertClean()
    }

    @Test
    fun aListThatCouldNotBeLoadedIsAnnounced() {
        showMetadataPicker(picker.copy(culturesStatus = CulturesStatus.FAILED), fontScale = 1f)

        rule
            .onNodeWithText(rule.activity.getString(R.string.settings_languages_list_failed))
            .assertLiveRegion(merged = true)
        checks.assertClean()
    }

    @Test
    fun filteringAnnouncesHowManyLanguagesMatch() {
        showMetadataPicker(picker.copy(filter = name("de")), fontScale = 1f)

        val count = rule.activity.resources.getQuantityString(R.plurals.settings_languages_match_count, 1, 1)
        rule.onNodeWithText(count).assertLiveRegion()
    }

    @Test
    fun aFilterNothingMatchesIsAnnounced() {
        showUnderstoodPicker(picker.copy(filter = "zzz"), fontScale = 1f)

        rule
            .onNodeWithText(rule.activity.getString(R.string.settings_languages_no_match, "zzz"))
            .assertLiveRegion()
        checks.assertClean()
    }

    @Test
    fun theTrackLanguageQuestionPasses() {
        sweepQuestion(TrackOfferUiState(language = "fr", audio = true, subtitles = true), fontScale = 1f)
    }

    @Test
    fun theTrackLanguageQuestionStillPassesAtDoubleTheFontScale() {
        sweepQuestion(TrackOfferUiState(language = "fr", audio = true, subtitles = false), fontScale = 2f)
    }

    @Test
    fun aQuestionBeingAnsweredSaysSoAsItHappens() {
        sweepQuestion(TrackOfferUiState(language = "fr", audio = false, subtitles = true, saving = true), 1f)
        rule.onNodeWithText(rule.activity.getString(R.string.settings_languages_saving)).assertLiveRegion()
    }

    @Test
    fun aFailedAnswerSaysWhyAsItHappens() {
        sweepQuestion(
            TrackOfferUiState(language = "fr", audio = true, subtitles = true, failure = SaveFailure.TRANSIENT),
            fontScale = 2f,
        )
        rule.onNodeWithText(rule.activity.getString(R.string.settings_languages_save_failed)).assertLiveRegion()
    }

    @Test
    fun aRefusedAnswerSaysWhyAndOffersNoUse() {
        sweepQuestion(
            TrackOfferUiState(language = "fr", audio = true, subtitles = true, failure = SaveFailure.PERMANENT),
            fontScale = 1f,
        )
        rule.onNodeWithText(rule.activity.getString(R.string.settings_languages_save_refused)).assertLiveRegion()
        rule
            .onNodeWithText(rule.activity.getString(R.string.settings_languages_offer_use, name("fr")))
            .assertDoesNotExist()
    }

    /** A click on "Not now" runs the installed validator on the dialog's own window, which [checks] cannot reach. */
    private fun sweepQuestion(
        offer: TrackOfferUiState,
        fontScale: Float,
    ) {
        rule.setContent {
            TestViewport(width = COMPACT_WIDTH, fontScale = fontScale) {
                TrackOfferDialog(offer = offer, onAccept = {}, onDecline = {})
            }
        }
        rule.onNodeWithText(rule.activity.getString(R.string.settings_languages_offer_not_now)).performClick()
        rule.waitForIdle()
    }

    private fun showMetadataPicker(
        state: LanguagePickerUiState,
        fontScale: Float,
    ) {
        rule.setContent {
            TestViewport(width = COMPACT_WIDTH, fontScale = fontScale) {
                Column { MetadataLanguagePicker(state = state, actions = LanguagePickerActions()) }
            }
        }
    }

    private fun showUnderstoodPicker(
        state: LanguagePickerUiState,
        fontScale: Float,
    ) {
        rule.setContent {
            TestViewport(width = COMPACT_WIDTH, fontScale = fontScale) {
                Column { UnderstoodLanguagesPicker(state = state, actions = LanguagePickerActions()) }
            }
        }
    }

    private fun SemanticsNodeInteraction.assertLiveRegion(merged: Boolean = false) {
        val node = fetchSemanticsNode()
        val own = node.config.getOrNull(SemanticsProperties.LiveRegion)
        val region = own ?: if (merged) node.parent?.config?.getOrNull(SemanticsProperties.LiveRegion) else null
        assertEquals(LiveRegionMode.Polite, region)
    }

    private fun name(code: String): String = languageName(code, rule.activity.resources.configuration.locales[0])

    private fun languages(): LanguagesUiState = checkNotNull(TEST_STATE.languages)

    @Composable
    private fun LanguagesPageUnderTest(languages: LanguagesUiState) {
        Column { LanguagesPage(languages = languages, onAcceptOffer = {}, onDeclineOffer = {}) }
    }

    private companion object {
        val COMPACT_WIDTH = 400.dp
    }
}
