package dev.jellyboost.data.downloads.engine

import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.model.DownloadFileType
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.common.runCatchingUnlessCancelled
import dev.jellyboost.core.database.TransactionRunner
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.entities.DownloadEntity
import dev.jellyboost.core.database.entities.DownloadFileEntity
import dev.jellyboost.core.database.entities.DownloadWithFiles
import dev.jellyboost.core.datastore.AppPreferences
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.session.SessionGate
import dev.jellyboost.data.downloads.plan.DownloadFilePlanner
import dev.jellyboost.data.downloads.plan.PlannedFile
import dev.jellyboost.data.downloads.storage.DownloadStorage
import dev.jellyboost.data.downloads.storage.holdsItemDirectory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jellyfin.sdk.model.api.BaseItemDto
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps a **finished** download's stored artwork on the image the server currently names for it.
 *
 * The tag a stored image was fetched under is recorded in its row's `url` (`…/Images/Primary?tag=…`).
 * A stock server changes the tag when the artwork changes; a Jellyboost server also changes it with
 * the signed-in user's language. When today's plan names a different image — another tag, or another
 * item for it (an album cover) — or the file is missing, the image is fetched again.
 *
 * - The new bytes land in a staging file and replace the old one only once complete, and the row is
 *   rewritten only after that, in a transaction that re-reads it: a failed fetch leaves the old image
 *   and the old tag, so the next pass simply tries again.
 * - Only [DownloadStatus.DOWNLOADED] rows — anything still queued is the queue's.
 * - Only a download on the volume in use ([holdsItemDirectory]), and an image is replaced where it is: a
 *   row is never pointed at another volume.
 * - Only [identity][refresh]'s server, and only while the session is still that identity.
 * - Nothing on a metered connection for a Wi-Fi-only user, as [SubtitleSidecarTopUp].
 * - Never throws.
 */
