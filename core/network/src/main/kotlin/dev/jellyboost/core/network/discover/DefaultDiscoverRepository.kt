package dev.jellyboost.core.network.discover

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.discover.DiscoverDetails
import dev.jellyboost.core.common.discover.DiscoverGenre
import dev.jellyboost.core.common.discover.DiscoverLive
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverMeta
import dev.jellyboost.core.common.discover.DiscoverPage
import dev.jellyboost.core.common.discover.DiscoverRefusal
import dev.jellyboost.core.common.discover.DiscoverRepository
import dev.jellyboost.core.common.discover.DiscoverRequestOutcome
import dev.jellyboost.core.common.discover.DiscoverSort
import dev.jellyboost.core.common.distribution.DistributionFeatures
import dev.jellyboost.core.common.map
import dev.jellyboost.core.common.runCatchingUnlessCancelled
import dev.jellyboost.core.network.ApiClientProvider
import dev.jellyboost.core.network.SessionStateHolder
import dev.jellyboost.core.network.capabilities.ServerCapabilitiesRepository
import dev.jellyboost.core.network.capabilities.ServerKind
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.core.network.jellyboost.JellyboostApi
import dev.jellyboost.core.network.jellyboost.JellyboostDiscoverRequestDto
import dev.jellyboost.core.network.jellyboost.jellyboostServerMessage
import dev.jellyboost.core.network.jellyboost.jellyboostStatus
import dev.jellyboost.core.network.model.SessionIdentity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [DiscoverRepository] over the seam. Nothing is sent unless all hold: the distribution has acquisition features,
 * the gate says Jellyboost for the signed-in session, and, for [meta], the app is online.
 *
 * [meta] reads `GET Discover/Rows` once per session while observed, classified as:
 * - 200 → Discover, kept for the rest of the session;
 * - 404 (no Discover), 503 (not set up), 401/403 and any other 4xx → absent for the rest of the session: asking
 *   again gets the same answer;
 * - no answer, any other 5xx, 408, 429 → absent for now, asked again with capped exponential backoff.
 *
 * A request and a search again run to their end on the application's scope, so leaving the sheet does not
 * abandon one already sent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
