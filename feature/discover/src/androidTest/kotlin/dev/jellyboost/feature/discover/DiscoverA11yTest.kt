package dev.jellyboost.feature.discover

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.common.discover.DiscoverDetails
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverSeason
import dev.jellyboost.core.common.discover.DiscoverService
import dev.jellyboost.core.common.discover.DiscoverStatus
import dev.jellyboost.core.ui.theme.JellyfinTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Discover surfaces under ATF: a card is one stop saying "title, subtitle" with Play on Jellyfin and Details as
 * actions; the title sheet's checklist states each season; the skeleton announces itself; the Home tiles and the
 * Search rows are labelled. Device-only.
 */
@RunWith(AndroidJUnit4::class)
class DiscoverA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val checks by lazy { DiscoverAccessibilityChecks(rule) }

    @Before
    fun enableAccessibilityChecks() {
        checks.install()
    }

    private val noActions = CardActions(onOpen = {}, onPlay = {})

    private fun movie(
        id: Int,
        jellyfinId: String? = null,
    ) = DiscoverItem(
        tmdbId = id,
        mediaType = DiscoverMediaType.MOVIE,
        title = "Harbour Lights $id",
        year = 2024,
        jellyfinId = jellyfinId,
    )

    @Test
    fun aCardIsOneStopWithItsSentenceAndItsActions() {
        rule.setContent {
            JellyfinTheme {
                DiscoverCard(
                    item = movie(1, jellyfinId = "id"),
                    subtitle = "2024 · Movie",
                    label = "Harbour Lights 1, 2024 · Movie",
                    actions = noActions,
                    width = PhoneCardWidth,
                )
            }
        }

        val node = rule.onNodeWithContentDescription("Harbour Lights 1, 2024 · Movie").fetchSemanticsNode()
        val actions =
            node.config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .map { it.label }
        assertEquals(
            listOf(rule.activity.getString(R.string.discover_play), rule.activity.getString(R.string.discover_details)),
            actions,
        )
        // The long press opens a menu, and says so.
        assertEquals(
            rule.activity.getString(R.string.discover_more_options),
            node.config.getOrNull(SemanticsActions.OnLongClick)?.label,
        )
        checks.assertClean()
    }

    @Test
    fun aRowOfCardsAndItsSeeAllAreClean() {
        rule.setContent {
            JellyfinTheme {
                DiscoverTitleRow(
                    title = "Top 10 on Streamer One",
                    items = listOf(movie(1), movie(2), movie(3)),
                    format = rememberDiscoverFormat(),
                    actions = noActions,
                    cardWidth = TabletCardWidth,
                    note = "Week of December 8",
                    onSeeAll = {},
                )
            }
        }
        rule.onNodeWithContentDescription("Top 10 on Streamer One, Week of December 8").assertExists()
        checks.assertClean()
    }

    @Test
    fun aLoadingRowSaysSoPolitely() {
        rule.setContent { JellyfinTheme { SkeletonRow(cardWidth = PhoneCardWidth, title = "New on Streamer One") } }

        val loading = rule.activity.getString(dev.jellyboost.core.ui.R.string.state_loading)
        val node = rule.onNodeWithContentDescription("New on Streamer One, $loading").fetchSemanticsNode()
        assertNotNull(node.config.getOrNull(SemanticsProperties.LiveRegion))
        checks.assertClean()
    }

    @Test
    fun theSeriesSheetStatesEachSeasonAndOffersOnlyTheOnesThatCanBeAsked() {
        val seasons =
            listOf(
                DiscoverSeason(1, null, 6, DiscoverStatus.AVAILABLE),
                DiscoverSeason(2, null, 6, DiscoverStatus.MISSING),
            )
        val details =
            DiscoverDetails(
                item = movie(9),
                genres = listOf("Drama"),
                runtime = null,
                providers = listOf("Streamer One"),
                seasons = seasons,
            )
        val ui =
            TitleSheetUi(
                item = DiscoverItem(tmdbId = 9, mediaType = DiscoverMediaType.TV, title = "Orchard Road", year = 2023),
                loading = false,
                genres = details.genres,
                runtime = null,
                providers = details.providers,
                seasons = seasons,
                canRequest = true,
                picked = setOf(2),
                requestPending = false,
                requested = false,
                requestError = null,
                searchPicked = emptySet(),
                searchPending = false,
                searchError = null,
            )
        rule.setContent {
            JellyfinTheme {
                TitleSheetContent(ui = ui, actions = SheetActions({}, {}, {}, {}, {}, {}), edgeToEdge = true)
            }
        }

        rule
            .onNodeWithText(
                rule.activity.getString(R.string.discover_season, 1),
                substring = true,
            ).assertIsOff()
            .assertIsNotEnabled()
        rule.onNodeWithText(rule.activity.getString(R.string.discover_season, 2), substring = true).assertIsOn()
        checks.assertClean()
    }

    @Test
    fun theTrailerButtonIsALabelledButtonThatOpensYouTube() {
        val opened = mutableListOf<String>()
        val ui =
            TitleSheetUi(
                item = movie(12),
                loading = false,
                genres = listOf("Drama"),
                runtime = null,
                providers = emptyList(),
                seasons = emptyList(),
                canRequest = true,
                picked = emptySet(),
                requestPending = false,
                requested = false,
                requestError = null,
                searchPicked = emptySet(),
                searchPending = false,
                searchError = null,
                trailerYouTubeId = "dQw4w9WgXcQ",
            )
        rule.setContent {
            JellyfinTheme {
                TitleSheetContent(
                    ui = ui,
                    actions = SheetActions({}, {}, {}, {}, {}, {}, onTrailer = { opened += it }),
                    edgeToEdge = true,
                )
            }
        }

        rule
            .onNodeWithContentDescription(rule.activity.getString(R.string.discover_trailer_description))
            .assertHasClickAction()
            .performClick()
        rule.waitForIdle()

        assertEquals(listOf("dQw4w9WgXcQ"), opened)
        checks.assertClean()
    }

    @Test
    fun theDialogScrimIsNotATalkBackStop() {
        rule.setContent { JellyfinTheme { SheetScrim(onClose = {}) } }

        rule.onAllNodes(hasClickAction()).assertCountEquals(0)
        checks.assertClean()
    }

    @Test
    fun theHomeTilesNameTheirService() {
        rule.setContent {
            JellyfinTheme {
                DiscoverHomeTiles(
                    services =
                        listOf(
                            DiscoverService(8, "Streamer One", null),
                            DiscoverService(9, "Streamer Two", null),
                        ),
                    onOpenDiscover = {
                    },
                    onOpenService = {},
                )
            }
        }
        rule.onNodeWithContentDescription("Streamer Two").assertExists()
        checks.assertClean()
    }
}
