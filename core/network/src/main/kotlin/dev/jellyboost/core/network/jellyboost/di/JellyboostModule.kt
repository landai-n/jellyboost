package dev.jellyboost.core.network.jellyboost.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.core.network.jellyboost.JellyboostAuthInterceptor
import okhttp3.OkHttpClient
import javax.inject.Qualifier
import javax.inject.Singleton

/** The client every seam call shares; qualified so no unqualified `OkHttpClient` injection picks it up. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class JellyboostHttpClient

@Module
@InstallIn(SingletonComponent::class)
internal object JellyboostModule {
    @Provides
    @Singleton
    @JellyboostHttpClient
    fun provideJellyboostHttpClient(authInterceptor: JellyboostAuthInterceptor): OkHttpClient =
        OkHttpClient
            .Builder()
            .addNetworkInterceptor(authInterceptor)
            .build()
}
