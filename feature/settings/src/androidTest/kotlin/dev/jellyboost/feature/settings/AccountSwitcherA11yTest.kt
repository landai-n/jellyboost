package dev.jellyboost.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.network.model.SavedAccount
import dev.jellyboost.core.network.model.SavedServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** The switcher's body, compact and wide, at both scales; and each chip is one spoken sentence. */
@RunWith(AndroidJUnit4::class)
class AccountSwitcherA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val checks by lazy { SettingsAccessibilityChecks(rule) }

    @Before
    fun enableAccessibilityChecks() {
        checks.install()
    }

    @Test
    fun theSwitcherPassesTheAccessibilityChecks() {
        rule.setContent { Body(STATE, width = COMPACT_WIDTH) }
        checks.assertClean()
    }

    @Test
    fun theSwitcherStillPassesAtDoubleTheFontScale() {
        rule.setContent { Body(STATE, width = COMPACT_WIDTH, fontScale = 2f) }
        checks.assertClean()
    }

    @Test
    fun theWideDialogBodyPassesAtDoubleTheFontScale() {
        rule.setContent { Body(STATE, width = WIDE_DIALOG_WIDTH, fontScale = 2f) }
        checks.assertClean()
    }

    @Test
    fun eachAccountIsOneStopNamingItsServer() {
        rule.setContent { Body(STATE, width = COMPACT_WIDTH) }

        val chips =
            rule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
                .fetchSemanticsNodes()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") }
        listOf("Sam", "Mika", "Alex").forEach { name ->
            assertTrue("$name is not one spoken sentence: $chips", chips.any { it.startsWith(name) })
        }
    }

    @Test
    fun aSwitchInFlightAndARefusalAreAnnounced() {
        rule.setContent {
            Body(
                STATE.copy(
                    switchingTo = MIKA,
                    refused = RefusedSwitch(SERVER, ALEX, "Alex", "test-server"),
                ),
                width = COMPACT_WIDTH,
            )
        }

        val live =
            rule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
                .fetchSemanticsNodes()
                .map { it.config.getOrNull(SemanticsProperties.LiveRegion) }
        assertTrue("no live region for the switch and the refusal: $live", live.size >= 2)
        assertEquals(true, live.all { it == LiveRegionMode.Polite || it == LiveRegionMode.Assertive })
    }

    @Composable
    private fun Body(
        state: AccountSwitcherUiState,
        width: androidx.compose.ui.unit.Dp,
        fontScale: Float = 1f,
    ) {
        TestViewport(width = width, fontScale = fontScale) {
            SwitcherBody(state = state, onAccountClick = { _, _ -> }, onSignInAgain = {}, onAddServer = {})
        }
    }

    private companion object {
        val COMPACT_WIDTH = 400.dp
        val WIDE_DIALOG_WIDTH = 480.dp
        val SERVER: UUID = UUID(0L, 10L)
        val OTHER: UUID = UUID(0L, 11L)
        val SAM: UUID = UUID(0L, 1L)
        val MIKA: UUID = UUID(0L, 2L)
        val ALEX: UUID = UUID(0L, 3L)

        fun account(
            server: UUID,
            id: UUID,
            name: String,
            canSwitch: Boolean = true,
            active: Boolean = false,
        ) = SavedAccount(
            serverId = server,
            userId = id,
            name = name,
            primaryImageTag = null,
            lastUsedAt = null,
            canSwitchDirectly = canSwitch,
            isActive = active,
        )

        val STATE =
            AccountSwitcherUiState(
                servers =
                    listOf(
                        SavedServer(
                            id = SERVER,
                            name = "test-server",
                            version = null,
                            address = "http://192.168.1.10:8096",
                            accounts =
                                listOf(
                                    account(SERVER, SAM, "Sam", active = true),
                                    account(SERVER, MIKA, "Mika"),
                                ),
                            isActive = true,
                        ),
                        SavedServer(
                            id = OTHER,
                            name = "test-server-2",
                            version = null,
                            address = "http://192.168.1.11:8096",
                            accounts = listOf(account(OTHER, ALEX, "Alex", canSwitch = false)),
                            isActive = false,
                        ),
                    ),
            )
    }
}
