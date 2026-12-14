package dev.jellyboost.player.cast

import android.content.Context
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import dev.jellyboost.player.model.PlaybackMediaItemSpec
import dev.jellyboost.player.model.PlaybackMediaSource
import dev.jellyboost.player.model.PlaybackSnapshot
import dev.jellyboost.player.session.PlayerEvent
import dev.jellyboost.player.session.PlayerHandle
import dev.jellyboost.player.session.playerEventFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The `oss` [CastAvailability]: there is no Cast stack in this build, so the state is
 * [CastDeviceState.Unavailable] for the life of the process and every cast surface stays undrawn.
 */
@Singleton
internal class NoCastAvailability
    @Inject
    constructor() : CastAvailability() {
        override val state: StateFlow<CastDeviceState> =
            MutableStateFlow<CastDeviceState>(CastDeviceState.Unavailable).asStateFlow()

        override fun initialize(context: Context) = Unit
    }

/** The `oss` [CastSessionMonitor]: no session ever starts, so playback never routes to a receiver. */
@Singleton
internal class NoCastSessionMonitor
    @Inject
    constructor() : CastSessionMonitor {
        override fun start(listener: CastSessionListener) = Unit
    }

/**
 * The `oss` receiver handle. Unreachable — `RoutingPlayerHandle` only switches to it on a session
 * start, which [NoCastSessionMonitor] never reports — and if reached anyway, it refuses the load as a
 * player error rather than pretending to play.
 */
@Singleton
internal class NoCastPlayerHandle
    @Inject
    constructor() : PlayerHandle {
        private val mutableEvents = playerEventFlow()

        override val events: Flow<PlayerEvent> = mutableEvents.asSharedFlow()

        override val player: Player? = null

        override fun prepare(
            spec: PlaybackMediaItemSpec,
            startPositionMs: Long,
            playWhenReady: Boolean,
        ) {
            Timber.w("Cast prepare in a build without Cast, for %s", spec.mediaId)
            mutableEvents.tryEmit(PlayerEvent.Error(PlaybackException.ERROR_CODE_REMOTE_ERROR, NO_CAST))
        }

        override fun play() = Unit

        override fun pause() = Unit

        override fun seekTo(positionMs: Long) = Unit

        override fun snapshot(): PlaybackSnapshot = PlaybackSnapshot(isValid = false)

        override val playWhenReady: Boolean = false

        override fun selectAudioTrack(
            source: PlaybackMediaSource,
            jellyfinIndex: Int,
        ): Boolean = false

        override fun selectSubtitleTrack(
            source: PlaybackMediaSource,
            jellyfinIndex: Int?,
        ): Boolean = false

        override fun setPlaybackSpeed(speed: Float) = Unit

        override val supportsPlaybackSpeed: Boolean = false

        override fun stop() = Unit

        override fun release() = Unit

        private companion object {
            const val NO_CAST = "This build has no Cast support."
        }
    }
