package dev.jellyboost.feature.detail.trailer

/**
 * The six conditions of a trailer preview, in the spec's numbering.
 *
 * @property available 1: a Jellyboost server for this session answered 200 or 206 for the title.
 * @property enabled 2: "Play trailers on title pages".
 * @property metered 3: on mobile data or a metered hotspot; [onMobileData] is "Also on mobile data".
 * @property reducedMotion 4: the system's Remove animations; [batterySaver] likewise.
 * @property otherPlayback 5: a film, a cast session or a playing music queue.
 * @property online 6: the server is reachable and the page is not another server's download.
 */
internal data class TrailerConditions(
    val available: Boolean,
    val enabled: Boolean,
    val metered: Boolean,
    val onMobileData: Boolean,
    val reducedMotion: Boolean,
    val batterySaver: Boolean,
    val otherPlayback: Boolean,
    val online: Boolean,
)

internal enum class TrailerMode {
    /** Plays on its own, muted, once the page has been open a second and the hero is on screen. */
    AUTOPLAY,

    /** A "Trailer" button in the hero; a tap plays it, muted. */
    PILL,

    /** Exactly today's page. */
    NONE,
}

/**
 * Conditions 1, 2, 5 and 6 decide whether there is a trailer at all; 3 and 4 only whether it may start on its own.
 * The page being resumed and its hero on screen (the rest of 6) is what an autoplay waits for, not part of this.
 */
internal fun trailerMode(conditions: TrailerConditions): TrailerMode =
    with(conditions) {
        when {
            !enabled || !available || otherPlayback || !online -> TrailerMode.NONE
            (metered && !onMobileData) || reducedMotion || batterySaver -> TrailerMode.PILL
            else -> TrailerMode.AUTOPLAY
        }
    }
