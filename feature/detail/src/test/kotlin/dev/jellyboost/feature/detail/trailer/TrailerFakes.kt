package dev.jellyboost.feature.detail.trailer

import android.view.Surface
import dev.jellyboost.core.common.playback.PlaybackActivity
import dev.jellyboost.core.common.trailers.PreviewEnvironment
import dev.jellyboost.core.common.trailers.TrailerLookup
import dev.jellyboost.core.common.trailers.TrailerPreferences
import dev.jellyboost.core.common.trailers.TrailerRepository
import dev.jellyboost.core.common.trailers.TrailerSettings
import dev.jellyboost.core.common.trailers.TrailerSource
import dev.jellyboost.core.ui.trailer.TrailerPlayerState
import dev.jellyboost.core.ui.trailer.TrailerPreviewPlayer
import dev.jellyboost.core.ui.trailer.TrailerPreviewPlayerFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal const val TRAILER_ITEM_ID = "0000000000000000000000000000a001"

internal val TrailerAt = TrailerSource(itemId = TRAILER_ITEM_ID, url = "http://192.168.1.10:8096/trailer")

internal class FakeTrailerRepository(
    var answer: TrailerLookup = TrailerLookup.Available(TrailerAt),
) : TrailerRepository {
    val asked = mutableListOf<String>()

    override suspend fun lookup(itemId: String): TrailerLookup {
        asked += itemId
        return answer
    }
}

internal class FakeTrailerPreferences(
    settings: TrailerSettings = TrailerSettings(),
) : TrailerPreferences {
    override val settings = MutableStateFlow(settings)
}

internal class FakePreviewEnvironment : PreviewEnvironment {
    override val metered = MutableStateFlow(false)
    override val online = MutableStateFlow(true)
    var reducedMotion = false
    var batterySaver = false

    override fun reducedMotion(): Boolean = reducedMotion

    override fun batterySaver(): Boolean = batterySaver
}

internal class FakePlaybackActivity : PlaybackActivity {
    override val busy = MutableStateFlow(false)
}

/** Records what the controller asked; the test drives [state] as the real player's listener would. */
internal class FakeTrailerPlayer(
    var grantFocus: Boolean,
) : TrailerPreviewPlayer {
    override val state = MutableStateFlow(TrailerPlayerState())
    val calls = mutableListOf<String>()
    var prepared: TrailerSource? = null
    var attachedSurface: Surface? = null
    var released = false
    var position = 0L
    var duration = 0L

    /** Asked for audio focus at least once. */
    var focusRequested = false

    /** Holds the transient grant now, as the real player's sound does: sound on and playing. */
    var focusHeld = false

    override fun prepare(source: TrailerSource) {
        calls += "prepare"
        prepared = source
    }

    override fun play() {
        calls += "play"
        if (!state.value.muted && !focusHeld) {
            focusHeld = grantFocus
            if (!grantFocus) state.update { it.copy(muted = true) }
        }
    }

    override fun pause() {
        calls += "pause"
        focusHeld = false
    }

    override fun setMuted(muted: Boolean) {
        calls += "setMuted($muted)"
        if (!muted) focusRequested = true
        focusHeld = !muted && grantFocus
        state.update { it.copy(muted = muted || !grantFocus) }
    }

    override fun setSurface(surface: Surface?) {
        attachedSurface = surface
    }

    override fun positionMs(): Long = position

    override fun durationMs(): Long = duration

    override fun release() {
        calls += "release"
        released = true
        focusHeld = false
    }

    fun firstFrame(aspect: Float? = 16f / 9f) = state.update { it.copy(firstFrame = true, videoAspect = aspect) }

    fun end() = state.update { it.copy(ended = true) }

    fun fail() = state.update { it.copy(failed = true) }
}

internal class FakeTrailerPlayerFactory(
    var grantFocus: Boolean = true,
) : TrailerPreviewPlayerFactory {
    val created = mutableListOf<FakeTrailerPlayer>()
    val last: FakeTrailerPlayer get() = created.last()

    override fun create(): TrailerPreviewPlayer = FakeTrailerPlayer(grantFocus).also { created += it }
}
