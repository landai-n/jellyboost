package dev.jellyboost.feature.settings.languages

import dev.jellyboost.core.network.languages.LanguagesState
import dev.jellyboost.core.network.languages.UserLanguageSettings
import dev.jellyboost.feature.settings.SettingsCategory
import dev.jellyboost.feature.settings.SettingsPane
import dev.jellyboost.feature.settings.SettingsUiState
import dev.jellyboost.feature.settings.hubSummaries
import dev.jellyboost.feature.settings.shownPane
import dev.jellyboost.feature.settings.visibleCategories
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * Route area `Jellyboost/Languages` as the settings draw it, on an unmodified Jellyfin server. There the
 * repository reads [LanguagesState.Absent] from first to last (`LanguagesRepositoryStockServerTest` drives it
 * against a 404): no hub row in either hub shape, no page, nothing in an error or loading state.
 */
class LanguagesSettingsStockServerTest {
    private val stock = SettingsUiState(languages = LanguagesState.Absent.toUiState(offer = null))

    @Test
    fun `on a stock server the state has no languages at all - not an error, not a load`() {
        stock.languages shouldBe null
    }

    @Test
    fun `neither hub shape draws the Languages row`() {
        val summaries = hubSummaries(stock, appVersion = "0.1.0", dynamicColorAvailable = true)

        summaries.languages shouldBe null
        visibleCategories(languagesAvailable = summaries.languages != null) shouldNotContain SettingsCategory.LANGUAGES
    }

    @Test
    fun `a tablet left on the Languages pane shows Playback, without an error`() {
        shownPane(SettingsPane.LANGUAGES, languagesAvailable = stock.languages != null) shouldBe SettingsPane.PLAYBACK
    }

    @Test
    fun `the same state on a Jellyboost server draws the row - the absence is the server's doing`() {
        val jellyboost =
            SettingsUiState(
                languages =
                    LanguagesState
                        .Available(UserLanguageSettings(null, emptyList(), listOf("fr")), online = true)
                        .toUiState(offer = null),
            )

        val summaries = hubSummaries(jellyboost, appVersion = "0.1.0", dynamicColorAvailable = true)
        visibleCategories(
            languagesAvailable = summaries.languages != null,
        ).contains(SettingsCategory.LANGUAGES) shouldBe
            true
    }
}
