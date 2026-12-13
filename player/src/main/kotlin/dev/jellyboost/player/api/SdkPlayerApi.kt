package dev.jellyboost.player.api

import dev.jellyboost.core.common.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.delete
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.mediaSegmentApi
import org.jellyfin.sdk.api.client.extensions.sessionApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.MediaSegmentDto
import org.jellyfin.sdk.model.api.MediaSegmentType
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.jellyfin.sdk.model.api.PlaybackInfoResponse
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.TrickplayInfoDto
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Every call hops onto the IO dispatcher: the SDK's operations are `suspend` but block on OkHttp
 * underneath, and these run from the player's main-thread callbacks.
 */
@Singleton
internal class SdkPlayerApi
    @Inject
    constructor(
        private val apiClient: ApiClient,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : PlayerApi {
        override val deviceId: String? get() = apiClient.deviceInfo.id

        override suspend fun getPlaybackInfo(
            itemId: UUID,
            request: PlaybackInfoDto,
        ): PlaybackInfoResponse =
            withContext(ioDispatcher) {
                apiClient.mediaInfoApi.getPostedPlaybackInfo(itemId = itemId, data = request).content
            }

        override suspend fun reportPlaybackStart(info: PlaybackStartInfo) {
            withContext(ioDispatcher) { apiClient.sessionApi.reportPlaybackStart(info) }
        }

        override suspend fun reportPlaybackProgress(info: PlaybackProgressInfo) {
            withContext(ioDispatcher) { apiClient.sessionApi.reportPlaybackProgress(info) }
        }

        override suspend fun reportPlaybackStopped(info: PlaybackStopInfo) {
            withContext(ioDispatcher) { apiClient.sessionApi.reportPlaybackStopped(info) }
        }

        /**
         * `DELETE /Videos/ActiveEncodings`, sent by hand: Jellyfin 12 hides `HlsSegmentController` from
         * its OpenAPI document, so SDK 1.9 generates no `hlsSegmentApi`, but the route is still served,
         * with the same two required query parameters.
         */
        override suspend fun stopEncodingProcess(
            deviceId: String,
            playSessionId: String,
        ) {
            withContext(ioDispatcher) {
                apiClient.delete<Unit>(
                    pathTemplate = ACTIVE_ENCODINGS_PATH,
                    queryParameters = mapOf("deviceId" to deviceId, "playSessionId" to playSessionId),
                )
            }
        }

        /** SDK 1.9 types the per-source map as nullable; a source without one has no trickplay. */
        override suspend fun getTrickplayInfo(itemId: UUID): Map<String, Map<String, TrickplayInfoDto>> =
            withContext(ioDispatcher) {
                apiClient.libraryApi
                    .getItem(itemId = itemId)
                    .content.trickplay
                    .orEmpty()
                    .mapNotNull { (sourceId, byWidth) -> byWidth?.let { sourceId to it } }
                    .toMap()
            }

        override suspend fun getMediaSegments(
            itemId: UUID,
            types: Collection<MediaSegmentType>,
        ): List<MediaSegmentDto> =
            withContext(ioDispatcher) {
                apiClient.mediaSegmentApi
                    .getItemSegments(itemId = itemId, includeSegmentTypes = types)
                    .content.items
            }

        override suspend fun getIntros(itemId: UUID): List<BaseItemDto> =
            withContext(ioDispatcher) {
                apiClient.libraryApi
                    .getIntros(itemId = itemId)
                    .content.items
            }

        override suspend fun getBitrateTestBytes(size: Int): ByteArray =
            withContext(ioDispatcher) {
                apiClient.mediaInfoApi.getBitrateTestBytes(size).content
            }

        private companion object {
            const val ACTIVE_ENCODINGS_PATH = "/Videos/ActiveEncodings"
        }
    }
