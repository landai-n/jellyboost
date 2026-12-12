package dev.jellyboost.core.ui.component

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class AccountChipSpeechTest {
    @Test
    fun `a state that is news is spoken once, as the state`() {
        listOf(AccountChipState.SWITCHING, AccountChipState.NEEDS_SIGN_IN).forEach { state ->
            val speech = AccountChipSpeech.of("Sam", "Switching…", state)

            speech shouldBe AccountChipSpeech(description = "Sam", announced = "Switching…")
        }
    }

    @Test
    fun `a ready chip says its detail in the description and announces nothing`() {
        AccountChipSpeech.of("Sam", "Last used today", AccountChipState.READY) shouldBe
            AccountChipSpeech(description = "Sam, Last used today", announced = null)
    }
}
