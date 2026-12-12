package dev.jellyboost.feature.settings.languages

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.network.languages.LanguagesState
import dev.jellyboost.core.network.languages.UserLanguageSettings
import dev.jellyboost.feature.settings.R
import dev.jellyboost.feature.settings.SettingsCategory
import dev.jellyboost.feature.settings.SettingsPane
import dev.jellyboost.feature.settings.SummaryPart
import dev.jellyboost.feature.settings.languagesHubSummary
import dev.jellyboost.feature.settings.metadataLanguageRowSummary
import dev.jellyboost.feature.settings.shownPane
import dev.jellyboost.feature.settings.understoodLanguagesRowSummary
import dev.jellyboost.feature.settings.visibleCategories
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class LanguagesSummariesTest {
    private val french = UserLanguageSettings("fr", listOf("fr", "en"), listOf("en"))

    private fun available(
        settings: UserLanguageSettings? = french,
        online: Boolean = true,
        loadFailed: Boolean = false,
    ) = LanguagesState.Available(settings, online, loadFailed).toUiState(offer = null)!!

    @Test
    fun `absent on any server but a Jellyboost one`() {
        LanguagesState.Absent.toUiState(offer = null) shouldBe null
        LanguagesState.Unknown.toUiState(offer = null) shouldBe null
    }

    @Test
    fun `the hub row sits after Playback and before Downloads, and only when available`() {
        visibleCategories(languagesAvailable = true).take(3) shouldContainExactly
            listOf(SettingsCategory.PLAYBACK, SettingsCategory.LANGUAGES, SettingsCategory.DOWNLOADS)
        visibleCategories(languagesAvailable = false).contains(SettingsCategory.LANGUAGES) shouldBe false
    }

    @Test
    fun `a two-pane window open on Languages shows Playback while Languages is absent`() {
        shownPane(SettingsPane.LANGUAGES, languagesAvailable = false) shouldBe SettingsPane.PLAYBACK
        shownPane(SettingsPane.LANGUAGES, languagesAvailable = true) shouldBe SettingsPane.LANGUAGES
        shownPane(SettingsPane.ABOUT, languagesAvailable = false) shouldBe SettingsPane.ABOUT
    }

    @Test
    fun `the hub names the metadata language, or the library default with the library's languages`() {
        languagesHubSummary(available()) shouldBe listOf(SummaryPart.Language("fr"))
        languagesHubSummary(available(french.copy(metadataLanguage = null))) shouldBe
            listOf(SummaryPart.LibraryDefault(listOf("en")))
    }

    @Test
    fun `offline the hub keeps the value read earlier, and the rows say to connect`() {
        val offline = available(online = false)

        offline.status shouldBe LanguagesStatus.OFFLINE
        languagesHubSummary(offline) shouldBe listOf(SummaryPart.Language("fr"))
        metadataLanguageRowSummary(offline) shouldBe SummaryPart.Label(R.string.settings_languages_offline)
        understoodLanguagesRowSummary(offline) shouldBe SummaryPart.Label(R.string.settings_languages_offline)
    }

    @Test
    fun `offline with nothing read yet the hub says to connect too`() {
        languagesHubSummary(available(settings = null, online = false)) shouldBe
            listOf(SummaryPart.Label(R.string.settings_languages_offline))
    }

    @Test
    fun `before the first read the rows say so, and a refused read says that`() {
        available(settings = null).status shouldBe LanguagesStatus.LOADING
        metadataLanguageRowSummary(available(settings = null)) shouldBe
            SummaryPart.Label(R.string.settings_languages_loading)
        available(settings = null, loadFailed = true).status shouldBe LanguagesStatus.LOAD_FAILED
        understoodLanguagesRowSummary(available(settings = null, loadFailed = true)) shouldBe
            SummaryPart.Label(R.string.settings_languages_load_failed)
    }

    @Test
    fun `the understood row lists the ticks in order, or says none yet`() {
        understoodLanguagesRowSummary(available()) shouldBe SummaryPart.LanguageList(listOf("fr", "en"))
        understoodLanguagesRowSummary(available(french.copy(understoodLanguages = emptyList()))) shouldBe
            SummaryPart.Label(R.string.settings_languages_none_yet)
    }

    @Test
    fun `no answer and 5xx, 408, 429 are transient`() {
        AppError.Network().saveFailure() shouldBe SaveFailure.TRANSIENT
        AppError.Server(statusCode = null).saveFailure() shouldBe SaveFailure.TRANSIENT
        listOf(500, 502, 503, 408, 429).forEach { AppError.Server(it).saveFailure() shouldBe SaveFailure.TRANSIENT }
    }

    @ParameterizedTest
    @ValueSource(ints = [400, 405, 409, 422])
    fun `another 4xx is permanent`(status: Int) {
        AppError.Server(status).saveFailure() shouldBe SaveFailure.PERMANENT
    }

    @Test
    fun `a refusal is permanent and a 404 is no failure to show - the surface goes`() {
        AppError.Unauthorized().saveFailure() shouldBe SaveFailure.PERMANENT
        AppError.NotFound(id = "").saveFailure() shouldBe null
    }
}
