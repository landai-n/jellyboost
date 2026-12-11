package dev.jellyboost.feature.downloads

import dev.jellyboost.core.common.model.DownloadQuality
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.data.downloads.model.DownloadItem
import java.util.UUID

/**
 * The union of every field the six test classes in this package need, each defaulted to the plainest
 * value that type-checks, so a test's own helper names only what it varies.
 */
@Suppress("LongParameterList")
internal fun downloadItem(
    itemId: String = "1",
    serverId: String = SERVER_A,
    title: String = "Arrival",
    seriesName: String? = null,
    status: DownloadStatus = DownloadStatus.DOWNLOADING,
    bytesDownloaded: Long = 0L,
    bytesTotal: Long = 1_000L,
    bytesOnDisk: Long = 0L,
    queuePosition: Int = 0,
    quality: DownloadQuality = DownloadQuality.ORIGINAL,
    projectedBytes: Long? = null,
    sizeIsExact: Boolean = false,
    errorMessage: String? = null,
    itemType: ItemType? = null,
    albumName: String? = null,
    artistName: String? = null,
    groupId: UUID? = null,
    item: JellyfinItem? = null,
    seasonArtworkUrl: String? = null,
) = DownloadItem(
    itemId = itemId,
    serverId = serverId,
    title = title,
    seriesName = seriesName,
    status = status,
    bytesDownloaded = bytesDownloaded,
    bytesTotal = bytesTotal,
    bytesOnDisk = bytesOnDisk,
    queuePosition = queuePosition,
    quality = quality,
    projectedBytes = projectedBytes,
    sizeIsExact = sizeIsExact,
    errorMessage = errorMessage,
    itemType = itemType,
    albumName = albumName,
    artistName = artistName,
    groupId = groupId,
    item = item,
    seasonArtworkUrl = seasonArtworkUrl,
)

/** The server the fixtures' rows were downloaded from, unless a test names another. */
internal const val SERVER_A = "00000000-0000-000a-0000-00000000000a"

/** A second server that hands out the same item ids as [SERVER_A]. */
internal const val SERVER_B = "00000000-0000-000b-0000-00000000000b"
