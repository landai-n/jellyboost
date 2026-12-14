package dev.jellyboost.app.distribution

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.core.common.distribution.DistributionFeatures

/** `play`: the Play Store build never carries an acquisition feature. */
internal object FlavorDistributionFeatures : DistributionFeatures {
    override val acquisition: Boolean = false
}

@Module
@InstallIn(SingletonComponent::class)
internal object DistributionFeaturesModule {
    @Provides
    fun provideDistributionFeatures(): DistributionFeatures = FlavorDistributionFeatures
}
