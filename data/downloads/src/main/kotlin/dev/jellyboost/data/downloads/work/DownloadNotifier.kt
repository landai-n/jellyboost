package dev.jellyboost.data.downloads.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.ForegroundInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.jellyboost.data.downloads.R
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The foreground notification the download worker runs behind, carrying the pause and cancel actions.
 *
 * A `CoroutineWorker` that does not promote itself to the foreground is subject to WorkManager's
 * 10-minute execution limit and to the system killing it whenever the app leaves the screen — neither
 * of which a 2 GB transfer survives.
 */
@Singleton
internal class DownloadNotifier
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val manager = NotificationManagerCompat.from(context)

        /** Creates the channel; safe to call repeatedly, and a no-op below API 26 (minSdk is 26). */
        fun ensureChannel() {
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.downloads_channel_name),
                    // LOW: an ongoing transfer must not buzz the device every time it re-posts.
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = context.getString(R.string.downloads_channel_description)
                    setShowBadge(false)
                }
            manager.createNotificationChannel(channel)
        }

        private var lastPosted: NotificationProgress? = null

        /**
         * @param serverId the row's server, which its Pause and Cancel actions have to name: an item id
         *   alone may match another server's download.
         * @param bytesTotal `0` while the size is unknown, which renders as an indeterminate bar.
         */
        fun foregroundInfo(
            serverId: UUID,
            itemId: UUID,
            title: String,
            bytesDownloaded: Long,
            bytesTotal: Long,
        ): ForegroundInfo =
            ForegroundInfo(
                NOTIFICATION_ID,
                buildNotification(serverId, itemId, title, bytesDownloaded, bytesTotal),
                // Declared so API 34+ accepts the promotion; the matching `<service>` override and
                // permission live in this module's manifest.
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )

        /**
         * [foregroundInfo], or `null` when nothing the user would see has changed since the last call.
         * The throttle posts at up to six times a second and the whole percentage it renders moves far
         * less often; one item downloads at a time, so the single [lastPosted] field is all the state
         * this needs.
         */
        fun foregroundInfoIfChanged(
            serverId: UUID,
            itemId: UUID,
            title: String,
            bytesDownloaded: Long,
            bytesTotal: Long,
        ): ForegroundInfo? {
            val progress = notificationProgressOf(serverId, itemId, title, bytesDownloaded, bytesTotal)
            if (progress == lastPosted) return null
            lastPosted = progress
            return foregroundInfo(serverId, itemId, title, bytesDownloaded, bytesTotal)
        }

        /**
         * Forgets what was last posted, so the next sample is *always* considered a change.
         *
         * This notifier is a `@Singleton` and [lastPosted] outlives a worker run while the notification
         * it describes does not: every run opens with [startingForegroundInfo], which does not go
         * through [foregroundInfoIfChanged]. Without the reset a pause and an immediate resume would
         * produce a first sample equal to the previous run's, and the notification would sit on
         * *Preparing…* until the whole percent ticked over — tens of seconds for a 4 GB episode.
         */
        fun resetPostedProgress() {
            lastPosted = null
        }

        /** The "queue is starting" state, before any item has reported a byte. */
        fun startingForegroundInfo(): ForegroundInfo =
            ForegroundInfo(
                NOTIFICATION_ID,
                NotificationCompat
                    .Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_fin)
                    .setContentTitle(context.getString(R.string.downloads_notification_preparing))
                    .setOngoing(true)
                    .setSilent(true)
                    .setProgress(0, 0, true)
                    .build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )

        private fun buildNotification(
            serverId: UUID,
            itemId: UUID,
            title: String,
            bytesDownloaded: Long,
            bytesTotal: Long,
        ): Notification {
            val progress = notificationProgressOf(serverId, itemId, title, bytesDownloaded, bytesTotal)

            // The real title names what the user is downloading, which is exactly what "sensitive
            // content" lockscreen settings exist to hide: VISIBILITY_PRIVATE plus a generic public
            // version shows "Downloading…" on a locked device instead.
            val publicVersion =
                NotificationCompat
                    .Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_fin)
                    .setContentTitle(context.getString(R.string.downloads_notification_generic_title))
                    .setProgress(PERCENT, progress.percent, progress.indeterminate)
                    .setOngoing(true)
                    .setSilent(true)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .build()

            return NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_fin)
                .setContentTitle(title)
                .setContentText(
                    if (progress.indeterminate) {
                        context.getString(R.string.downloads_notification_downloading)
                    } else {
                        context.getString(R.string.downloads_notification_percent, progress.percent)
                    },
                ).setProgress(PERCENT, progress.percent, progress.indeterminate)
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .addAction(
                    android.R.drawable.ic_media_pause,
                    context.getString(R.string.downloads_action_pause),
                    actionIntent(DownloadActionReceiver.ACTION_PAUSE, serverId, itemId),
                ).addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    context.getString(R.string.downloads_action_cancel),
                    actionIntent(DownloadActionReceiver.ACTION_CANCEL, serverId, itemId),
                ).build()
        }

        /**
         * A distinct `PendingIntent` per (action, row): two that differ only in their extras are
         * considered equal by the system, so a single request code would leave the Cancel button
         * pausing whatever the Pause button was last built for.
         */
        private fun actionIntent(
            action: String,
            serverId: UUID,
            itemId: UUID,
        ): PendingIntent {
            val intent =
                Intent(context, DownloadActionReceiver::class.java)
                    .setAction(action)
                    .putExtra(DownloadActionReceiver.EXTRA_SERVER_ID, serverId.toString())
                    .putExtra(DownloadActionReceiver.EXTRA_ITEM_ID, itemId.toString())

            return PendingIntent.getBroadcast(
                context,
                (action + serverId + itemId).hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private companion object {
            const val CHANNEL_ID = "downloads"

            /** One id: the queue runs one item at a time, so one notification is always current. */
            const val NOTIFICATION_ID = 4201

            const val PERCENT = 100
        }
    }

/**
 * What a downloads notification renders that the user can actually see. Byte counts are deliberately
 * absent: they change on every throttled progress write, and `percent` rounds almost all of those
 * away. Two of these being `==` is the whole of [DownloadNotifier.foregroundInfoIfChanged]'s guard, which is
 * why the server is part of it: the same item id on two servers is two downloads, and the second one's first
 * sample must not be swallowed as the first one's.
 */
internal data class NotificationProgress(
    val serverId: UUID,
    val itemId: UUID,
    val title: String,
    val percent: Int,
    val indeterminate: Boolean,
)

/** [NotificationProgress] for one progress report, rounding to the same whole percent the bar shows. */
internal fun notificationProgressOf(
    serverId: UUID,
    itemId: UUID,
    title: String,
    bytesDownloaded: Long,
    bytesTotal: Long,
): NotificationProgress {
    val indeterminate = bytesTotal <= 0L
    val percent =
        if (indeterminate) {
            0
        } else {
            ((bytesDownloaded * NOTIFICATION_PERCENT) / bytesTotal).toInt().coerceIn(0, NOTIFICATION_PERCENT)
        }
    return NotificationProgress(serverId, itemId, title, percent, indeterminate)
}

private const val NOTIFICATION_PERCENT = 100
