package dev.jellyboost.player.cast

import android.content.Context
import androidx.annotation.MainThread
import kotlinx.coroutines.flow.StateFlow

/**
 * The single door between the app and Google Cast, and the seam between the two distributions:
 * `play` binds the Play services implementation (`src/play/`), `oss` one whose [state] is
 * [CastDeviceState.Unavailable] for good (`src/oss/`). No `com.google.android.gms` type may appear in
 * `src/main/`; [state] staying [CastDeviceState.Unavailable] is what keeps every cast surface —
 * the route button, the casting bar, the receiver route — undrawn and unreached.
 *
 * An abstract class rather than an interface so [state] can stay `internal` with
 * [CastDeviceState].
 */
abstract class CastAvailability {
    /** [CastDeviceState.Unavailable] until (and unless) [initialize] finds a working Cast stack. */
    internal abstract val state: StateFlow<CastDeviceState>

    /**
     * Brings the Cast stack up, once per process; a no-op where there is none.
     *
     * @param context any context; only the application context is retained.
     */
    @MainThread
    abstract fun initialize(context: Context)
}

/** Casting state with no GMS types in it, so the UI can observe it where there is no Cast stack. */
internal sealed interface CastDeviceState {
    /** No Play services, the framework failed to start, or the `oss` build. Draw nothing. */
    data object Unavailable : CastDeviceState

    /** Cast works, but no receiver has been discovered on this network yet. */
    data object NoDevices : CastDeviceState

    data object Available : CastDeviceState

    data object Connecting : CastDeviceState

    /**
     * @property deviceName `null` until the framework publishes one; callers show a generic
     *   "casting" rather than an empty label.
     */
    data class Connected(
        val deviceName: String?,
    ) : CastDeviceState
}
