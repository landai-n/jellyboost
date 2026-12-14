package dev.jellyboost.player.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.player.cast.CastAvailability
import dev.jellyboost.player.cast.CastPlayerHandle
import dev.jellyboost.player.cast.CastSessionMonitor
import dev.jellyboost.player.cast.GmsCastAvailability
import dev.jellyboost.player.cast.GmsCastSessionMonitor
import dev.jellyboost.player.session.PlayerHandle
import javax.inject.Singleton

/** `play`: Chromecast over the Google Cast framework. */
@Module
@InstallIn(SingletonComponent::class)
internal interface CastFlavorModule {
    @Binds
    @Singleton
    fun bindCastAvailability(impl: GmsCastAvailability): CastAvailability

    @Binds
    @Singleton
    @CastPlayback
    fun bindCastPlayerHandle(impl: CastPlayerHandle): PlayerHandle

    @Binds
    @Singleton
    fun bindCastSessionMonitor(impl: GmsCastSessionMonitor): CastSessionMonitor
}
