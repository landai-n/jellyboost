package dev.jellyboost.player.trailer

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.view.Surface
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.jellyboost.core.common.trailers.TrailerSource
import dev.jellyboost.core.ui.trailer.TrailerPlayerState
import dev.jellyboost.core.ui.trailer.TrailerPreviewPlayer
import dev.jellyboost.core.ui.trailer.TrailerPreviewPlayerFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A preview player of its own, never the shared `ExoPlayerHandle`: a trailer must not claim the playback handover,
 * the media session or the notification. Its media goes through the app's media data source, whose client puts the
 * session's `Authorization` header on same-origin requests only, so the trailer URL carries no credential.
 *
 * ExoPlayer never handles audio focus here: muted, the preview takes none; with sound it holds a transient grant of
 * its own ([AudioFocus]) and mutes again on any loss.
 */
@UnstableApi
internal class ExoTrailerPreviewPlayer(
    private val context: Context,
    dataSourceFactory: DataSource.Factory,
) : TrailerPreviewPlayer {
    private val mutableState = MutableStateFlow(TrailerPlayerState())
    override val state: StateFlow<TrailerPlayerState> = mutableState.asStateFlow()

    private var player: ExoPlayer? =
        ExoPlayer
            .Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
            .apply {
                setAudioAttributes(MEDIA_AUDIO, false)
                volume = 0f
                repeatMode = Player.REPEAT_MODE_OFF
                playWhenReady = false
                addListener(Listener())
            }

    private val sound =
        TrailerSound(
            focus = AudioFocus(context) { setMuted(true) },
            applyVolume = { volume -> player?.volume = volume },
            onMuted = { muted -> mutableState.update { it.copy(muted = muted) } },
        )

    override fun prepare(source: TrailerSource) {
        val player = player ?: return
        player.setMediaItem(MediaItem.fromUri(source.url))
        player.prepare()
    }

    override fun play() {
        player?.play()
    }

    override fun pause() {
        player?.pause()
    }

    override fun setMuted(muted: Boolean) {
        if (player == null) return
        sound.setMuted(muted)
    }

    override fun setSurface(surface: Surface?) {
        val player = player ?: return
        if (surface == null) player.clearVideoSurface() else player.setVideoSurface(surface)
    }

    override fun positionMs(): Long = player?.currentPosition ?: 0L

    override fun durationMs(): Long = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L

    override fun release() {
        val player = player ?: return
        this.player = null
        sound.release()
        player.release()
    }

    private inner class Listener : Player.Listener {
        override fun onRenderedFirstFrame() {
            mutableState.update { it.copy(firstFrame = true) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) mutableState.update { it.copy(ended = true) }
        }

        override fun onPlayerError(error: PlaybackException) {
            mutableState.update { it.copy(failed = true) }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                val aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                mutableState.update { it.copy(videoAspect = aspect) }
            }
        }
    }

    private companion object {
        val MEDIA_AUDIO: AudioAttributes =
            AudioAttributes
                .Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
    }
}

/** A transient grant: whatever else was playing pauses or ducks for the trailer, then resumes. */
private class AudioFocus(
    context: Context,
    private val onLost: () -> Unit,
) : TrailerFocus {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var held = false

    private val request =
        AudioFocusRequest
            .Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                android.media.AudioAttributes
                    .Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            ).setOnAudioFocusChangeListener { change ->
                if (change < 0) {
                    held = false
                    onLost()
                }
            }.build()

    override fun request(): Boolean {
        if (held) return true
        held = audioManager?.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return held
    }

    override fun abandon() {
        if (!held) return
        held = false
        audioManager?.abandonAudioFocusRequest(request)
    }
}

@Singleton
@UnstableApi
internal class ExoTrailerPreviewPlayerFactory
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val dataSourceFactory: DataSource.Factory,
    ) : TrailerPreviewPlayerFactory {
        override fun create(): TrailerPreviewPlayer = ExoTrailerPreviewPlayer(context, dataSourceFactory)
    }
