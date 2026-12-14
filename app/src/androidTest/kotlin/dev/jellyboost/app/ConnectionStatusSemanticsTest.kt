package dev.jellyboost.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.network.ConnectionState
import dev.jellyboost.core.network.connectivity.ServerProbeResult
import dev.jellyboost.core.ui.theme.JellyfinTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The chrome's status button speaks the reason itself, details included — the icon alone tells a reader nothing. */
@RunWith(AndroidJUnit4::class)
class ConnectionStatusSemanticsTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun anIncompatibleServerIsNamedWithBothVersions() {
        rule.setContent {
            JellyfinTheme {
                AppActions(
                    chrome =
                        AppChromeState(
                            connectionState = ConnectionState.OFFLINE_SERVER_INCOMPATIBLE,
                            // Composes the Cast button out: it needs a Cast context this test has no use for.
                            hasActiveSyncPlayGroup = true,
                            incompatibleServer = TOO_OLD,
                        ),
                    actions = AppChromeActions({}, {}, {}, {}),
                )
            }
        }
        val spoken =
            rule.activity.getString(
                R.string.offline_server_incompatible,
                TOO_OLD.serverName,
                TOO_OLD.version,
                TOO_OLD.requiredVersion,
            )

        rule.onNodeWithContentDescription(spoken).assertHasClickAction()
    }

    private companion object {
        val TOO_OLD =
            ServerProbeResult.Incompatible(serverName = "test-server", version = "10.11.11", requiredVersion = "12.0")
    }
}
