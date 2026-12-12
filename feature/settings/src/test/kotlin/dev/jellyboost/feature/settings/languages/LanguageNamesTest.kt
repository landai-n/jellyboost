package dev.jellyboost.feature.settings.languages

import dev.jellyboost.core.network.languages.LanguageCulture
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.Locale

class LanguageNamesTest {
    private val cultures =
        listOf(
            LanguageCulture("fr", "fre", "French"),
            LanguageCulture("en", "eng", "English"),
            LanguageCulture("de", "ger", "German"),
            LanguageCulture("fr", "fre", "French (Canada)"),
        )

    @Test
    fun `each language is listed once, by name`() {
        languageOptions(cultures, Locale.ENGLISH).map { it.code } shouldContainExactly listOf("en", "fr", "de")
    }

    @Test
    fun `a regional listing folds into its language, keeping the plain listing's codes`() {
        val options =
            languageOptions(
                listOf(
                    LanguageCulture("pt-br", "pob", "Portuguese (Brazil)"),
                    LanguageCulture("fr", "fre", "French"),
                    LanguageCulture("fr-ca", "frc", "French (Canada)"),
                    LanguageCulture("pt", "por", "Portuguese"),
                    LanguageCulture("es-419", "spa", "Spanish; Latin"),
                ),
                Locale.ENGLISH,
            )

        options.map { Triple(it.code, it.threeLetterCode, it.name) } shouldContainExactly
            listOf(
                Triple("fr", "fre", "French"),
                Triple("pt", "por", "Portuguese"),
                Triple("es", null, "Spanish"),
            )
    }

    @Test
    fun `the languages are named and sorted in the device's language, capitalised`() {
        languageOptions(cultures, Locale.FRENCH).map { it.name } shouldContainExactly
            listOf("Allemand", "Anglais", "Français")
    }

    @Test
    fun `sorting follows the device's collation, not code points`() {
        val options =
            languageOptions(
                listOf(
                    LanguageCulture("fi", "fin", "Finnish"),
                    LanguageCulture("ee", "ewe", "Ewe"),
                    LanguageCulture("et", "est", "Estonian"),
                ),
                Locale.FRENCH,
            )

        // By code point "É" sorts after "F"; French puts it with "E".
        options.map { it.name } shouldContainExactly listOf("Estonien", "Éwé", "Finnois")
    }

    @Test
    fun `a code the device cannot name takes the server's name, else the code itself`() {
        languageName("qq", Locale.ENGLISH, fallback = "Server Name") shouldBe "Server Name"
        languageName("qq", Locale.ENGLISH) shouldBe "qq"
    }

    @Test
    fun `a regional tag is named by its language`() {
        languageName("pt-BR", Locale.ENGLISH) shouldBe "Portuguese"
        baseLanguage("pt_BR") shouldBe "pt"
        baseLanguage("EN") shouldBe "en"
    }

    @Test
    fun `the filter matches a name ignoring case, or a code exactly`() {
        val french = LanguageOption("fr", "fre", "Français")

        french.matches("", Locale.FRENCH) shouldBe true
        french.matches("  ", Locale.FRENCH) shouldBe true
        french.matches("fran", Locale.FRENCH) shouldBe true
        french.matches("FR", Locale.FRENCH) shouldBe true
        french.matches("f", Locale.FRENCH) shouldBe true
        french.matches("anglais", Locale.FRENCH) shouldBe false
    }
}
