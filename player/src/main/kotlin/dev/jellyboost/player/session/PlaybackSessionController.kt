package dev.jellyboost.player.session

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.di.MainDispatcher
import dev.jellyboost.player.cast.CastStatusHolder
import dev.jellyboost.player.intro.IntroSource
import dev.jellyboost.player.intro.QueuedIntro
import dev.jellyboost.player.model.LocalPlaybackMediaSource
import dev.jellyboost.player.model.PlaybackMediaItemSpec
import dev.jellyboost.player.model.PlaybackMediaSource
import dev.jellyboost.player.model.RemotePlaybackMediaSource
import dev.jellyboost.player.model.ticksToMillis
import dev.jellyboost.player.report.PlaybackReporter
import dev.jellyboost.player.resolve.ExoMediaSourceFactory
import dev.jellyboost.player.resolve.PlaybackResolveRequest
import dev.jellyboost.player.resolve.PlaybackSourceResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Turns a [PlaybackResolveRequest] into a prepared stream, and re-negotiates one without stranding
 * the last.
 *
 * Everything here is `suspend` and nothing here launches: as two racing coroutines, a
 * re-negotiation could reach the server with the new `PlaybackInfo` before `stopEncodingProcess`
 * for the old one, stranding an ffmpeg process. Keep it sequential.
 *
 * [open] deliberately stops at `prepare` and does not suspend afterwards — publishing the source,
 * re-applying the rate and reporting the start belong to the caller, in the window where no player
 * event can yet be attributed to the source that was just replaced.
 */
