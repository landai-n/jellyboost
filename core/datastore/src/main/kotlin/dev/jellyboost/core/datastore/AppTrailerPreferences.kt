package dev.jellyboost.core.datastore

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.core.common.trailers.TrailerPreferences
import dev.jellyboost.core.common.trailers.TrailerSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject

/** The trailer switches of [AppPreferences], for a feature that reads them and nothing else. */
internal class AppTrailerPreferences
    @Inject
    constructor(
        preferences: AppPreferences,
    ) : TrailerPreferences {
        override val settings: Flow<TrailerSettings> =
            combine(preferences.trailerPreviews, preferences.trailerPreviewsOnMobileData, ::TrailerSettings)
                .distinctUntilChanged()
    }

@Module
@InstallIn(SingletonComponent::class)
internal interface TrailerPreferencesModule {
    @Binds
    fun bindTrailerPreferences(impl: AppTrailerPreferences): TrailerPreferences
}
