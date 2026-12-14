package dev.jellyboost.core.network.missing

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.distribution.DistributionFeatures
import dev.jellyboost.core.common.missing.MissingInfo
import dev.jellyboost.core.common.missing.MissingRepository
import dev.jellyboost.core.common.missing.MissingRequestOutcome
import dev.jellyboost.core.common.missing.MissingState
import dev.jellyboost.core.common.runCatchingUnlessCancelled
import dev.jellyboost.core.network.SessionStateHolder
import dev.jellyboost.core.network.capabilities.ServerCapabilitiesRepository
import dev.jellyboost.core.network.capabilities.ServerKind
import dev.jellyboost.core.network.jellyboost.JellyboostApi
import dev.jellyboost.core.network.jellyboost.JellyboostMissingDto
import dev.jellyboost.core.network.jellyboost.JellyboostMissingEpisodeRefDto
import dev.jellyboost.core.network.jellyboost.JellyboostMissingRequestDto
import dev.jellyboost.core.network.jellyboost.jellyboostServerMessage
import dev.jellyboost.core.network.model.SessionIdentity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.net.HttpURLConnection
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [MissingRepository] over the seam, gated by [ServerCapabilitiesRepository]. Reading is open to any account on
 * a Jellyboost server; a request also needs [DistributionFeatures.acquisition] and runs to its end on the
 * application's scope.
 */
@Singleton
internal class DefaultMissingRepository
    @Suppress("LongParameterList")
    @Inject
    constructor(
        private val sessionStateHolder: SessionStateHolder,
        private val capabilitiesRepository: ServerCapabilitiesRepository,
        private val api: JellyboostApi,
        private val distribution: DistributionFeatures,
        @ApplicationScope private val scope: CoroutineScope,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : MissingRepository {
        override val available: StateFlow<Boolean> =
            capabilitiesRepository.capabilities
                .map { it.identity != null && it.kind == ServerKind.JELLYBOOST }
                .distinctUntilChanged()
                .flowOn(ioDispatcher)
                .stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS, replayExpirationMillis = 0), false)

        override suspend fun missing(itemId: String): AppResult<MissingInfo?> {
            val identity = gatedIdentity() ?: return AppResult.Success(null)
            return when (val result = api.missing(identity, itemId)) {
                is AppResult.Success -> AppResult.Success(result.value.toModel())
                is AppResult.Failure -> if (result.error.meansAbsent()) AppResult.Success(null) else result
            }
        }

        override suspend fun request(
            itemId: String,
            seasons: List<Int>,
            episodes: List<MissingInfo.EpisodeRef>,
        ): MissingRequestOutcome =
            scope
                .async(ioDispatcher) {
                    val identity =
                        gatedIdentity()?.takeIf { distribution.acquisition }
                            ?: return@async MissingRequestOutcome.Refused(message = null, transient = false)
                    val body =
                        JellyboostMissingRequestDto(
                            seasons = seasons,
                            episodes = episodes.map { JellyboostMissingEpisodeRefDto(it.season, it.episode) },
                        )
                    when (val result = api.requestMissing(identity, itemId, body)) {
                        is AppResult.Success -> MissingRequestOutcome.Sent
                        is AppResult.Failure ->
                            MissingRequestOutcome.Refused(
                                message = result.error.jellyboostServerMessage(),
                                transient = result.error.isTransient(),
                            )
                    }
                }.await()

        /** The signed-in session, only while the gate says Jellyboost for it. */
        private fun gatedIdentity(): SessionIdentity? {
            val identity = sessionStateHolder.identity ?: return null
            val capabilities = capabilitiesRepository.capabilities.value
            return identity.takeIf { capabilities.identity == it && capabilities.kind == ServerKind.JELLYBOOST }
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }

/** 401, 404, 502 and 503: nothing to show, and nothing to say about it. */
private fun AppError.meansAbsent(): Boolean =
    this is AppError.Unauthorized ||
        this is AppError.NotFound ||
        (this is AppError.Server && statusCode in ABSENT_STATUSES)

private val ABSENT_STATUSES = setOf(HttpURLConnection.HTTP_BAD_GATEWAY, HttpURLConnection.HTTP_UNAVAILABLE)

/** No answer, a 5xx, 408 or 429: the same request may go through later. A 4xx refusal stands. */
private fun AppError.isTransient(): Boolean =
    when (this) {
        is AppError.Network -> true
        is AppError.Server -> statusCode.let { it == null || it.isTransientStatus() }
        else -> false
    }

private fun Int.isTransientStatus(): Boolean =
    this >= HttpURLConnection.HTTP_INTERNAL_ERROR ||
        this == HttpURLConnection.HTTP_CLIENT_TIMEOUT ||
        this == HTTP_TOO_MANY_REQUESTS

private const val HTTP_TOO_MANY_REQUESTS = 429

internal fun JellyboostMissingDto.toModel(): MissingInfo =
    MissingInfo(
        canRequest = canRequest,
        episodesKnown = episodesKnown,
        seasons =
            seasons.map { season ->
                MissingInfo.Season(
                    seasonNumber = season.seasonNumber,
                    name = season.name,
                    episodeCount = season.episodeCount,
                    missingCount = season.missingCount,
                    state = missingState(season.state),
                    progress = season.progress?.toFloat()?.coerceIn(0f, 1f),
                    episodes =
                        season.episodes?.map { episode ->
                            MissingInfo.Episode(
                                season = episode.season,
                                episode = episode.episode,
                                name = episode.name,
                                airDate =
                                    episode.airDate?.let { date ->
                                        runCatchingUnlessCancelled { LocalDate.parse(date.take(ISO_DATE_LENGTH)) }
                                            .getOrNull()
                                    },
                                state = missingState(episode.state),
                                progress = episode.progress?.toFloat()?.coerceIn(0f, 1f),
                            )
                        },
                )
            },
    )

private const val ISO_DATE_LENGTH = 10

/** A state this app does not know reads as available: nothing is drawn for it. */
private fun missingState(state: String): MissingState =
    when (state) {
        "partial" -> MissingState.PARTIAL
        "missing" -> MissingState.MISSING
        "upcoming" -> MissingState.UPCOMING
        "requested" -> MissingState.REQUESTED
        "downloading" -> MissingState.DOWNLOADING
        else -> MissingState.AVAILABLE
    }

@Module
@InstallIn(SingletonComponent::class)
internal interface MissingModule {
    @Binds
    @Singleton
    fun bindMissingRepository(impl: DefaultMissingRepository): MissingRepository
}
