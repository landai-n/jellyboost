package dev.jellyboost.core.common.trailers

import kotlinx.coroutines.flow.Flow

/** What the device says about playing a video nobody asked for. */
interface PreviewEnvironment {
    /** `true` on mobile data or a metered hotspot; `false` with no network. Current value first, then changes. */
    val metered: Flow<Boolean>

    /** The signed-in server is reachable. Current value first, then changes. */
    val online: Flow<Boolean>

    /** The system's Remove animations (animator duration scale 0), read now. */
    fun reducedMotion(): Boolean

    /** Battery saver, read now. */
    fun batterySaver(): Boolean
}
