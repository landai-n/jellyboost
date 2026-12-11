package dev.jellyboost.core.ui.component

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Whether the app can reach its server. The app root provides it; with no provider every image counts as
 * online and simply never retries.
 */
val LocalNetworkAvailable = compositionLocalOf { true }

/**
 * One image's retry bookkeeping: a load that failed is tried again the next time the network comes back.
 * Without it an image that failed offline stays blank until its host leaves composition.
 */
internal class ReconnectRetry {
    /** Keys the load: every increment is a fresh request. */
    var attempt by mutableIntStateOf(0)
        private set

    private var failed = false

    fun onError() {
        failed = true
    }

    fun onSuccess() {
        failed = false
    }

    fun onConnectivity(online: Boolean) {
        if (online && failed) {
            failed = false
            attempt++
        }
    }
}
