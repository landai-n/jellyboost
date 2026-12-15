package dev.jellyboost.core.common.trailers

import kotlinx.coroutines.flow.Flow

/** The two Settings switches of "Trailer previews", app-wide (not per server). */
interface TrailerPreferences {
    /** Emits the stored value on collection, then on every change. */
    val settings: Flow<TrailerSettings>
}

/**
 * @property enabled "Play trailers on title pages", on by default.
 * @property onMobileData "Also on mobile data", off by default; means nothing while [enabled] is off.
 */
data class TrailerSettings(
    val enabled: Boolean = true,
    val onMobileData: Boolean = false,
)
