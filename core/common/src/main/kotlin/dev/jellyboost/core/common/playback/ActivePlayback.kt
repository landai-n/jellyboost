package dev.jellyboost.core.common.playback

/**
 * What is playing on this device right now, for a feature that is about to stop it — an account switch asks
 * before it does (confirm-and-stop). Implemented by `:player`, which owns both the film and the music queue;
 * the stop itself happens as the session is left (`SignOutHook`), not here.
 */
interface ActivePlayback {
    /** `null` when nothing is playing. A paused music queue is not playing; a loaded film is. */
    fun current(): NowPlaying?
}

data class NowPlaying(
    val kind: Kind,
    /** What to name in "Playback will stop" copy; `null` when the player does not know it. */
    val title: String?,
) {
    enum class Kind {
        VIDEO,
        MUSIC,
    }
}