@Singleton
internal class PlaybackSessionController
    @Inject
    @Suppress("LongParameterList")
    constructor(
        private val resolver: PlaybackSourceResolver,
        private val mediaSourceFactory: ExoMediaSourceFactory,
        private val playerHandle: PlayerHandle,
        private val reporter: PlaybackReporter,
        /**
         * Whether a receiver is in charge, re-read at prepare time: a cast session can start or end
         * while [PlaybackSourceResolver.resolve] is on the wire. The default never casts, so tests
         * never fire the check; Hilt injects the singleton the coordinator writes.
         */
        private val castStatus: CastStatusHolder = CastStatusHolder(),
        private val handover: PlaybackHandover = PlaybackHandover(),
        /**
         * Where player calls made from *inside the relinquish closure* are marshalled to: that
         * closure runs inline in the claimant's context (music's background dispatcher) and Media3
         * throws off the main thread. Deliberately not `.immediate` — resolving the immediate view
         * initializes the platform Main dispatcher, which a plain-JVM test cannot do.
         */
        @MainDispatcher private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
        /**
         * Where the spec is built, because that is where the attached fonts are read. No default,
         * unlike [mainDispatcher]: nothing stops a plain-JVM test from naming its own, and a default
         * would let a caller forget the hop that keeps those file reads off the UI thread.
         */
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        /** Defaulted so a controller built without intros opens exactly as before. */
        private val intros: IntroSource = IntroSource.None,
    ) {
        /**
         * A cast state that changed underneath the resolve forces a re-resolve: preparing anyway
         * would hand the receiver a stream negotiated against this device's decoders (or a `file://`
         * path it cannot reach), and casting has no fallback ladder to recover with.
         */
        suspend fun open(
            request: PlaybackResolveRequest,
            playWhenReady: Boolean,
            withIntros: Boolean = false,
        ): SessionOpenResult =
            coroutineScope {
                // Listed alongside the feature's own `PlaybackInfo`, not after it: the list is one round trip
                // the feature's negotiation would otherwise wait behind.
                val listing = if (withIntros) async { intros.introIds(request.itemId) } else null
                try {
                    openListed(request, playWhenReady, listing)
                } finally {
                    // An open refused before the list was read must not wait for it.
                    listing?.cancel()
                }
            }

        private suspend fun openListed(
            request: PlaybackResolveRequest,
            playWhenReady: Boolean,
            listing: Deferred<List<UUID>>?,
        ): SessionOpenResult {
            val (effective, result) = negotiate(request)
            val resolved = (result as? AppResult.Success)?.value
            val refusal =
                when {
                    result is AppResult.Failure -> SessionOpenResult.ResolveFailed(result.error)
                    // Only another server's download resolves to a file while casting: the receiver can
                    // open neither this device's file nor that server, so it is said before anything is
                    // prepared.
                    effective.castTarget && resolved is LocalPlaybackMediaSource -> SessionOpenResult.NotCastable
                    else -> null
                }
            if (refusal != null || resolved == null) return refusal ?: SessionOpenResult.UnsupportedSource

            // On IO, not here: building the spec reads every attached font off disk, and `open` runs on
            // the main thread — `prepare` below has to, since Media3 binds the player to this looper.
            val spec =
                withContext(ioDispatcher) { mediaSourceFactory.create(resolved) }
                    ?: return SessionOpenResult.UnsupportedSource

            val queued = listing?.let { queueIntros(it, resolved, effective) }.orEmpty()
            // The intros' listing and negotiation are more suspensions a cast session can start or end in —
            // whether or not any intro came of them — and the feature was negotiated for the player routing
            // chose before them: start over, without intros.
            return if (listing != null && castStatus.isCasting != effective.castTarget) {
                openListed(request.copy(castTarget = castStatus.isCasting), playWhenReady, listing = null)
            } else {
                // Must stay immediately before `prepare`: it suspends until whatever held the player
                // has closed its own server session, so a music queue's stop report lands before this
                // film's start report.
                claimPlayer(resolved, queued)
                prepareOpened(resolved, spec, queued, playWhenReady)
            }
        }

        /** The resolve, repeated while the cast state flips under it — up to [MAX_CAST_REROUTES] times. */
        private suspend fun negotiate(
            request: PlaybackResolveRequest,
        ): Pair<PlaybackResolveRequest, AppResult<PlaybackMediaSource>> {
            var effective = request
            var outcome = resolver.resolve(effective)
            var reroutes = 0
            while (outcome is AppResult.Success &&
                castStatus.isCasting != effective.castTarget &&
                reroutes < MAX_CAST_REROUTES
            ) {
                reroutes++
                val casting = castStatus.isCasting
                Timber.i(
                    "Cast session %s mid-resolve; re-negotiating %s for %s",
                    if (casting) "started" else "ended",
                    effective.itemId,
                    if (casting) "the receiver" else "this device",
                )
                effective = effective.copy(castTarget = casting)
                outcome = resolver.resolve(effective)
            }
            return effective to outcome
        }

        /**
         * Registers how this video session is closed when music claims the player. Inside the closure the
         * stop report must complete before the player is let go. Whichever item the player is on is the one
         * whose session is closed: an intro's position is never the feature's, and the feature never started
         * while an intro played. Mid-intro, every entry queued after the one playing — later intros, then the
         * feature — may already be buffering, so each has its encoder killed.
         */
        private suspend fun claimPlayer(
            resolved: PlaybackMediaSource,
            queued: List<QueuedIntro>,
        ) {
            handover.claim(PlaybackKind.VIDEO) {
                try {
                    val snapshot = withContext(mainDispatcher) { playerHandle.snapshot() }
                    val playing = queued.indexOfFirst { snapshot.mediaId == it.source.itemId.toString() }
                    if (playing >= 0) {
                        reporter.reportIntroStop(queued[playing].source, snapshot)
                        queued.drop(playing + 1).forEach { reporter.stopTranscoding(it.source) }
                        reporter.stopTranscoding(resolved)
                    } else {
                        reporter.reportStop(resolved, snapshot)
                    }
                } finally {
                    // A cancelled report (a leave's goodbye budget) must still stop the film.
                    withContext(NonCancellable + mainDispatcher) { playerHandle.stop() }
                }
            }
        }

        /**
         * The source travels alongside the spec: a cast receiver needs more of the negotiation than its URL
         * carries. A handle that cannot queue has prepared the feature alone, and the result then says so.
         */
        private fun prepareOpened(
            resolved: PlaybackMediaSource,
            spec: PlaybackMediaItemSpec,
            queued: List<QueuedIntro>,
            playWhenReady: Boolean,
        ): SessionOpenResult.Opened {
            if (queued.isNotEmpty()) {
                val inPlaylist = playerHandle.prepareWithIntros(queued.map { it.spec }, resolved, spec, playWhenReady)
                val played = if (inPlaylist) queued.map { it.source } else emptyList()
                return SessionOpenResult.Opened(resolved, played)
            }
            playerHandle.prepare(
                source = resolved,
                spec = spec,
                startPositionMs = resolved.startPositionTicks.ticksToMillis(),
                playWhenReady = playWhenReady,
            )
            return SessionOpenResult.Opened(resolved)
        }

        /**
         * Intros only ahead of a streamed feature on this device, played from its start: a downloaded file
         * means offline or nearly, a receiver loads one item, and a resume is someone already into the film.
         * Re-checked here rather than trusted from the caller, since a cast session can start while the
         * feature resolves.
         */
        private suspend fun queueIntros(
            listing: Deferred<List<UUID>>,
            resolved: PlaybackMediaSource,
            effective: PlaybackResolveRequest,
        ): List<QueuedIntro> {
            val feature =
                (resolved as? RemotePlaybackMediaSource)?.takeIf {
                    it.startPositionTicks == 0L && !effective.castTarget && !castStatus.isCasting
                }
            if (feature == null) {
                listing.cancel()
                return emptyList()
            }
            return intros.resolve(listing.await(), feature)
        }

        /**
         * Reopens the item under new terms, stopping the outgoing transcode **first**. Every
         * re-negotiation goes through here so that order cannot be forgotten at a call site.
         */
        suspend fun reopen(
            previous: PlaybackMediaSource,
            request: PlaybackResolveRequest,
            playWhenReady: Boolean,
        ): SessionOpenResult {
            reporter.stopTranscoding(previous)
            return open(request, playWhenReady)
        }

        /**
         * Must be called from `PlayerViewModel`'s teardown: otherwise the relinquish registered by
         * [open] stays armed and the next music `play()` re-reports a stop for a closed session.
         */
        fun endVideoSession() {
            handover.releaseNow(PlaybackKind.VIDEO)
        }

        private companion object {
            /** One flip is the real case; the cap only stops a flapping session spinning forever. */
            const val MAX_CAST_REROUTES = 2
        }
    }

internal sealed interface SessionOpenResult {
    /**
     * The player is prepared on [source]; the caller owns publishing and reporting it.
     *
     * @property intros the intros queued ahead of [source] in the same playlist, in play order; empty when
     *   the feature plays alone. The player starts on the first of them, not on [source].
     */
    data class Opened(
        val source: PlaybackMediaSource,
        val intros: List<PlaybackMediaSource> = emptyList(),
    ) : SessionOpenResult

    data class ResolveFailed(
        val error: AppError,
    ) : SessionOpenResult

    /** The source resolved, but nothing on this device can be pointed at it. */
    data object UnsupportedSource : SessionOpenResult

    /** Another server's download, asked for while casting: it plays here only once the cast ends. */
    data object NotCastable : SessionOpenResult
}
