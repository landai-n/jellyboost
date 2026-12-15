package dev.jellyboost.core.network.trailers

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.trailers.PreviewEnvironment
import dev.jellyboost.core.common.trailers.TrailerLookup
import dev.jellyboost.core.common.trailers.TrailerRepository
import dev.jellyboost.core.common.trailers.TrailerSource
import dev.jellyboost.core.network.SessionStateHolder
import dev.jellyboost.core.network.capabilities.ServerCapabilitiesRepository
import dev.jellyboost.core.network.capabilities.ServerKind
import dev.jellyboost.core.network.jellyboost.JellyboostApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [TrailerRepository] over the seam. Nothing is sent unless the gate says Jellyboost for the signed-in session (waited
 * for up to [GATE_WAIT_MS] when not known yet);
 * otherwise, and for 404 and every other 4xx but 408 and 429, the answer is [TrailerLookup.None]. No answer, a 5xx,
 * 408 or 429 is [TrailerLookup.Unavailable]. Neither is retried here.
 */
@Singleton
internal class DefaultTrailerRepository
    @Inject
    constructor(
        private val sessionStateHolder: SessionStateHolder,
        private val capabilitiesRepository: ServerCapabilitiesRepository,
        private val api: JellyboostApi,
    ) : TrailerRepository {
        override suspend fun lookup(itemId: String): TrailerLookup {
            val identity = sessionStateHolder.identity ?: return TrailerLookup.None
            // Subscribing is what runs the gate's probe when no screen keeps it running.
            val capabilities =
                withTimeoutOrNull(GATE_WAIT_MS) {
                    capabilitiesRepository.capabilities.first {
                        it.identity == identity && (it.confirmed || it.kind != ServerKind.UNKNOWN)
                    }
                }
            if (capabilities?.kind != ServerKind.JELLYBOOST) return TrailerLookup.None
            return when (val result = api.trailer(identity, itemId)) {
                is AppResult.Success -> TrailerLookup.Available(TrailerSource(itemId = itemId, url = result.value))
                is AppResult.Failure ->
                    if (result.error.isTransient()) TrailerLookup.Unavailable else TrailerLookup.None
            }
        }
    }

/** No answer, any 5xx, 408 or 429: the same `HEAD` may go through on the next visit. */
private fun AppError.isTransient(): Boolean =
    when (this) {
        is AppError.Network, is AppError.Unknown -> true
        is AppError.Server ->
            statusCode.let {
                it == null ||
                    it >= HttpURLConnection.HTTP_INTERNAL_ERROR ||
                    it == HttpURLConnection.HTTP_CLIENT_TIMEOUT ||
                    it == HTTP_TOO_MANY_REQUESTS
            }
        else -> false
    }

private const val HTTP_TOO_MANY_REQUESTS = 429

/** How long a lookup waits for the gate's verdict before reading the server as one without trailers. */
private const val GATE_WAIT_MS = 5_000L

@Module
@InstallIn(SingletonComponent::class)
internal interface TrailersModule {
    @Binds
    @Singleton
    fun bindTrailerRepository(impl: DefaultTrailerRepository): TrailerRepository

    @Binds
    @Singleton
    fun bindPreviewEnvironment(impl: AndroidPreviewEnvironment): PreviewEnvironment
}
