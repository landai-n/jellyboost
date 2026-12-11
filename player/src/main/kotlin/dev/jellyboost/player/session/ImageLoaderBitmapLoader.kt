package dev.jellyboost.player.session

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * The notification and lock-screen artwork, loaded through the app's one image loader instead of Media3's
 * plain HTTP loader: that one shares neither the disk cache nor the downloaded-artwork fallback, so a
 * downloaded track played offline showed no cover there. Software bitmaps, which the notification needs.
 */
@UnstableApi
internal class ImageLoaderBitmapLoader(
    private val context: Context,
    private val scope: CoroutineScope,
) : BitmapLoader {
    override fun supportsMimeType(mimeType: String): Boolean = Util.isBitmapFactorySupportedMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        load { BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IOException("Undecodable artwork") }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        load {
            val request =
                ImageRequest
                    .Builder(context)
                    .data(uri.toString())
                    .allowHardware(false)
                    .build()
            val result = context.imageLoader.execute(request) as? SuccessResult
            result?.image?.toBitmap() ?: throw IOException("Artwork failed to load")
        }

    /** Cancelling the future cancels the load: Media3 drops a request when the item changes. */
    private fun load(block: suspend () -> Bitmap): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        val job =
            scope.launch {
                try {
                    future.set(block())
                } catch (failure: IOException) {
                    future.setException(failure)
                }
            }
        job.invokeOnCompletion { cause -> if (cause != null) future.cancel(false) }
        future.addListener({ if (future.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        return future
    }
}
