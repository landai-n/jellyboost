package dev.jellyboost.core.ui.trailer

import android.view.Surface
import androidx.annotation.MainThread
import dev.jellyboost.core.common.trailers.TrailerSource
import kotlinx.coroutines.flow.StateFlow

/**
 * A player for one page's trailer preview, implemented by `:player` so a feature never sees Media3 or the player's
 * shared instance. It owns its own decoder and never touches the app's playback session or its audio focus while
 * muted. Main thread only; nothing plays until [play].
 */
@MainThread
interface TrailerPreviewPlayer {
    val state: StateFlow<TrailerPlayerState>

    /** Loads [source] paused and muted, rendering its first frame onto the surface once there is one. */
    fun prepare(source: TrailerSource)

    fun play()

    fun pause()

    /**
     * Unmuting asks for transient audio focus first and stays muted when it is refused; losing focus later mutes
     * again. Muting gives the focus back. [TrailerPlayerState.muted] says which happened.
     */
    fun setMuted(muted: Boolean)

    fun setSurface(surface: Surface?)

    fun positionMs(): Long

    /** `0` until known. */
    fun durationMs(): Long

    /** Stops, gives back any audio focus and frees the decoder. Every other call is a no-op afterwards. */
    fun release()
}

/**
 * @property firstFrame the first picture is on the surface.
 * @property ended played to its end; it never loops.
 * @property failed could not load or stopped with an error.
 * @property videoAspect width over height once the video's size is known.
 */
data class TrailerPlayerState(
    val firstFrame: Boolean = false,
    val ended: Boolean = false,
    val failed: Boolean = false,
    val muted: Boolean = true,
    val videoAspect: Float? = null,
)

fun interface TrailerPreviewPlayerFactory {
    @MainThread
    fun create(): TrailerPreviewPlayer
}
