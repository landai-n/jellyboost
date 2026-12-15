package dev.jellyboost.feature.detail.trailer

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TrailerDecisionTest {
    private val allHold =
        TrailerConditions(
            available = true,
            enabled = true,
            metered = false,
            onMobileData = false,
            reducedMotion = false,
            batterySaver = false,
            otherPlayback = false,
            online = true,
        )

    @Test
    fun `all six conditions hold - it plays on its own`() {
        trailerMode(allHold) shouldBe TrailerMode.AUTOPLAY
    }

    @Test
    fun `1 - no trailer on the server (or a stock server) - nothing`() {
        trailerMode(allHold.copy(available = false)) shouldBe TrailerMode.NONE
    }

    @Test
    fun `2 - the setting off - nothing, even where a pill would be offered`() {
        trailerMode(allHold.copy(enabled = false)) shouldBe TrailerMode.NONE
        trailerMode(allHold.copy(enabled = false, metered = true, reducedMotion = true)) shouldBe TrailerMode.NONE
    }

    @Test
    fun `3 - metered without "Also on mobile data" - the pill, and with it - autoplay`() {
        trailerMode(allHold.copy(metered = true)) shouldBe TrailerMode.PILL
        trailerMode(allHold.copy(metered = true, onMobileData = true)) shouldBe TrailerMode.AUTOPLAY
        trailerMode(allHold.copy(onMobileData = true)) shouldBe TrailerMode.AUTOPLAY
    }

    @Test
    fun `4 - Remove animations or battery saver - the pill, even with mobile data allowed`() {
        trailerMode(allHold.copy(reducedMotion = true)) shouldBe TrailerMode.PILL
        trailerMode(allHold.copy(batterySaver = true)) shouldBe TrailerMode.PILL
        trailerMode(allHold.copy(batterySaver = true, metered = true, onMobileData = true)) shouldBe TrailerMode.PILL
    }

    @Test
    fun `5 - something else playing - nothing, not even the pill`() {
        trailerMode(allHold.copy(otherPlayback = true)) shouldBe TrailerMode.NONE
        trailerMode(allHold.copy(otherPlayback = true, metered = true)) shouldBe TrailerMode.NONE
    }

    @Test
    fun `6 - offline - nothing`() {
        trailerMode(allHold.copy(online = false)) shouldBe TrailerMode.NONE
        trailerMode(allHold.copy(online = false, reducedMotion = true)) shouldBe TrailerMode.NONE
    }
}
