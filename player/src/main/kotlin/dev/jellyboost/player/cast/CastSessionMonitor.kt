package dev.jellyboost.player.cast

/**
 * What the cast coordinator learns of receiver sessions. `play` watches the Cast framework
 * (`GmsCastSessionMonitor`); `oss` never reports a session, so nothing ever routes to a receiver.
 */
internal interface CastSessionMonitor {
    /**
     * Starts watching, once; [listener] is called on the main thread.
     *
     * An already-connected session is reported as a start: the framework does not replay it, so connecting
     * before opening an item would otherwise never route to the receiver.
     */
    fun start(listener: CastSessionListener)

    /** Ends the current session and stops the receiver — the cast dialog's "Stop casting". */
    fun endSession() = Unit
}

internal interface CastSessionListener {
    /** @param modelName input to `CastReceiverClass.fromModelName`; the default classifies as the legacy profile. */
    fun onSessionStarted(
        deviceName: String?,
        modelName: String? = null,
    )

    fun onSessionEnded()

    /**
     * The receiver is unreachable but the session is not over; a resume arrives as [onSessionStarted]
     * for the same session, a failure as [onSessionEnded].
     */
    fun onSessionSuspended() = Unit
}
