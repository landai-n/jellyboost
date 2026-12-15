package dev.jellyboost.feature.detail.trailer

import android.view.Surface
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf

/** Where the hero's trailer is, in the States board's terms. */
internal enum class TrailerStage {
    /** States 7 and 8, and state 1 before anything is decided: the backdrop, nothing else. */
    NONE,

    /** State 1: loading under the backdrop, invisible, no indicator. */
    PREPARING,

    /** States 2 and 3. */
    PLAYING,

    /** State 4. */
    PAUSED,

    /** State 6: the "Trailer" button. */
    PILL,

    /** State 5: played to its end; the "Replay trailer" button. */
    REPLAY,
}

/** What the hero draws of its trailer, apart from the progress ([TrailerProgress]), which ticks. */
@Immutable
internal data class TrailerUi(
    val stage: TrailerStage = TrailerStage.NONE,
    val muted: Boolean = true,
    /** Width over height; `null` until the video's size is known, when the picture fills the hero's own ratio. */
    val videoAspect: Float? = null,
    /**
     * The button ([TrailerStage.PILL] or [TrailerStage.REPLAY]) a tap started this load from: while
     * [TrailerStage.PREPARING] it stays drawn, disabled, so TalkBack's focus is not dropped; `null` for an autoplay.
     */
    val tappedFrom: TrailerStage? = null,
    /** What TalkBack is told, politely, about the last change; `null` when there is nothing to say. */
    val notice: TrailerNotice? = null,
) {
    /** The video surface is in the hero: loading behind the backdrop, or drawn over it. */
    val surfaceAttached: Boolean get() = stage == TrailerStage.PREPARING || videoShown

    /** The video is drawn over the backdrop, faded in. */
    val videoShown: Boolean get() = stage == TrailerStage.PLAYING || stage == TrailerStage.PAUSED

    /** Playing, like any video, so a trailer longer than the screen timeout is not dimmed or put to sleep. */
    val keepsScreenOn: Boolean get() = stage == TrailerStage.PLAYING
}

internal enum class TrailerNotice {
    /** It started, muted. */
    PLAYING,

    /** It played to its end. */
    FINISHED,

    /** A load the user asked for failed; an autoplay that fails says nothing (state 8). */
    FAILED,
}

@Immutable
internal data class TrailerProgress(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
) {
    val fraction: Float
        get() = if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

/** Everything the hero needs of its trailer: what to draw, the ticking progress (read at the button only), the taps. */
@Immutable
internal class HeroTrailer(
    val ui: TrailerUi,
    val progress: State<TrailerProgress>,
    val handlers: TrailerHandlers,
) {
    companion object {
        val None = HeroTrailer(TrailerUi(), mutableStateOf(TrailerProgress()), TrailerHandlers.None)
    }
}

/** The trailer's taps, built once per page. */
@Immutable
internal class TrailerHandlers(
    val onSoundButton: () -> Unit,
    val onPause: () -> Unit,
    val onPlayPill: () -> Unit,
    val onSurface: (Surface) -> Unit,
    val onSurfaceGone: (Surface) -> Unit,
) {
    companion object {
        val None = TrailerHandlers({}, {}, {}, {}, {})
    }
}
