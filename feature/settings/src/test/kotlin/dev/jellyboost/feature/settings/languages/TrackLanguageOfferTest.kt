package dev.jellyboost.feature.settings.languages

import dev.jellyboost.core.network.languages.LanguageCulture
import dev.jellyboost.core.network.languages.TrackLanguagePreferences
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** The web fork's `trackLanguageOffer` cases, every branch. */
class TrackLanguageOfferTest {
    private val cultures =
        listOf(
            LanguageCulture("fr", "fre", "French"),
            LanguageCulture("en", "eng", "English"),
            LanguageCulture("pt", "por", "Portuguese"),
            LanguageCulture("tl", null, "Tagalog"),
        )

    private val none = TrackLanguagePreferences(audio = null, subtitles = null)

    @Test
    fun `both preferences empty - offer both`() {
        trackLanguageOffer("fr", null, none, cultures) shouldBe
            TrackLanguageOffer("fr", "fre", audio = true, subtitles = true)
    }

    @Test
    fun `only subtitles empty - offer subtitles only`() {
        trackLanguageOffer("fr", "en", TrackLanguagePreferences(audio = "eng", subtitles = ""), cultures) shouldBe
            TrackLanguageOffer("fr", "fre", audio = false, subtitles = true)
    }

    @Test
    fun `only audio empty - offer audio only, for a regional tag's language`() {
        trackLanguageOffer("pt-BR", null, TrackLanguagePreferences(audio = null, subtitles = "eng"), cultures) shouldBe
            TrackLanguageOffer("pt", "por", audio = true, subtitles = false)
    }

    @Test
    fun `the language did not change - no offer`() {
        trackLanguageOffer("fr", "fr", none, cultures) shouldBe null
    }

    @Test
    fun `changed to the library default - no offer`() {
        trackLanguageOffer(null, "fr", none, cultures) shouldBe null
        trackLanguageOffer("", "fr", none, cultures) shouldBe null
    }

    @Test
    fun `the server knows no three-letter code - no offer`() {
        trackLanguageOffer("tl", null, none, cultures) shouldBe null
        trackLanguageOffer("xx", null, none, cultures) shouldBe null
    }

    @Test
    fun `both preferences set - no offer`() {
        trackLanguageOffer("fr", null, TrackLanguagePreferences(audio = "eng", subtitles = "eng"), cultures) shouldBe
            null
    }
}
