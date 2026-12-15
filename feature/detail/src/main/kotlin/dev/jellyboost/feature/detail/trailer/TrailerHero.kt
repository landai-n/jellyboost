package dev.jellyboost.feature.detail.trailer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.AndroidEmbeddedExternalSurface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.jellyboost.core.ui.component.GhostPillButton
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.JellyfinTypeExtras
import dev.jellyboost.core.ui.theme.OverMedia
import dev.jellyboost.feature.detail.R

/**
 * The video, between the backdrop's image and its scrim, centre-cropped to fill the hero like the image. Composed from
 * the first load on for as long as the hero is: invisible while loading and after the trailer, fading in and out
 * over [FADE_MS]. Kept rather than removed when a trailer ends: on the test tablet the first tap after its
 * `TextureView` went away did nothing, so "Replay trailer" needed two. A tap on it pauses while it is shown.
 * Silent to TalkBack and never focusable: the round button says and does everything.
 */
@Composable
internal fun TrailerVideo(
    ui: TrailerUi,
    handlers: TrailerHandlers,
) {
    val hosted = remember { Hosted() }
    if (ui.surfaceAttached) hosted.once = true
    if (!hosted.once) return
    val alpha =
        animateFloatAsState(
            targetValue = if (ui.videoShown) 1f else 0f,
            animationSpec = tween(durationMillis = FADE_MS),
            label = "trailerFade",
        )
    val taps =
        if (ui.videoShown) {
            Modifier.pointerInput(handlers) { detectTapGestures { handlers.onPause() } }
        } else {
            Modifier
        }
    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxSize()
                .clipToBounds()
                .graphicsLayer { this.alpha = alpha.value }
                .clearAndSetSemantics {}
                .then(taps),
    ) {
        val frame = maxWidth / maxHeight
        val aspect = ui.videoAspect ?: frame
        val width = if (aspect > frame) maxHeight * aspect else maxWidth
        val height = if (aspect > frame) maxHeight else maxWidth / aspect
        AndroidEmbeddedExternalSurface(modifier = Modifier.align(Alignment.Center).requiredSize(width, height)) {
            onSurface { surface, _, _ ->
                handlers.onSurface(surface)
                surface.onDestroyed { handlers.onSurfaceGone(this) }
            }
        }
    }
}

/** Set on the first load and never cleared: see [TrailerVideo]. */
private class Hosted {
    var once = false
}

/** The "TRAILER" chip, top-left of the hero while the video is on screen. Decorative: TalkBack skips it. */
@Composable
internal fun TrailerEyebrow(
    ui: TrailerUi,
    modifier: Modifier = Modifier,
) {
    if (!ui.videoShown) return
    Row(
        modifier =
            modifier
                .clearAndSetSemantics {}
                .clip(CircleShape)
                .background(ControlFill)
                .padding(horizontal = Dimens.SpaceMedium, vertical = Dimens.SpaceExtraSmall),
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(Color.White))
        Text(
            text = stringResource(R.string.detail_trailer_eyebrow),
            style = JellyfinTypeExtras.Eyebrow,
            color = OverMedia.Title,
        )
    }
}

/**
 * At the round button's place: the button with its progress ring while the trailer is on screen, "Trailer" (state 6)
 * or "Replay trailer" (state 5) otherwise, nothing in every other state. A pill the user tapped stays, disabled and
 * saying "Loading trailer", until the trailer shows, so TalkBack keeps its place. Beside it, a polite live region
 * says what changed ([TrailerNotice]).
 *
 * @param progress read only here, so the page does not recompose on every tick.
 */
@Composable
internal fun TrailerButton(
    ui: TrailerUi,
    progress: State<TrailerProgress>,
    handlers: TrailerHandlers,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        TrailerNoticeRegion(notice = ui.notice)
        val pill = if (ui.stage == TrailerStage.PREPARING) ui.tappedFrom else ui.stage
        when {
            ui.videoShown -> SoundButton(ui = ui, progress = progress, handlers = handlers)
            pill == TrailerStage.PILL || pill == TrailerStage.REPLAY ->
                TrailerPill(
                    replay = pill == TrailerStage.REPLAY,
                    loading = ui.stage == TrailerStage.PREPARING,
                    onClick = handlers.onPlayPill,
                )
        }
    }
}

