package dev.jellyboost.core.database.entities

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import dev.jellyboost.core.common.model.DownloadFileType
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.database.DatabaseConstants
import java.util.UUID

/**
 * One file belonging to a [DownloadEntity] — the media file, a subtitle track, a poster, a trickplay sheet.
 *
 * The unique index is what makes re-running the file plan idempotent: re-enqueueing an item, or resuming it
 * after a crash, matches the existing row for the same (item, type, stream, tile) instead of inserting a
 * second one and orphaning the first file on disk.
 *
 * `ON UPDATE CASCADE` exists for one writer: `ServerScopeDao.claimLegacyRows` re-homes a pre-v14 download
 * by rewriting its `serverId`, and its files have to follow in the same statement.
 *
 * @property streamIndex the media stream this file belongs to, for [DownloadFileType.SUBTITLE] and
 *   [DownloadFileType.AUDIO]; `null` otherwise. The unique index leans on it — two sidecars of one item are
 *   distinct rows only because their stream indices differ.
 * @property tileWidth the trickplay resolution the tiles were requested at; the URL cannot be rebuilt without it.
 * @property path stored as a plain string rather than a `Uri` so a future SAF backend can put a `content://`
 *   URI in the same column.
 * @property bytesTotal expected size, `0` until the server's `Content-Length` says otherwise.
 */
@Entity(
    tableName = "download_files",
    foreignKeys = [
        ForeignKey(
            entity = DownloadEntity::class,
            parentColumns = ["itemId", "serverId"],
            childColumns = ["itemId", "serverId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["itemId", "serverId"]),
        Index(value = ["itemId", "serverId", "type", "streamIndex", "tileIndex"], unique = true),
    ],
)
data class DownloadFileEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val itemId: UUID,
    @ColumnInfo(defaultValue = DatabaseConstants.LEGACY_OWNER)
    val serverId: UUID,
    val type: DownloadFileType,
    val streamIndex: Int? = null,
    val tileIndex: Int? = null,
    val tileWidth: Int? = null,
    val fileName: String,
    val path: String,
    val url: String,
    val bytesDownloaded: Long = 0L,
    val bytesTotal: Long = 0L,
    val status: DownloadStatus = DownloadStatus.QUEUED,
)

/**
 * Room's `@Relation` joins on **one** column, so [files] arrives matched on `itemId` alone and would carry
 * another server's files for the same item id. Every `DownloadDao` query returning this type passes it
 * through [ownFilesOnly] before anyone sees it.
 */
data class DownloadWithFiles(
    @Embedded val download: DownloadEntity,
    @Relation(parentColumn = "itemId", entityColumn = "itemId")
    val files: List<DownloadFileEntity>,
) {
    val bytesOnDisk: Long get() = files.sumOf { it.bytesDownloaded }

    fun ownFilesOnly(): DownloadWithFiles =
        if (files.all { it.serverId == download.serverId }) {
            this
        } else {
            copy(files = files.filter { it.serverId == download.serverId })
        }
}
