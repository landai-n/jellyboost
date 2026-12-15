package dev.jellyboost.player.trailer

/** The transient audio focus a trailer with sound holds. */
internal interface TrailerFocus {
    /** `true` when held, already or now. */
    fun request(): Boolean

    fun abandon()
}

/**
 * A trailer's sound: muted asks nothing of the system; sound on asks for [focus] first and stays muted when it is
 * refused; muting, a focus loss (the caller routes it to [setMuted]`(true)`) and [release] give the focus back.
 */
internal class TrailerSound(
    private val focus: TrailerFocus,
    private val applyVolume: (Float) -> Unit,
    private val onMuted: (Boolean) -> Unit,
) {
    fun setMuted(muted: Boolean) {
        val nowMuted = muted || !focus.request()
        if (nowMuted) focus.abandon()
        applyVolume(if (nowMuted) 0f else 1f)
        onMuted(nowMuted)
    }

    fun release() {
        focus.abandon()
    }
}
