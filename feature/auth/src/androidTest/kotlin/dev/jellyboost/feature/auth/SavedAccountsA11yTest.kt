package dev.jellyboost.feature.auth

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.network.model.SavedAccount
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.core.ui.theme.JellyfinTheme
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/**
 * Surface 2 (a saved server's accounts) and surface 1 (the saved-server cards on Server Setup), each
 * compact and as the landscape two-pane, at both font scales.
 */
@RunWith(AndroidJUnit4::class)
class SavedAccountsA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val checks by lazy { AuthAccessibilityChecks(rule) }

    @Before
    fun enableAccessibilityChecks() {
        checks.install()
    }

    @Test
    fun savedAccountsPassesCompactAndWide() {
        rule.setContent { Accounts(COMPACT) }
        checks.assertClean()
    }

    @Test
    fun savedAccountsPassesAtDoubleTheFontScale() {
        rule.setContent { Accounts(COMPACT, fontScale = 2f) }
        checks.assertClean()
    }

    @Test
    fun savedAccountsLandscapeTwoPanePassesAtDoubleTheFontScale() {
        rule.setContent { Accounts(LANDSCAPE, fontScale = 2f) }
        checks.assertClean()
    }

    @Test
    fun aSwitchingChipAndAFailureAreAnnounced() {
        rule.setContent { Accounts(COMPACT, state = STATE.copy(switchingTo = SAM, failed = true)) }

        val live =
            rule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
                .fetchSemanticsNodes()
        assertTrue("the switch and the failure need a live region each, found ${live.size}", live.size >= 2)
    }

    @Test
    fun eachAccountIsOneSpokenSentence() {
        rule.setContent { Accounts(COMPACT) }

        val spoken =
            rule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
                .fetchSemanticsNodes()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") }
        listOf("Sam", "Alex").forEach { name ->
            assertTrue("$name is not one stop: $spoken", spoken.any { it.startsWith(name) })
        }
    }

    @Test
    fun savedServerCardsPassAtBothScales() {
        rule.setContent { Cards(COMPACT, fontScale = 2f) }
        checks.assertClean()
    }

    @Test
    fun savedServerCardsPassWide() {
        rule.setContent { Cards(LANDSCAPE) }
        checks.assertClean()
    }

    @Test
    fun theForgetDialogPassesAtDoubleTheFontScale() {
        rule.setContent {
            Viewport(COMPACT, fontScale = 2f) {
                ForgetServerDialog(serverName = "test-server-2", onDismiss = {}, onConfirm = {})
            }
        }
        checks.assertClean()
    }

    @Composable
    private fun Accounts(
        size: Pair<Dp, Dp>,
        fontScale: Float = 1f,
        state: SavedAccountsUiState = STATE,
    ) {
        Viewport(size, fontScale) {
            SavedAccountsContent(
                state = state,
                actions = SavedAccountsActions({}, {}, {}, {}, {}),
                onUseDifferentServer = {},
            )
        }
    }

    @Composable
    private fun Cards(
        size: Pair<Dp, Dp>,
        fontScale: Float = 1f,
    ) {
        Viewport(size, fontScale) {
            Column {
                SavedServersSection(
                    cards =
                        listOf(
                            SavedServerCard(SERVER, onNetwork = true, nowMillis = NOW),
                            SavedServerCard(
                                SERVER.copy(id = UUID(0L, 11L), name = "test-server-2", isActive = false),
                                onNetwork = false,
                                nowMillis = NOW,
                            ),
                        ),
                    onOpen = {},
                    onSignInAsSomeoneElse = {},
                    onForget = {},
                )
            }
        }
    }

    @Composable
    private fun Viewport(
        size: Pair<Dp, Dp>,
        fontScale: Float,
        content: @Composable () -> Unit,
    ) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
            JellyfinTheme {
                Box(modifier = Modifier.requiredSize(width = size.first, height = size.second)) { content() }
            }
        }
    }

    private companion object {
        val COMPACT = 400.dp to 900.dp
        val LANDSCAPE = 1200.dp to 800.dp
        const val NOW = 1_800_000_000_000L
        val SERVER_ID: UUID = UUID(0L, 10L)
        val SAM: UUID = UUID(0L, 1L)
        val ALEX: UUID = UUID(0L, 2L)

        val SERVER =
            SavedServer(
                id = SERVER_ID,
                name = "test-server",
                version = "10.11.0",
                address = "http://192.168.1.10:8096",
                accounts =
                    listOf(
                        SavedAccount(SERVER_ID, SAM, "Sam", null, Instant.ofEpochMilli(NOW), true, false),
                        SavedAccount(SERVER_ID, ALEX, "Alex", null, null, false, false),
                    ),
                isActive = false,
            )

        val STATE = SavedAccountsUiState(server = SERVER, isLoading = false, nowMillis = NOW)
    }
}
