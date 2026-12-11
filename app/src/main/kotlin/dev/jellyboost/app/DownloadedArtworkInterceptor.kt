package dev.jellyboost.app

import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import java.io.File

/**
 * Serves a downloaded item's stored artwork when its server URL cannot be loaded — offline, or with a server
 * that stopped answering. Every surface draws through the one image loader, so every surface gets it: the
 * mini-player, Now Playing, the media notification, Downloads rows and the offline detail screens.
 *
 * A fallback, not a first choice: the stored file is one fixed width, and online the URL's own size wins.
 */
internal class DownloadedArtworkInterceptor(
    private val artworkFile: suspend (url: String) -> File?,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val result = chain.proceed()
        val file = (chain.request.data as? String)?.takeIf { result is ErrorResult }?.let { artworkFile(it) }
        return if (file == null) {
            result
        } else {
            chain
                .withRequest(
                    chain.request
                        .newBuilder()
                        .data(file)
                        .build(),
                ).proceed()
        }
    }
}
