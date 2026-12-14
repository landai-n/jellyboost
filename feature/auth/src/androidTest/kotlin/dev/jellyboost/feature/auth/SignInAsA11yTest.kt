package dev.jellyboost.feature.auth

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.ui.theme.JellyfinTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The saved-server check before Login: its spinner, and the error a server too old to use leaves behind. */
@RunWith(AndroidJUnit4::class)
class SignInAsA11yTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val checks by lazy { AuthAccessibilityChecks(rule) }

    @Before
    fun enableAccessibilityChecks() {
        checks.install()
    }

    @Test
    fun theCheckPasses() {
        rule.setContent { SignInAs(error = null) }
        checks.assertClean()
    }

    @Test
    fun anUnsupportedServerPassesAtDoubleTheFontScale() {
        rule.setContent { SignInAs(error = UNSUPPORTED, fontScale = 2f) }
        checks.assertClean()
    }

    @Test
    fun anUnsupportedServerIsAnnouncedAndOffersBothWaysOut() {
        rule.setContent { SignInAs(error = UNSUPPORTED) }
        val label = rule.activity.getString(R.string.auth_error_unsupported_version_or_product)

        rule
            .onNode(
                hasText(label, substring = true) and
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion),
            ).assertIsDisplayed()
        rule
            .onNode(hasText(rule.activity.getString(dev.jellyboost.core.ui.R.string.state_retry)) and hasClickAction())
            .assertIsDisplayed()
        rule
            .onNode(hasText(rule.activity.getString(R.string.login_change_server)) and hasClickAction())
            .assertIsDisplayed()
    }

    @Composable
    private fun SignInAs(
        error: AuthErrorMessage?,
        fontScale: Float = 1f,
    ) {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
            JellyfinTheme {
                Box(modifier = Modifier.requiredSize(width = 400.dp, height = 900.dp)) {
                    SignInAsContent(error = error, onRetry = {}, onUseDifferentServer = {})
                }
            }
        }
    }

    private companion object {
        val UNSUPPORTED =
            AuthErrorMessage.ServerResolution(
                unreachable = emptyList(),
                incompatible = listOf("http://192.168.1.10:8096"),
            )
    }
}