internal class DefaultDiscoverRepository
    @Suppress("LongParameterList")
    @Inject
    constructor(
        private val sessionStateHolder: SessionStateHolder,
        private val capabilitiesRepository: ServerCapabilitiesRepository,
        connectionStateProvider: ConnectionStateProvider,
        private val api: JellyboostApi,
        private val apiClientProvider: ApiClientProvider,
        private val distribution: DistributionFeatures,
        @ApplicationScope private val scope: CoroutineScope,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : DiscoverRepository {
        private val settled = AtomicReference<Settled?>(null)

        private val mapper = DiscoverMapper { itemId, tag -> libraryPosterUrl(itemId, tag) }

        override val meta: StateFlow<DiscoverMeta?> =
            combine(
                capabilitiesRepository.capabilities,
                connectionStateProvider.state.map { it.isOnline },
            ) { capabilities, online ->
                capabilities.identity?.takeIf {
                    distribution.acquisition && online && capabilities.kind == ServerKind.JELLYBOOST
                }
            }.distinctUntilChanged()
                .flatMapLatest { identity -> if (identity == null) flowOf(null) else metaOf(identity) }
                .distinctUntilChanged()
                .flowOn(ioDispatcher)
                .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS, replayExpirationMillis = 0), null)

        private fun metaOf(identity: SessionIdentity): Flow<DiscoverMeta?> =
            flow {
                settled.get()?.takeIf { it.identity == identity }?.let {
                    emit(it.meta)
                    return@flow
                }
                emit(null)
                var backoff = INITIAL_BACKOFF_MS
                while (true) {
                    when (val result = api.discoverRows(identity)) {
                        is AppResult.Success -> {
                            val meta = mapper.meta(result.value)
                            if (sessionStateHolder.identity != identity) return@flow
                            settled.set(Settled(identity, meta))
                            emit(meta)
                            return@flow
                        }

                        is AppResult.Failure ->
                            if (result.error.isTransient()) {
                                delay(backoff)
                                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
                            } else {
                                if (sessionStateHolder.identity == identity) settled.set(Settled(identity, null))
                                return@flow
                            }
                    }
                }
            }

        override suspend fun row(
            rowId: String,
            page: Int,
            type: DiscoverMediaType?,
        ): AppResult<DiscoverPage> =
            read { identity -> api.discoverRow(identity, rowId, page, type?.wire).map(mapper::page) }

        override suspend fun live(): AppResult<DiscoverLive> =
            read { identity -> api.discoverLive(identity).map(mapper::live) }

        override suspend fun catalog(
            providerId: Int,
            type: DiscoverMediaType,
            sort: DiscoverSort,
            genre: Int?,
            page: Int,
        ): AppResult<DiscoverPage> =
            read { identity ->
                api
                    .discoverCatalog(
                        identity,
                        providerId,
                        type.wire,
                        sort.wire,
                        genre,
                        page.coerceIn(1, DiscoverRepository.MAX_CATALOG_PAGE),
                    ).map(mapper::page)
            }

        override suspend fun search(
            query: String,
            type: DiscoverMediaType,
            page: Int,
        ): AppResult<DiscoverPage> =
            read { identity ->
                api
                    .discoverSearch(identity, query.trim().take(DiscoverRepository.MAX_QUERY_LENGTH), type.wire, page)
                    .map(mapper::page)
            }

        override suspend fun genres(type: DiscoverMediaType): AppResult<List<DiscoverGenre>> =
            read { identity ->
                api.discoverGenres(identity, type.wire).map { genres -> genres.map { DiscoverGenre(it.id, it.name) } }
            }

        override suspend fun details(
            type: DiscoverMediaType,
            tmdbId: Int,
        ): AppResult<DiscoverDetails> =
            read { identity ->
                when (val result = api.discoverDetails(identity, type.wire, tmdbId)) {
                    is AppResult.Success ->
                        mapper.details(result.value)?.let { AppResult.Success(it) }
                            ?: AppResult.Failure(AppError.NotFound(id = tmdbId.toString()))
                    is AppResult.Failure -> result
                }
            }

        override suspend fun trailer(
            type: DiscoverMediaType,
            tmdbId: Int,
        ): AppResult<String?> =
            read { identity ->
                api.discoverTrailer(identity, type.wire, tmdbId).map { dto ->
                    dto.youTubeId?.takeIf { YOUTUBE_ID.matches(it) }
                }
            }

        override suspend fun recommendations(
            type: DiscoverMediaType?,
            owned: Boolean,
        ): AppResult<DiscoverPage> =
            read { identity -> api.discoverRecommendations(identity, type?.wire ?: ALL, owned).map(mapper::page) }

        override suspend fun request(
            type: DiscoverMediaType,
            tmdbId: Int,
            seasons: List<Int>?,
        ): DiscoverRequestOutcome = change(type, tmdbId, seasons, JellyboostApi::discoverRequest)

        override suspend fun searchAgain(
            type: DiscoverMediaType,
            tmdbId: Int,
            seasons: List<Int>?,
        ): DiscoverRequestOutcome = change(type, tmdbId, seasons, JellyboostApi::discoverSearchAgain)

        private suspend fun change(
            type: DiscoverMediaType,
            tmdbId: Int,
            seasons: List<Int>?,
            call: suspend JellyboostApi.(SessionIdentity, JellyboostDiscoverRequestDto) -> AppResult<*>,
        ): DiscoverRequestOutcome =
            scope
                .async(ioDispatcher) {
                    val identity =
                        gatedIdentity() ?: return@async DiscoverRequestOutcome.Refused(
                            reason = DiscoverRefusal.FAILED,
                            serverMessage = null,
                            transient = false,
                        )
                    // Seasons only make sense for a series; an empty list means all of them, which the server reads
                    // from null.
                    val body =
                        JellyboostDiscoverRequestDto(
                            mediaType = type.wire,
                            tmdbId = tmdbId,
                            seasons = seasons?.takeIf { type == DiscoverMediaType.TV && it.isNotEmpty() }?.distinct(),
                        )
                    when (val result = api.call(identity, body)) {
                        is AppResult.Success -> DiscoverRequestOutcome.Sent
                        is AppResult.Failure -> result.error.toRefusal()
                    }
                }.await()

        private suspend fun <T> read(call: suspend (SessionIdentity) -> AppResult<T>): AppResult<T> {
            val identity = gatedIdentity() ?: return AppResult.Failure(AppError.NotFound(id = DISCOVER))
            return call(identity)
        }

        /** The signed-in session, only while the gate says Jellyboost for it and acquisition features ship. */
        private fun gatedIdentity(): SessionIdentity? {
            if (!distribution.acquisition) return null
            val identity = sessionStateHolder.identity ?: return null
            val capabilities = capabilitiesRepository.capabilities.value
            return identity.takeIf { capabilities.identity == it && capabilities.kind == ServerKind.JELLYBOOST }
        }

        /**
         * `/Items/{id}/Images/Primary` with the tag the library shows this account; no credential in the URL. A
         * client without a base URL (signed out while mapping) gets `null`: the card draws TMDB's poster.
         */
        private fun libraryPosterUrl(
            itemId: String,
            tag: String,
        ): String? =
            runCatchingUnlessCancelled {
                apiClientProvider.apiClient
                    .createUrl("/Items/$itemId/Images/Primary")
                    .toHttpUrlOrNull()
                    ?.newBuilder()
                    ?.addQueryParameter("tag", tag)
                    ?.addQueryParameter("maxWidth", LIBRARY_POSTER_WIDTH.toString())
                    ?.addQueryParameter("quality", LIBRARY_POSTER_QUALITY.toString())
                    ?.build()
                    ?.toString()
            }.getOrNull()

        private data class Settled(
            val identity: SessionIdentity,
            val meta: DiscoverMeta?,
        )

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
            const val INITIAL_BACKOFF_MS = 2_000L
            const val MAX_BACKOFF_MS = 300_000L
            const val ALL = "all"
            const val DISCOVER = "discover"
            const val LIBRARY_POSTER_WIDTH = 400
            const val LIBRARY_POSTER_QUALITY = 90

            /** A YouTube video id; anything else is dropped before it can reshape the watch URL. */
            val YOUTUBE_ID = Regex("^[A-Za-z0-9_-]{6,20}$")
        }
    }

