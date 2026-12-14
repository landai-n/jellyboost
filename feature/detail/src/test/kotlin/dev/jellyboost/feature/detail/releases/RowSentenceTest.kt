package dev.jellyboost.feature.detail.releases

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** The one sentence a row of the "Audio and subtitles" section is read as. */
class RowSentenceTest {
    @Test
    fun `known tracks open with the label and what the file has`() {
        rowSentence("Audio", "Audio: English", listOf("A better version may add French")) shouldBe
            "Audio: English. A better version may add French"
    }

    @Test
    fun `unknown tracks open with the label alone, never an empty value`() {
        rowSentence("Audio", null, listOf("A better version may add French")) shouldBe
            "Audio. A better version may add French"
        rowSentence("Subtitles", null, listOf("Looking for French")) shouldBe "Subtitles. Looking for French"
    }
}
