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
 * A stored-artwork reference (another server's download) is never a URL: it is answered from its file
 * first, and fails as it is when the file is gone.
 */
internal class DownloadedArtworkInterceptor(
    private val isStoredReference: (url: String) -> Boolean = { false },
    private val artworkFile: suspend (url: String) -> File?,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val url = chain.request.data as? String
        if (url != null && isStoredReference(url)) {
            return artworkFile(url)?.let { chain.drawFrom(it) } ?: chain.proceed()
        }
        val result = chain.proceed()
        val file = url?.takeIf { result is ErrorResult }?.let { artworkFile(it) }
        return file?.let { chain.drawFrom(it) } ?: result
    }

    private suspend fun Interceptor.Chain.drawFrom(file: File): ImageResult =
        withRequest(
            request
                .newBuilder()
                .data(file)
                .build(),
        ).proceed()
}
