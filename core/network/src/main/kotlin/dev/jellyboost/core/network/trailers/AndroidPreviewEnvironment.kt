package dev.jellyboost.core.network.trailers

import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.jellyboost.core.common.trailers.PreviewEnvironment
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.connectivity.ConnectivityMonitor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class AndroidPreviewEnvironment
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        connectivityMonitor: ConnectivityMonitor,
        connectionStateProvider: ConnectionStateProvider,
    ) : PreviewEnvironment {
        override val metered: Flow<Boolean> = connectivityMonitor.isMetered.distinctUntilChanged()

        override val online: Flow<Boolean> = connectionStateProvider.state.map { it.isOnline }.distinctUntilChanged()

        override fun reducedMotion(): Boolean =
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

        override fun batterySaver(): Boolean =
            context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    }
