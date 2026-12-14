package dev.jellyboost.app.distribution

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.core.common.distribution.DistributionFeatures

/** `oss`: the only distribution that may carry the acquisition features. */
internal object FlavorDistributionFeatures : DistributionFeatures {
    override val acquisition: Boolean = true
}

@Module
@InstallIn(SingletonComponent::class)
internal object DistributionFeaturesModule {
    @Provides
    fun provideDistributionFeatures(): DistributionFeatures = FlavorDistributionFeatures
}
