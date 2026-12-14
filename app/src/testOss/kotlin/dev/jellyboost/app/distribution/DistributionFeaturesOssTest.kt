package dev.jellyboost.app.distribution

import dev.jellyboost.app.BuildConfig
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DistributionFeaturesOssTest {
    @Test
    fun `this is the oss flavor`() {
        BuildConfig.FLAVOR shouldBe "oss"
    }

    @Test
    fun `the oss build carries the acquisition features`() {
        DistributionFeaturesModule.provideDistributionFeatures().acquisition shouldBe true
    }
}
