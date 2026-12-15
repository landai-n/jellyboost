package dev.jellyboost.core.common.playback

import kotlinx.coroutines.flow.Flow

/** Implemented by `:player`, like [ActivePlayback], for features that must stay quiet while something plays. */
interface PlaybackActivity {
    /**
     * `true` while a film owns the player, a cast session is connected or a film is held on the television, or a
     * music queue is playing (a paused or parked queue is not). Current value first, then changes.
     */
    val busy: Flow<Boolean>
}