/** No answer, a 5xx other than 503, 408 or 429: the same read may go through later. */
private fun AppError.isTransient(): Boolean =
    when (this) {
        is AppError.Network -> true
        is AppError.Server ->
            statusCode.let {
                it == null ||
                    (it >= HttpURLConnection.HTTP_INTERNAL_ERROR && it != HttpURLConnection.HTTP_UNAVAILABLE) ||
                    it == HttpURLConnection.HTTP_CLIENT_TIMEOUT ||
                    it == HTTP_TOO_MANY_REQUESTS
            }
        else -> false
    }

private fun AppError.toRefusal(): DiscoverRequestOutcome.Refused {
    val message = jellyboostServerMessage()
    val (reason, transient) =
        when {
            this is AppError.Network -> DiscoverRefusal.FAILED to true
            jellyboostStatus() == HttpURLConnection.HTTP_FORBIDDEN -> DiscoverRefusal.NOT_ALLOWED to false
            this is AppError.Server && statusCode == HttpURLConnection.HTTP_CONFLICT ->
                DiscoverRefusal.CONFLICT to
                    false
            this is AppError.Server && statusCode == HttpURLConnection.HTTP_UNAVAILABLE ->
                DiscoverRefusal.UNAVAILABLE to true
            else -> DiscoverRefusal.FAILED to isTransient()
        }
    return DiscoverRequestOutcome.Refused(reason = reason, serverMessage = message, transient = transient)
}

private const val HTTP_TOO_MANY_REQUESTS = 429

@Module
@InstallIn(SingletonComponent::class)
internal interface DiscoverModule {
    @Binds
    @Singleton
    fun bindDiscoverRepository(impl: DefaultDiscoverRepository): DiscoverRepository
}
