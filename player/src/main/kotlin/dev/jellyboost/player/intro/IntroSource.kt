package dev.jellyboost.player.intro

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.runCatchingUnlessCancelled
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.player.api.PlayerApi
import dev.jellyboost.player.model.PlaybackMediaItemSpec
import dev.jellyboost.player.model.RemotePlaybackMediaSource
import dev.jellyboost.player.resolve.ExoMediaSourceFactory
import dev.jellyboost.player.resolve.PlaybackInfoResolver
import dev.jellyboost.player.resolve.PlaybackResolveRequest
import dev.jellyboost.player.tracks.NO_SUBTITLES
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.sdk.model.api.MediaType
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** An intro ready to queue ahead of a feature: its own negotiated source and the media item built from it. */
internal data class QueuedIntro(
    val source: RemotePlaybackMediaSource,
    val spec: PlaybackMediaItemSpec,
)

/**
 * Where the intros played ahead of a feature come from. Both halves are best effort and never throw: an
 * intro is decoration, and every failure — 404, 5xx, a timeout, no network — means "no intros" and the
 * feature plays straight away. None is retried: the feature cannot wait for a second attempt.
 */
internal interface IntroSource {
    /** The ids `GET /Items/{id}/Intros` lists for [itemId], in order; empty on any failure. */
    suspend fun introIds(itemId: UUID): List<UUID>

    /**
     * Negotiates each intro under [feature]'s quality terms, dropping any that fail. `PlaybackInfo` starts no
     * encoder on its own (the stream request does), so an intro dropped here leaves nothing on the server.
     */
    suspend fun resolve(
        ids: List<UUID>,
        feature: RemotePlaybackMediaSource,
    ): List<QueuedIntro>

    /** For a controller built without intros (every test that does not exercise them). */
    object None : IntroSource {
        override suspend fun introIds(itemId: UUID): List<UUID> = emptyList()

        override suspend fun resolve(
            ids: List<UUID>,
            feature: RemotePlaybackMediaSource,
        ): List<QueuedIntro> = emptyList()
    }
}

/**
 * The stock endpoint only: `GET /Items/{id}/Intros` answers on an unmodified Jellyfin server, empty unless an
 * intro provider is installed.
 */
@Singleton
internal class ServerIntroSource
    @Inject
    constructor(
        private val api: PlayerApi,
        private val resolver: PlaybackInfoResolver,
        private val mediaSourceFactory: ExoMediaSourceFactory,
        private val connectionState: ConnectionStateProvider,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : IntroSource {
        /** Overridable so a test can run the budget out without waiting for it. */
        internal var budget: Duration = INTRO_BUDGET

        override suspend fun introIds(itemId: UUID): List<UUID> {
            if (!connectionState.state.value.isOnline) return emptyList()
            val listed =
                runCatchingUnlessCancelled { withTimeoutOrNull(budget) { api.getIntros(itemId) } }
                    .onFailure { Timber.w(it, "Could not list the intros for %s; playing it without", itemId) }
                    .getOrNull()
            if (listed == null) Timber.i("No intro list for %s within %s; playing it without", itemId, budget)
            return listed
                .orEmpty()
                .filter { it.mediaType == MediaType.VIDEO && it.id != itemId }
                .map { it.id }
                .distinct()
                .take(MAX_INTROS)
        }

        override suspend fun resolve(
            ids: List<UUID>,
            feature: RemotePlaybackMediaSource,
        ): List<QueuedIntro> {
            if (ids.isEmpty()) return emptyList()
            val resolved =
                withTimeoutOrNull(budget) {
                    coroutineScope { ids.map { id -> async { resolveOne(id, feature) } }.awaitAll() }
                }
            if (resolved ==
                null
            ) {
                Timber.i("Intros for %s took longer than %s; playing it without", feature.itemId, budget)
            }
            return resolved.orEmpty().filterNotNull()
        }

        private suspend fun resolveOne(
            id: UUID,
            feature: RemotePlaybackMediaSource,
        ): QueuedIntro? {
            val request =
                PlaybackResolveRequest(
                    itemId = id,
                    // The feature's cap, already measured when it is Auto: no second bitrate test per intro.
                    maxStreamingBitrate = feature.maxStreamingBitrate,
                    // No subtitles: a burned-in one would force a transcode of a trailer nobody reads.
                    subtitleStreamIndex = NO_SUBTITLES,
                )
            val source =
                when (val outcome = resolver.resolve(request)) {
                    is AppResult.Success -> outcome.value
                    is AppResult.Failure -> {
                        Timber.w("Dropping intro %s: %s", id, outcome.error)
                        return null
                    }
                }
            val spec = withContext(ioDispatcher) { mediaSourceFactory.create(source) } ?: return null
            return QueuedIntro(source, spec)
        }

        companion object {
            /** Each half's ceiling: the user is looking at a spinner until the playlist is prepared. */
            val INTRO_BUDGET: Duration = 5.seconds

            /** A cinema-mode provider can list many; each is one `PlaybackInfo` before the first frame. */
            const val MAX_INTROS = 5
        }
    }
