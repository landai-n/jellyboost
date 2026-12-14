package dev.jellyboost.app.distribution

import dev.jellyboost.app.BuildConfig
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DistributionFeaturesPlayTest {
    @Test
    fun `this is the play flavor`() {
        BuildConfig.FLAVOR shouldBe "play"
    }

    @Test
    fun `the play build never carries the acquisition features`() {
        DistributionFeaturesModule.provideDistributionFeatures().acquisition shouldBe false
    }
}
