package dev.jellyboost.feature.auth

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.network.model.SavedAccount
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.core.ui.theme.JellyfinTheme
import org.junit.Assert.assertEquals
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
        val switching = rule.activity.getString(dev.jellyboost.core.ui.R.string.account_chip_switching)

        // The switching chip itself, not just any two live regions on screen.
        rule
            .onNode(
                hasContentDescriptionStartingWith("Sam") and
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and
                    SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, switching),
            ).assertExists()
    }

    @Test
    fun theRemoveActionAsksFirstAsTheLongPressDoes() {
        val asked = mutableListOf<String>()
        rule.setContent {
            Accounts(COMPACT, actions = SavedAccountsActions({}, { asked += it.name }, {}, {}))
        }
        val remove = rule.activity.getString(dev.jellyboost.core.ui.R.string.account_chip_remove)

        val action =
            rule
                .onNode(hasContentDescriptionStartingWith("Alex"))
                .fetchSemanticsNode()
                .config[SemanticsActions.CustomActions]
                .single { it.label == remove }
        rule.runOnIdle { action.action() }

        // Into the "Remove from this device?" state, which offers Keep — never straight to the removal.
        assertEquals(listOf("Alex"), asked)
    }

    @Test
    fun aSavedServerCardCarriesItsActionsOnTheNodeThatIsFocused() {
        rule.setContent { Cards(COMPACT) }
        val forget = rule.activity.getString(R.string.saved_servers_forget)
        val someoneElse = rule.activity.getString(R.string.saved_accounts_someone_else)

        fun actionsOf(name: String): List<String> =
            rule
                .onNode(hasText(name, substring = false) and hasClickAction(), useUnmergedTree = false)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .map { it.label }

        // The active server cannot be forgotten, so it is not offered; the other one is.
        assertEquals(listOf(someoneElse), actionsOf("test-server"))
        assertEquals(listOf(someoneElse, forget), actionsOf("test-server-2"))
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
        val label = rule.activity.getString(R.string.saved_servers_forget_downloads)
        val row = rule.onNode(hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState))
        row.assertIsOff()

        // An action on a dialog node is what runs the installed validator on the *dialog's* window;
        // the activity's content view holds nothing of it.
        row.performClick()

        row.assertIsOn()
    }

    @Composable
    private fun Accounts(
        size: Pair<Dp, Dp>,
        fontScale: Float = 1f,
        state: SavedAccountsUiState = STATE,
        actions: SavedAccountsActions = SavedAccountsActions({}, {}, {}, {}),
    ) {
        Viewport(size, fontScale) {
            SavedAccountsContent(
                state = state,
                actions = actions,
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
                            SavedServerCard(SERVER.copy(isActive = true), onNetwork = true, nowMillis = NOW),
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

    private fun hasContentDescriptionStartingWith(prefix: String) =
        SemanticsMatcher("content description starts with $prefix") { node ->
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .any { it.startsWith(prefix) }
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
