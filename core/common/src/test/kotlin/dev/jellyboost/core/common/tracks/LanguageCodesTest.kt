package dev.jellyboost.core.common.tracks

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** The web fork's `releases/tracks.test.ts` and `forYou.test.ts` cases, one for one. */
class LanguageCodesTest {
    @Test
    fun `normalizes the usual language codes`() {
        LanguageCodes.normalize("eng") shouldBe "en"
        LanguageCodes.normalize("fre") shouldBe "fr"
        LanguageCodes.normalize("French") shouldBe "fr"
        LanguageCodes.normalize("und") shouldBe null
        LanguageCodes.normalize(null) shouldBe null
        LanguageCodes.normalize("por") shouldBe "por"
    }

    @Test
    fun `reduces every spelling of a language to one code`() {
        LanguageCodes.code("fre") shouldBe "fr"
        LanguageCodes.code("fr-CA") shouldBe "fr"
        LanguageCodes.code("French") shouldBe "fr"
        LanguageCodes.code("por") shouldBe "pt"
        LanguageCodes.code("pt-BR") shouldBe "pt"
        LanguageCodes.code("ger") shouldBe "de"
        LanguageCodes.code("und") shouldBe null
        LanguageCodes.code("") shouldBe null
    }

    @Test
    fun `reads Indonesian under every code files use, as one language`() {
        LanguageCodes.distinctCodes(listOf("fre", "eng", "ind", "id", "in", "Indonesian")) shouldContainExactly
            listOf("fr", "en", "id")
        LanguageCodes.code("in") shouldBe "id"
        LanguageCodes.code("ind") shouldBe "id"
        LanguageCodes.code("id-ID") shouldBe "id"
    }

    @Test
    fun `a forced subtitle is flagged so or titled so`() {
        LanguageCodes.isForcedSubtitle(isForced = true, title = null) shouldBe true
        LanguageCodes.isForcedSubtitle(isForced = false, title = "FR Forced : SRT") shouldBe true
        LanguageCodes.isForcedSubtitle(isForced = false, title = "Forcés") shouldBe true
        LanguageCodes.isForcedSubtitle(isForced = false, title = "Full") shouldBe false
    }

    @Test
    fun `takes the understood languages first, then the audio, subtitle and metadata languages`() {
        LanguageCodes.personLanguages(listOf("de", "en"), "fre", "spa", "it") shouldContainExactly listOf("de", "en")
        LanguageCodes.personLanguages(emptyList(), "fre", "spa", "it") shouldContainExactly listOf("fr")
        LanguageCodes.personLanguages(null, "", "spa", "it") shouldContainExactly listOf("es")
        LanguageCodes.personLanguages(emptyList(), null, null, "it-IT") shouldContainExactly listOf("it")
        LanguageCodes.personLanguages(null, null, null, null) shouldContainExactly emptyList()
        LanguageCodes.personLanguages(listOf("fr", "fre", "fr-FR"), null, null, null) shouldContainExactly listOf("fr")
    }
}
