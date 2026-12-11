package dev.jellyboost.data.downloads.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.data.downloads.DownloadRepository
import dev.jellyboost.data.downloads.model.DownloadKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * Backs the two actions on the download notification. A receiver rather than an activity, so pausing a
 * download does not have to bring the app to the foreground.
 *
 * `goAsync()` plus the application scope, because both actions touch Room and WorkManager while a
 * receiver's `onReceive` runs on the main thread with a hard time limit; the `PendingResult` is
 * finished in the coroutine's completion handler so the system stops holding the process open.
 */
@AndroidEntryPoint
internal class DownloadActionReceiver : BroadcastReceiver() {
    @Inject
    lateinit var downloads: DownloadRepository

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val itemId = intent.getStringExtra(EXTRA_ITEM_ID) ?: return
        val serverId = intent.getStringExtra(EXTRA_SERVER_ID) ?: return
        val action = intent.action ?: return
        val row = DownloadKey(serverId = serverId, itemId = itemId)

        val pendingResult = goAsync()
        val job =
            scope.launch {
                when (action) {
                    ACTION_PAUSE -> downloads.pause(row)
                    ACTION_CANCEL -> downloads.delete(row)
                    else -> Timber.w("Unknown download action %s", action)
                }
            }
        job.invokeOnCompletion { pendingResult.finish() }
    }

    companion object {
        /** Pauses the item currently transferring; its partial files stay on disk. */
        const val ACTION_PAUSE = "dev.jellyboost.downloads.PAUSE"

        /** Cancels the item outright — same cascade as deleting a finished download. */
        const val ACTION_CANCEL = "dev.jellyboost.downloads.CANCEL"

        /** Item id, as a string; a `UUID` cannot travel in an intent extra without parcelling. */
        const val EXTRA_ITEM_ID = "itemId"

        /** The row's server, as a string: the item id alone may name another server's download. */
        const val EXTRA_SERVER_ID = "serverId"
    }
}
