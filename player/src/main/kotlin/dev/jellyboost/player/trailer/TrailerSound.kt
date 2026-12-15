package dev.jellyboost.player.trailer

/** The platform's audio focus for one transient request, made and given back as a whole. */
internal interface AudioFocusPort {
    /** `true` when granted. */
    fun request(): Boolean

    fun abandon()
}

/**
 * A trailer's sound: muted asks nothing of the system; sound on asks for the [port]'s transient focus first and stays
 * muted when it is refused. Muting, any focus loss (transient and ducking ones included, [onFocusChange]) and
 * [release] mute and give the request back, so the app the trailer interrupted gets its focus back. [pause] gives it
 * back too but keeps the sound-on choice; [resume] asks again and resumes muted when refused.
 */
internal class TrailerSound(
    private val port: AudioFocusPort,
    private val applyVolume: (Float) -> Unit,
    private val onMuted: (Boolean) -> Unit,
) {
    private var held = false
    private var soundOn = false

    fun setMuted(muted: Boolean) {
        val nowMuted = muted || !request()
        if (nowMuted) abandon()
        soundOn = !nowMuted
        applyVolume(if (nowMuted) 0f else 1f)
        onMuted(nowMuted)
    }

    fun pause() {
        abandon()
    }

    fun resume() {
        if (soundOn && !held) setMuted(false)
    }

    /** What the platform's focus listener reports: every negative change is a loss. */
    fun onFocusChange(change: Int) {
        if (change < 0) setMuted(true)
    }

    fun release() {
        abandon()
    }

    private fun request(): Boolean {
        if (!held) held = port.request()
        return held
    }

    private fun abandon() {
        if (!held) return
        held = false
        port.abandon()
    }
}
