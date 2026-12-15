package dev.jellyboost.feature.discover

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.core.common.discover.DiscoverMediaType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Movies or series: the last choice on this device, as the web keeps it per browser. */
internal interface DiscoverTypePreference {
    fun read(): DiscoverMediaType

    fun write(type: DiscoverMediaType)
}

@Singleton
internal class SharedPreferencesDiscoverTypePreference
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : DiscoverTypePreference {
        private val preferences by lazy { context.getSharedPreferences(FILE, Context.MODE_PRIVATE) }

        override fun read(): DiscoverMediaType =
            DiscoverMediaType.entries.firstOrNull { it.wire == preferences.getString(KEY, null) }
                ?: DiscoverMediaType.MOVIE

        override fun write(type: DiscoverMediaType) {
            preferences.edit().putString(KEY, type.wire).apply()
        }

        private companion object {
            const val FILE = "jellyboost_discover"
            const val KEY = "media_type"
        }
    }

/**
 * A service the Discover destination should open on, set by a home tile just before it navigates there and taken
 * by the screen once. A route argument would not do: the destination's saved state is restored over it.
 */
@Singleton
class DiscoverLaunch
    @Inject
    constructor() {
        private val pending = MutableStateFlow<Int?>(null)
        internal val service: StateFlow<Int?> = pending.asStateFlow()

        fun openService(providerId: Int) {
            pending.value = providerId
        }

        internal fun consume(providerId: Int) {
            pending.compareAndSet(providerId, null)
        }
    }

@Module
@InstallIn(SingletonComponent::class)
internal object DiscoverModule {
    @Provides
    fun provideTypePreference(impl: SharedPreferencesDiscoverTypePreference): DiscoverTypePreference = impl

    @Provides
    fun provideElapsedClock(): ElapsedClock = ElapsedClock(android.os.SystemClock::elapsedRealtime)
}
