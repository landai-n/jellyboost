package dev.jellyboost.player.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.player.cast.CastAvailability
import dev.jellyboost.player.cast.CastSessionMonitor
import dev.jellyboost.player.cast.NoCastAvailability
import dev.jellyboost.player.cast.NoCastPlayerHandle
import dev.jellyboost.player.cast.NoCastSessionMonitor
import dev.jellyboost.player.session.PlayerHandle
import javax.inject.Singleton

/** `oss`: no Google Play services, so no Cast — every binding reports casting unavailable. */
@Module
@InstallIn(SingletonComponent::class)
internal interface CastFlavorModule {
    @Binds
    @Singleton
    fun bindCastAvailability(impl: NoCastAvailability): CastAvailability

    @Binds
    @Singleton
    @CastPlayback
    fun bindCastPlayerHandle(impl: NoCastPlayerHandle): PlayerHandle

    @Binds
    @Singleton
    fun bindCastSessionMonitor(impl: NoCastSessionMonitor): CastSessionMonitor
}
