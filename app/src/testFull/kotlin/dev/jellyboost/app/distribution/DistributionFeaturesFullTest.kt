package dev.jellyboost.app.distribution

import dev.jellyboost.app.BuildConfig
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DistributionFeaturesFullTest {
    @Test
    fun `this is the full flavor`() {
        BuildConfig.FLAVOR shouldBe "full"
    }

    @Test
    fun `the full build carries the acquisition features`() {
        DistributionFeaturesModule.provideDistributionFeatures().acquisition shouldBe true
    }
}
