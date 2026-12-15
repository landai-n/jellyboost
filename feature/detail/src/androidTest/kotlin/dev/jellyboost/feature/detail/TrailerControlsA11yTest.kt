package dev.jellyboost.feature.detail

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.ui.theme.JellyfinTheme
import dev.jellyboost.feature.detail.trailer.HeroTrailer
import dev.jellyboost.feature.detail.trailer.TrailerButton
import dev.jellyboost.feature.detail.trailer.TrailerEyebrow
import dev.jellyboost.feature.detail.trailer.TrailerHandlers
import dev.jellyboost.feature.detail.trailer.TrailerNotice
import dev.jellyboost.feature.detail.trailer.TrailerProgress
import dev.jellyboost.feature.detail.trailer.TrailerStage
import dev.jellyboost.feature.detail.trailer.TrailerUi
import dev.jellyboost.feature.detail.trailer.TrailerVideo
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The hero's trailer controls: the round button says the state and position and is a 48 dp target, the pills are
 * real buttons with the spec's words, a tapped pill stays while it loads, changes are announced politely, the
 * picture and the eyebrow are silent, the hero keeps the button reachable (first after the top nav on the wide
 * stage), and each is clean under ATF. Device-only.
 */
@RunWith(AndroidJUnit4::class)
class TrailerControlsA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val checks by lazy { DetailAccessibilityChecks(rule) }
    private val taps = mutableListOf<String>()
    private val handlers =
        TrailerHandlers(
            onSoundButton = { taps += "sound" },
            onPause = { taps += "pause" },
            onPlayPill = { taps += "pill" },
            onSurface = {},
            onSurfaceGone = {},
        )

    private val progress = mutableStateOf(TrailerProgress(positionMs = 41_000, durationMs = 130_000))

    @Before
    fun enableAccessibilityChecks() {
        checks.install()
    }

    private fun show(ui: TrailerUi) {
        rule.setContent {
            JellyfinTheme {
                Box(modifier = Modifier.size(400.dp).background(Color.Black)) {
                    TrailerEyebrow(ui = ui)
                    TrailerButton(
                        ui = ui,
                        progress = progress,
                        handlers = handlers,
                    )
                }
            }
        }
    }

    @Test
    fun theMutedButtonSaysWhereTheTrailerIsAndTurnsSoundOn() {
        show(TrailerUi(stage = TrailerStage.PLAYING, muted = true))
        val description = rule.activity.getString(R.string.detail_trailer_muted_description, "0:41", "2:10")

        rule
            .onNodeWithContentDescription(description)
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        rule.waitForIdle()

        assertEquals(listOf("sound"), taps)
        rule.onAllNodesWithText(rule.activity.getString(R.string.detail_trailer_eyebrow)).fetchSemanticsNodes().let {
            assertEquals(0, it.size)
        }
        checks.assertClean()
    }

    @Test
    fun thePlayingButtonOffersPauseAsAnAction() {
        show(TrailerUi(stage = TrailerStage.PLAYING, muted = false))
        val node =
            rule
                .onNodeWithContentDescription(
                    rule.activity.getString(R.string.detail_trailer_sound_on_description, "0:41", "2:10"),
                ).fetchSemanticsNode()
        val actions = node.config.getOrNull(SemanticsActions.CustomActions).orEmpty()

        assertEquals(listOf(rule.activity.getString(R.string.detail_trailer_pause)), actions.map { it.label })
        checks.assertClean()
    }

    @Test
    fun thePausedButtonSaysResume() {
        show(TrailerUi(stage = TrailerStage.PAUSED))

        rule
            .onNodeWithContentDescription(rule.activity.getString(R.string.detail_trailer_paused_description, "0:41"))
            .performClick()
        rule.waitForIdle()

        assertEquals(listOf("sound"), taps)
        checks.assertClean()
    }

    @Test
    fun theTrailerAndReplayPillsAreButtonsThatSayMuted() {
        show(TrailerUi(stage = TrailerStage.PILL))
        rule
            .onNodeWithContentDescription(rule.activity.getString(R.string.detail_trailer_play_description))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        rule.waitForIdle()
        assertEquals(listOf("pill"), taps)
        assertEquals(1, rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().size)
        checks.assertClean()
    }

    @Test
    fun theReplayPillIsAButton() {
        show(TrailerUi(stage = TrailerStage.REPLAY))
        rule
            .onNodeWithContentDescription(rule.activity.getString(R.string.detail_trailer_replay_description))
            .performClick()
        rule.waitForIdle()
        assertEquals(listOf("pill"), taps)
        checks.assertClean()
    }

    @Test
    fun aTappedPillStaysInPlaceDisabledAndSaysItIsLoading() {
        show(TrailerUi(stage = TrailerStage.PREPARING, tappedFrom = TrailerStage.PILL))
        val node =
            rule
                .onNodeWithContentDescription(rule.activity.getString(R.string.detail_trailer_play_description))
                .assertIsNotEnabled()
                .fetchSemanticsNode()

        assertEquals(
            rule.activity.getString(R.string.detail_trailer_loading),
            node.config.getOrNull(SemanticsProperties.StateDescription),
        )
        checks.assertClean()
    }

    @Test
    fun anAutoplayLoadDrawsNoControl() {
        show(TrailerUi(stage = TrailerStage.PREPARING))

        assertEquals(0, rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().size)
    }

    @Test
    fun eachNoticeIsSpokenByAPoliteLiveRegion() {
        val ui = mutableStateOf(TrailerUi(stage = TrailerStage.PLAYING))
        rule.setContent {
            JellyfinTheme { TrailerButton(ui = ui.value, progress = progress, handlers = handlers) }
        }
        val notices =
            listOf(
                TrailerUi(stage = TrailerStage.PLAYING, notice = TrailerNotice.PLAYING) to
                    R.string.detail_trailer_notice_playing,
                TrailerUi(stage = TrailerStage.REPLAY, notice = TrailerNotice.FINISHED) to
                    R.string.detail_trailer_notice_finished,
                TrailerUi(stage = TrailerStage.PILL, notice = TrailerNotice.FAILED) to
                    R.string.detail_trailer_notice_failed,
            )
        for ((next, text) in notices) {
            ui.value = next
            rule.waitForIdle()

            val node = rule.onNodeWithContentDescription(rule.activity.getString(text)).fetchSemanticsNode()
            assertEquals(LiveRegionMode.Polite, node.config.getOrNull(SemanticsProperties.LiveRegion))
        }
        checks.assertClean()
    }

    @Test
    fun thePictureIsSilentAndNotATalkBackStop() {
        rule.setContent {
            JellyfinTheme {
                Box(modifier = Modifier.size(400.dp)) {
                    TrailerVideo(ui = TrailerUi(stage = TrailerStage.PLAYING), handlers = handlers)
                }
            }
        }

        assertEquals(0, rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().size)
        assertEquals(
            0,
            rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused)).fetchSemanticsNodes().size,
        )
        checks.assertClean()
    }

    @Test
    fun theCompactHeroKeepsTheTrailerButtonReachable() {
        showHero(DetailLayout.COMPACT)

        rule
            .onNodeWithContentDescription(rule.activity.getString(R.string.detail_trailer_play_description))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        rule.waitForIdle()
        assertEquals(listOf("pill"), taps)
        checks.assertClean()
    }

    @Test
    fun theWideStagePutsTheTrailerButtonFirstAfterTheTopNav() {
        showHero(DetailLayout.WIDE)
        val button =
            rule
                .onNode(
                    hasContentDescription(rule.activity.getString(R.string.detail_trailer_play_description)),
                    useUnmergedTree = true,
                ).fetchSemanticsNode()
        val ancestors = generateSequence(button) { it.parent }.toList()
        val ordered = ancestors.first { it.config.getOrNull(SemanticsProperties.TraversalIndex) != null }

        assertEquals(-1f, ordered.config.getOrNull(SemanticsProperties.TraversalIndex))
        assertEquals(
            true,
            ancestors.drop(ancestors.indexOf(ordered) + 1).any {
                it.config.getOrNull(SemanticsProperties.IsTraversalGroup) == true
            },
        )
        checks.assertClean()
    }

    private fun showHero(layout: DetailLayout) {
        val trailer = HeroTrailer(TrailerUi(stage = TrailerStage.PILL), progress, handlers)
        rule.setContent {
            JellyfinTheme {
                DetailHero(
                    item = MOVIE,
                    playTarget = MOVIE,
                    layout = layout,
                    backdropHeight = 420.dp,
                    downloadState = DownloadState.NotDownloaded,
                    actions =
                        DetailActionHandlers(
                            onPlay = {},
                            onDownload = {},
                            onToggleWatched = {},
                            onToggleFavorite = {},
                        ),
                    onNavigateToItemId = {},
                    trailer = trailer,
                )
            }
        }
    }

    private companion object {
        val MOVIE = JellyfinItem(id = "movie-1", name = "Arrival", type = ItemType.MOVIE)
    }
}