/** One call site for both pills and their loading state, so the node TalkBack is on survives the tap. */
@Composable
private fun TrailerPill(
    replay: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
) {
    GhostPillButton(
        text = stringResource(if (replay) R.string.detail_trailer_replay else R.string.detail_trailer_play),
        onClick = onClick,
        enabled = !loading,
        leadingIcon = if (replay) Icons.Filled.Replay else Icons.Filled.PlayArrow,
        small = true,
        overMedia = true,
        contentDescription =
            stringResource(
                if (replay) R.string.detail_trailer_replay_description else R.string.detail_trailer_play_description,
            ),
        stateDescription = if (loading) stringResource(R.string.detail_trailer_loading) else null,
    )
}

/**
 * Always in place and silent until there is something to say, so the change of its words is what TalkBack announces.
 */
@Composable
private fun TrailerNoticeRegion(notice: TrailerNotice?) {
    val text =
        when (notice) {
            TrailerNotice.PLAYING -> stringResource(R.string.detail_trailer_notice_playing)
            TrailerNotice.FINISHED -> stringResource(R.string.detail_trailer_notice_finished)
            TrailerNotice.FAILED -> stringResource(R.string.detail_trailer_notice_failed)
            null -> null
        }
    Box(
        modifier =
            Modifier.size(1.dp).semantics {
                liveRegion = LiveRegionMode.Polite
                if (text != null) contentDescription = text
            },
    )
}

@Composable
private fun SoundButton(
    ui: TrailerUi,
    progress: State<TrailerProgress>,
    handlers: TrailerHandlers,
) {
    val current = progress.value
    val paused = ui.stage == TrailerStage.PAUSED
    val description = soundButtonDescription(paused = paused, muted = ui.muted, progress = current)
    val pauseLabel = stringResource(R.string.detail_trailer_pause)
    Box(
        modifier =
            Modifier
                .size(Dimens.MinTouchTarget)
                .clip(CircleShape)
                .background(ControlFill)
                .clickable(onClick = handlers.onSoundButton)
                .semantics {
                    contentDescription = description
                    role = Role.Button
                    if (!paused) {
                        customActions =
                            listOf(
                                CustomAccessibilityAction(pauseLabel) {
                                    handlers.onPause()
                                    true
                                },
                            )
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        ProgressRing(fraction = current.fraction)
        Icon(
            imageVector =
                when {
                    paused -> Icons.Filled.PlayArrow
                    ui.muted -> Icons.AutoMirrored.Filled.VolumeOff
                    else -> Icons.AutoMirrored.Filled.VolumeUp
                },
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(IconSize),
        )
    }
}

/** Track white 22 %, progress white, from twelve o'clock. */
@Composable
private fun ProgressRing(fraction: Float) {
    Canvas(modifier = Modifier.fillMaxSize().padding(RingInset)) {
        val stroke = RingStroke.toPx()
        val inset = stroke / 2
        val arcSize = Size(size.width - stroke, size.height - stroke)
        drawArc(
            color = RingTrack,
            startAngle = 0f,
            sweepAngle = FULL_CIRCLE,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(stroke),
        )
        drawArc(
            color = Color.White,
            startAngle = RING_START,
            sweepAngle = FULL_CIRCLE * fraction,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(stroke),
        )
    }
}

/** "Trailer muted, 0:41 of 2:10. Turn sound on", and its sound-on and paused variants. */
@Composable
private fun soundButtonDescription(
    paused: Boolean,
    muted: Boolean,
    progress: TrailerProgress,
): String {
    val position = clockTime(progress.positionMs)
    val duration = clockTime(progress.durationMs)
    return when {
        paused -> stringResource(R.string.detail_trailer_paused_description, position)
        muted -> stringResource(R.string.detail_trailer_muted_description, position, duration)
        else -> stringResource(R.string.detail_trailer_sound_on_description, position, duration)
    }
}

/** `m:ss`, or `h:mm:ss` past an hour; the digits are not localised, like the player's own clock. */
internal fun clockTime(ms: Long): String {
    val total = (ms.coerceAtLeast(0L) / MS_PER_SECOND)
    val hours = total / SECONDS_PER_HOUR
    val minutes = (total % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = (total % SECONDS_PER_MINUTE).toString().padStart(2, '0')
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$seconds" else "$minutes:$seconds"
}

internal const val FADE_MS = 400
private const val MS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60L
private const val SECONDS_PER_HOUR = 3_600L
private const val FULL_CIRCLE = 360f
private const val RING_START = -90f
private val ControlFill = Color.Black.copy(alpha = 0.38f)
private val RingTrack = Color.White.copy(alpha = 0.22f)
private val RingStroke = 2.5.dp
private val RingInset = 3.dp
private val IconSize = 22.dp