@Singleton
internal class DownloadedArtworkRefresh
    @Suppress("LongParameterList")
    @Inject
    constructor(
        private val downloadDao: DownloadDao,
        private val planner: DownloadFilePlanner,
        private val storage: DownloadStorage,
        private val downloader: FileDownloader,
        private val preferences: AppPreferences,
        private val metered: MeteredConnection,
        private val sessionGate: SessionGate,
        private val transactionRunner: TransactionRunner,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) {
        /**
         * @param items freshly-fetched DTOs: their tags are the server's current answer.
         * @return how many images were fetched and stored.
         */
        suspend fun refresh(
            identity: SessionIdentity,
            items: List<BaseItemDto>,
        ): Int {
            if (items.isEmpty()) return 0
            if (preferences.downloadOverWifiOnly.first() && metered.isMetered()) {
                Timber.i("Skipping the artwork refresh: downloads are Wi-Fi-only and this connection is metered")
                return 0
            }

            var fetched = 0
            for (item in items) {
                if (sessionGate.currentIdentity() != identity) {
                    Timber.i("The session moved; the artwork refresh stops until its next pass")
                    break
                }
                fetched += refreshOne(identity, item)
            }
            if (fetched > 0) Timber.i("Refreshed %d stored image(s) of downloaded items", fetched)
            return fetched
        }

        private suspend fun refreshOne(
            identity: SessionIdentity,
            item: BaseItemDto,
        ): Int {
            val stored = finishedDownload(identity.serverId, item.id) ?: return 0
            if (orNull { storage.holdsItemDirectory(stored.download.directoryName) } != true) {
                Timber.i("%s is not on the volume in use; its artwork waits for it", stored.download.itemName)
                return 0
            }
            val stale = staleArtwork(item, stored)
            return stale.count { planned -> fetch(identity, stored, planned) }
        }

        private suspend fun finishedDownload(
            serverId: UUID,
            itemId: UUID,
        ): DownloadWithFiles? =
            orNull { downloadDao.getWithFiles(serverId, itemId) }
                ?.takeIf { it.download.status == DownloadStatus.DOWNLOADED }

        /** The images today's plan wants that this download does not hold, whole, under the same address and tag. */
        private fun staleArtwork(
            item: BaseItemDto,
            stored: DownloadWithFiles,
        ): List<PlannedFile> {
            val planned =
                orNull { planner.plan(item, stored.download.directoryName, quality = stored.download.quality) }
                    ?: return emptyList()
            return planned
                .filter { it.type in ARTWORK_TYPES }
                .filterNot { file ->
                    stored.files.any { row ->
                        row.type == file.type &&
                            row.status == DownloadStatus.DOWNLOADED &&
                            File(row.path).isFile &&
                            sameImage(row.url, file.url)
                    }
                }
        }

        /**
         * @return `true` once the new image is on disk and its row records the new URL; `false` when the
         *   session moved, the download stopped being a finished one, or the fetch failed.
         */
        private suspend fun fetch(
            identity: SessionIdentity,
            stored: DownloadWithFiles,
            planned: PlannedFile,
        ): Boolean {
            if (sessionGate.currentIdentity() != identity) return false
            val download = stored.download
            var staging: File? = null
            val committed =
                orNull {
                    storage.prepareItemDirectory(download.directoryName)
                    val previous = stored.files.firstOrNull { it.type == planned.type }
                    val target = storage.resolve(download.directoryName, previous?.fileName ?: planned.fileName)
                    val elsewhere = previous != null && File(previous.path).absoluteFile.parentFile != target.parentFile
                    if (elsewhere) {
                        Timber.w("A stored image of %s lives outside its directory; left there", download.itemName)
                        return@orNull false
                    }
                    val fresh = File(target.path + STAGING_SUFFIX).also { staging = it }
                    // A staging file left by an interrupted pass would be resumed with a `Range` into other bytes.
                    if (fresh.exists()) fresh.delete()
                    val written = downloader.download(planned.url, fresh, ioDispatcher) { _, _ -> }
                    if (sessionGate.currentIdentity() != identity) return@orNull false
                    transactionRunner.inTransaction { commit(download, planned, fresh, target, written) }
                } ?: false
            if (!committed) staging?.takeIf { it.exists() }?.delete()
            return committed
        }

        /** Re-reads the download inside the transaction: a delete or re-queue in between wins. */
        private suspend fun commit(
            download: DownloadEntity,
            planned: PlannedFile,
            fresh: File,
            target: File,
            written: Long,
        ): Boolean {
            val current =
                downloadDao
                    .getWithFiles(download.serverId, download.itemId)
                    ?.takeIf { it.download.status == DownloadStatus.DOWNLOADED }
                    ?: return false
            if (!fresh.renameTo(target)) throw IOException("Could not move the refreshed image into place")
            val previous = current.files.firstOrNull { it.type == planned.type }
            if (previous == null) {
                downloadDao.insertFile(
                    DownloadFileEntity(
                        itemId = download.itemId,
                        serverId = download.serverId,
                        type = planned.type,
                        fileName = target.name,
                        path = target.absolutePath,
                        url = planned.url,
                        bytesDownloaded = written,
                        bytesTotal = written,
                        status = DownloadStatus.DOWNLOADED,
                    ),
                )
            } else {
                downloadDao.updateFile(
                    previous.copy(
                        path = target.absolutePath,
                        url = planned.url,
                        bytesDownloaded = written,
                        bytesTotal = written,
                        status = DownloadStatus.DOWNLOADED,
                    ),
                )
            }
            return true
        }

        /** [runCatchingUnlessCancelled] folded to `null`: a failure leaves the image that was already there. */
        private inline fun <T> orNull(block: () -> T): T? =
            runCatchingUnlessCancelled(block)
                .onFailure { Timber.w(it, "Could not refresh a stored image") }
                .getOrNull()

        companion object {
            val ARTWORK_TYPES =
                setOf(
                    DownloadFileType.IMAGE_PRIMARY,
                    DownloadFileType.IMAGE_BACKDROP,
                    DownloadFileType.IMAGE_SERIES_PRIMARY,
                )

            private const val STAGING_SUFFIX = ".refresh"

            /**
             * Two image URLs name the same picture when they address the same item image under the same
             * tag. The origin is left out: the reachability probe moves the base address between LAN and
             * remote, and that is not new artwork.
             */
            fun sameImage(
                stored: String,
                planned: String,
            ): Boolean {
                val before = stored.toHttpUrlOrNull()
                val after = planned.toHttpUrlOrNull()
                if (before == null || after == null) return stored == planned
                return before.imagePath().equals(after.imagePath(), ignoreCase = true) &&
                    before.queryParameter("tag") == after.queryParameter("tag")
            }

            /** The path from `/Items/` on: a server behind a reverse proxy prefixes its own base path. */
            private fun HttpUrl.imagePath(): String {
                val path = encodedPath
                val at = path.lastIndexOf("/Items/", ignoreCase = true)
                return if (at >= 0) path.substring(at) else path
            }
        }
    }
