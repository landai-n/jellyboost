package dev.jellyboost.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.jellyboost.core.common.Routes
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The tab bar saves each tab's stack on the way out; a switch must drop those saved stacks, or the
 * next account taps Libraries and gets the previous account's screen and view model back.
 */
@RunWith(AndroidJUnit4::class)
class SwitchClearsSavedTabsTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun aTabVisitedBeforeASwitchComesBackFreshAfterIt() {
        lateinit var nav: NavHostController
        rule.setContent {
            nav = rememberNavController()
            NavHost(navController = nav, startDestination = Routes.Home) {
                composable<Routes.Home> {}
                composable<Routes.Libraries> {}
            }
        }
        rule.runOnIdle { nav.navigateToTab(Routes.Libraries) }
        val before = rule.runOnIdle { nav.currentBackStackEntry?.id }
        rule.runOnIdle { nav.navigateToTab(Routes.Home) }

        rule.runOnIdle { nav.navigateClearingBackStack(Routes.Home) }
        rule.runOnIdle { nav.navigateToTab(Routes.Libraries) }

        val after = rule.runOnIdle { nav.currentBackStackEntry?.id }
        assertNotEquals("the Libraries tab came back with the previous account's entry", before, after)
    }
}
