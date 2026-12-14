package dev.jellyboost.feature.detail

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.ui.theme.JellyfinTheme
import dev.jellyboost.feature.detail.releases.AudioSubtitlesSection
import dev.jellyboost.feature.detail.releases.Gain
import dev.jellyboost.feature.detail.releases.RunStatus
import dev.jellyboost.feature.detail.releases.TagStyle
import dev.jellyboost.feature.detail.releases.TrackTag
import dev.jellyboost.feature.detail.releases.TracksHandlers
import dev.jellyboost.feature.detail.releases.TracksHeading
import dev.jellyboost.feature.detail.releases.TracksSectionUi
import dev.jellyboost.feature.detail.releases.languageName
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * "Audio and subtitles": each row is one sentence, the pill says everything it would find, a running search
 * announces its status with a progress value, and the whole section passes ATF. Device-only: Compose semantics
 * are invisible to static lint.
 */
@RunWith(AndroidJUnit4::class)
class AudioSubtitlesSectionA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val checks by lazy { DetailAccessibilityChecks(rule) }

    @Before
    fun enableAccessibilityChecks() {
        checks.install()
    }

    private val offer =
        TracksSectionUi(
            visible = true,
            audio = listOf(TrackTag("en", TagStyle.HAS), TrackTag("fr", TagStyle.OFFER)),
            subtitles = listOf(TrackTag("fr", TagStyle.OFFER)),
            subtitlesNone = true,
            heading = TracksHeading.Offer(listOf(Gain.Audio("fr"), Gain.Subtitles("fr")), generic = false),
        )

    private fun name(code: String) =
        languageName(
            code,
            rule.activity.resources.configuration.locales[0] ?: Locale.ENGLISH,
        )

    @Test
    fun eachRowIsOneSentenceAndThePillSaysWhatItWouldFind() {
        var found = 0
        rule.setContent {
            JellyfinTheme {
                AudioSubtitlesSection(
                    ui = offer,
                    handlers = TracksHandlers(onFind = { found++ }, onStop = {}),
                )
            }
        }

        val audio =
            rule.activity.getString(
                R.string.detail_tracks_row_spoken,
                rule.activity.getString(R.string.detail_tracks_audio),
                name("en"),
            ) +
                ". " + rule.activity.getString(R.string.detail_tracks_may_add, name("fr"))
        rule.onNodeWithContentDescription(audio).assertExists()

        val gains =
            rule.activity.getString(
                R.string.detail_tracks_list_and,
                rule.activity.getString(R.string.detail_tracks_gain_audio, name("fr")),
                rule.activity.getString(R.string.detail_tracks_gain_subtitles, name("fr")),
            )
        rule
            .onNodeWithContentDescription(
                rule.activity.getString(R.string.detail_tracks_find_spoken, gains),
            ).performClick()
        rule.waitForIdle()
        assertEquals(1, found)
        checks.assertClean()
    }

    @Test
    fun aRunningSearchSaysItsStatusAndProgressPolitely() {
        val ui = mutableStateOf(offer.copy(heading = TracksHeading.Running(RunStatus.SEARCHING, null, false)))
        rule.setContent { JellyfinTheme { AudioSubtitlesSection(ui = ui.value, handlers = TracksHandlers.None) } }

        ui.value = offer.copy(heading = TracksHeading.Running(RunStatus.DOWNLOADING, 42, false))
        rule.waitForIdle()

        val status =
            rule
                .onNodeWithContentDescription(rule.activity.getString(R.string.detail_tracks_status_spoken))
                .fetchSemanticsNode()
                .config
        assertEquals(
            rule.activity.getString(R.string.detail_tracks_status_percent, 42),
            status.getOrNull(SemanticsProperties.StateDescription),
        )
        assertEquals(LiveRegionMode.Polite, status.getOrNull(SemanticsProperties.LiveRegion))
        assertEquals(
            0.42f,
            status.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.current
                ?: ProgressBarRangeInfo.Indeterminate.current,
            0.001f,
        )
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.detail_tracks_stop_spoken)).assertExists()
        checks.assertClean()
    }

    @Test
    fun theOutcomeNotesAreAnnounced() {
        rule.setContent {
            JellyfinTheme {
                AudioSubtitlesSection(
                    ui = offer.copy(heading = TracksHeading.None, nothingFound = true, failed = true),
                    handlers = TracksHandlers.None,
                )
            }
        }
        checks.assertClean()
    }

    @Test
    fun withTheFileTracksUnknownTheRowOpensWithItsLabelAlone() {
        // A series page: no tracks of its own, only the offer.
        val series =
            offer.copy(
                audio = listOf(TrackTag("fr", TagStyle.OFFER)),
                subtitles = emptyList(),
                subtitlesNone = false,
            )
        rule.setContent { JellyfinTheme { AudioSubtitlesSection(ui = series, handlers = TracksHandlers.None) } }

        val audio =
            rule.activity.getString(R.string.detail_tracks_audio) + ". " +
                rule.activity.getString(R.string.detail_tracks_may_add, name("fr"))
        rule.onNodeWithContentDescription(audio).assertExists()
        checks.assertClean()
    }
}
