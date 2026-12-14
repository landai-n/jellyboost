package dev.jellyboost.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import dev.jellyboost.core.common.model.DownloadFileType
import dev.jellyboost.core.common.model.DownloadQuality
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.database.entities.DownloadEntity
import dev.jellyboost.core.database.entities.DownloadFileEntity
import dev.jellyboost.core.database.entities.DownloadProgress
import dev.jellyboost.core.database.entities.DownloadWithFiles
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID

@Suppress("TooManyFunctions")
@Dao
interface DownloadDao {
    /**
     * **Every server's rows**: downloads belong to the device, and the Downloads tab lists them all. Anything
     * that talks to a server about a row must go through a `serverId`-taking query instead.
     */
    fun observeAll(): Flow<List<DownloadWithFiles>> = observeAllRows().map { rows -> rows.map { it.ownFilesOnly() } }

    @Transaction
    @Query("SELECT * FROM downloads ORDER BY queuePosition ASC, createdAt DESC")
    fun observeAllRows(): Flow<List<DownloadWithFiles>>

    /**
     * Re-emitted on every throttled progress write and observed by every card — keep it a cheap projection.
     * One server's rows only: a card is an item of the server being browsed, and an item id alone would
     * badge it with another server's download of the same id.
     */
    @Query(
        "SELECT itemId, serverId, status, bytesDownloaded, bytesTotal FROM downloads WHERE serverId = :serverId",
    )
    fun observeProgress(serverId: UUID): Flow<List<DownloadProgress>>

    /**
     * **Every server's**, as the same cheap projection: what the device's storage holds is every row,
     * whoever enqueued it. Nothing that badges a card may read this — see [observeProgress].
     */
    @Query("SELECT itemId, serverId, status, bytesDownloaded, bytesTotal FROM downloads")
    fun observeProgressOnAllServers(): Flow<List<DownloadProgress>>

    @Query("SELECT SUM(bytesDownloaded) FROM download_files WHERE serverId = :serverId AND itemId = :itemId")
    fun observeBytesOnDisk(
        serverId: UUID,
        itemId: UUID,
    ): Flow<Long?>

    @Query("SELECT * FROM downloads WHERE serverId = :serverId AND itemId = :itemId")
    suspend fun get(
        serverId: UUID,
        itemId: UUID,
    ): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE serverId = :serverId AND itemId IN (:itemIds)")
    suspend fun getAll(
        serverId: UUID,
        itemIds: List<UUID>,
    ): List<DownloadEntity>

    /**
     * The stored artwork that can stand in for one image URL: the item's own file of [ownType], or any file of
     * [types] fetched from a URL containing [urlNeedle] (an album cover stored beside each of its tracks).
     * Any status: the caller keeps only a finished file still on disk.
     */
    @Query(
        """
        SELECT * FROM download_files
        WHERE serverId = :serverId AND (
          (itemId = :ownerId AND type = :ownType)
          OR (type IN (:types) AND instr(url, :urlNeedle) > 0)
        )
        """,
    )
    suspend fun artworkFiles(
        serverId: UUID,
        ownerId: UUID,
        ownType: DownloadFileType,
        types: List<DownloadFileType>,
        urlNeedle: String,
    ): List<DownloadFileEntity>

    /** One server's finished files of [types], whichever server is signed in. */
    @Query("SELECT * FROM download_files WHERE serverId = :serverId AND type IN (:types) AND status = :status")
    suspend fun filesOfTypes(
        serverId: UUID,
        types: List<DownloadFileType>,
        status: DownloadStatus,
    ): List<DownloadFileEntity>

    /** Every server's row for one item id — more than one only when two servers hand out the same id. */
    @Query("SELECT * FROM downloads WHERE itemId = :itemId")
    suspend fun getOnAnyServer(itemId: UUID): List<DownloadEntity>

    suspend fun getWithFiles(
        serverId: UUID,
        itemId: UUID,
    ): DownloadWithFiles? = getWithFilesRow(serverId, itemId)?.ownFilesOnly()

    @Transaction
    @Query("SELECT * FROM downloads WHERE serverId = :serverId AND itemId = :itemId")
    suspend fun getWithFilesRow(
        serverId: UUID,
        itemId: UUID,
    ): DownloadWithFiles?

    /**
     * `DOWNLOADING` is in the filter on purpose: such a row died mid-file, and Range resume is what picks it
     * up. The `serverId` test is what **holds** another server's unfinished rows: they keep their status and
     * their place in the queue and are simply never picked while the session is elsewhere.
     */
    suspend fun nextRunnable(serverId: UUID): DownloadWithFiles? = nextRunnableRow(serverId)?.ownFilesOnly()

    @Transaction
    @Query(
        """
        SELECT * FROM downloads
        WHERE serverId = :serverId AND status IN ('QUEUED', 'DOWNLOADING')
        ORDER BY queuePosition ASC, createdAt ASC
        LIMIT 1
        """,
    )
    suspend fun nextRunnableRow(serverId: UUID): DownloadWithFiles?

    @Query("SELECT itemId FROM downloads WHERE serverId = :serverId")
    suspend fun itemIds(serverId: UUID): List<UUID>

    /** Every server's: the storage root is one directory tree, so a name is taken whoever took it. */
    @Query("SELECT directoryName FROM downloads")
    suspend fun allDirectoryNames(): List<String>

    /** The rows one account enqueued on one server — what "delete my downloads too" means at sign-out. */
    @Query("SELECT * FROM downloads WHERE serverId = :serverId AND userId = :userId")
    suspend fun ownedBy(
        serverId: UUID,
        userId: UUID,
    ): List<DownloadEntity>

    /** How many servers have a row here; the Downloads tab names a row's server only above one. */
    @Query("SELECT COUNT(DISTINCT serverId) FROM downloads")
    fun observeServerCount(): Flow<Int>

    /** Every server's: there is one queue order on the device. */
    @Query("SELECT MAX(queuePosition) FROM downloads")
    suspend fun maxQueuePosition(): Int?

    @Query(
        """
        SELECT * FROM downloads
        WHERE serverId = :serverId AND seriesName = :seriesName AND quality = :quality AND status = 'DOWNLOADED'
        ORDER BY updatedAt DESC
        LIMIT :limit
        """,
    )
    suspend fun completedSiblings(
        serverId: UUID,
        seriesName: String,
        quality: DownloadQuality,
        limit: Int,
    ): List<DownloadEntity>

    @Query(
        """
        SELECT * FROM downloads
        WHERE serverId = :serverId AND seriesName = :seriesName AND quality = :quality
          AND status IN ('QUEUED', 'PAUSED')
          AND projectedBytes IS NULL AND sizeIsExact = 0
        ORDER BY queuePosition ASC
        """,
    )
    suspend fun unseededSiblings(
        serverId: UUID,
        seriesName: String,
        quality: DownloadQuality,
    ): List<DownloadEntity>

    /**
     * The `projectedBytes IS NULL` test must stay in the statement: a live `TranscodeSizeProjector`
     * measurement can land through [updateProgress] while this seed is still being computed, and a
     * measurement has to outrank a guess by construction. `bytesTotal` is deliberately never written here.
     */
    @Query(
        "UPDATE downloads SET projectedBytes = :projectedBytes, updatedAt = :updatedAt " +
            "WHERE serverId = :serverId AND itemId = :itemId AND projectedBytes IS NULL",
    )
    suspend fun setProjectedBytesIfAbsent(
        serverId: UUID,
        itemId: UUID,
        projectedBytes: Long,
        updatedAt: Instant,
    )

    /** Every server's, like [unfinished]: the queue tab lists and reorders one queue. */
    @Query("SELECT * FROM downloads WHERE status IN ('QUEUED', 'DOWNLOADING', 'PAUSED') ORDER BY queuePosition ASC")
    suspend fun pending(): List<DownloadEntity>

    /**
     * Every row the queue tab lists, in queue order — [pending] plus exactly the rows the engine
     * cannot pick up. A reorder renumbers over **this**: renumbering [pending] alone left a failed row
     * holding a stale `queuePosition` and drifting past the rows it was listed between. Renumbering
     * the superset is invisible to [pending] and [nextRunnable], which keep their own relative order
     * under any stable renumbering of a set that contains them.
     */
    @Query("SELECT * FROM downloads WHERE status != 'DOWNLOADED' ORDER BY queuePosition ASC")
    suspend fun unfinished(): List<DownloadEntity>

    /**
     * The `itemType IS NULL` test must stay in the statement: this runs on a background refresh while the
     * queue is writing, so reading the row first and deciding outside SQL would let an enqueue land in
     * between and have its columns overwritten from a stale server fetch.
     */
    @Query(
        """
        UPDATE downloads
        SET itemType = :type, seriesName = :seriesName, albumName = :albumName,
            artistName = :artistName, groupId = :groupId
        WHERE serverId = :serverId AND itemId = :itemId AND itemType IS NULL
        """,
    )
    @Suppress("LongParameterList")
    suspend fun backfillGrouping(
        serverId: UUID,
        itemId: UUID,
        type: ItemType,
        seriesName: String?,
        albumName: String?,
        artistName: String?,
        groupId: UUID?,
    )

    /**
     * The artist column is younger than [backfillGrouping]'s guard, so every row stamped between the two
     * has an `itemType` and no artist and would never be reached by that statement. The `artistName IS
     * NULL` test is what keeps this from overwriting a value an enqueue wrote: it fills the column once
     * and never again.
     */
    @Query(
        "UPDATE downloads SET artistName = :artistName " +
            "WHERE serverId = :serverId AND itemId = :itemId AND artistName IS NULL",
    )
    suspend fun backfillArtist(
        serverId: UUID,
        itemId: UUID,
        artistName: String?,
    )

    @Upsert
    suspend fun upsert(download: DownloadEntity)

    /**
     * The status test must stay in the statement. A cancel writes `CANCELLED`, the UI immediately offers
     * **Download** again, and a re-tap inside the cascade's stop window creates a fresh `QUEUED` row; an
     * unguarded delete removed *that* row and its files. `QUEUED`/`DOWNLOADING` at cascade time therefore
     * means a new owner. Callers claim their targets with [demoteRunnable] first; this re-checks the claim.
     *
     * @return `1` when the row was removed, `0` when it was left to its new owner.
     */
    @Query(
        "DELETE FROM downloads " +
            "WHERE serverId = :serverId AND itemId = :itemId AND status NOT IN ('QUEUED', 'DOWNLOADING')",
    )
    suspend fun deleteUnlessRunnable(
        serverId: UUID,
        itemId: UUID,
    ): Int

    @Query(
        "UPDATE downloads SET status = :status, errorMessage = :errorMessage, updatedAt = :updatedAt " +
            "WHERE serverId = :serverId AND itemId = :itemId",
    )
    suspend fun setStatus(
        serverId: UUID,
        itemId: UUID,
        status: DownloadStatus,
        updatedAt: Instant,
        errorMessage: String? = null,
    )

    /**
     * The status test must stay in the statement: pause writes `PAUSED` *before* stopping the worker, and an
     * unconditional claim would overwrite it and download the item the user just paused. `0` means the row
     * changed hands (paused, cancelled, deleted) since it was picked — skip it, do not transfer.
     */
    @Query(
        "UPDATE downloads SET status = 'DOWNLOADING', errorMessage = NULL, updatedAt = :updatedAt " +
            "WHERE serverId = :serverId AND itemId = :itemId AND status IN ('QUEUED', 'DOWNLOADING')",
    )
    suspend fun markDownloadingIfRunnable(
        serverId: UUID,
        itemId: UUID,
        updatedAt: Instant,
    ): Int

    /**
     * Must stay one transaction: a read of "is a target `DOWNLOADING`?" followed by a separate write lets
     * [markDownloadingIfRunnable] claim the row in between, so the caller skips stopping the worker and the
     * unguarded write buries the evidence — the item transfers to completion with nothing left to stop it.
     */
    @Transaction
    suspend fun demoteRunnable(
        serverId: UUID,
        itemIds: List<UUID>,
        status: DownloadStatus,
        updatedAt: Instant,
    ): Boolean {
        val tookLiveTransfer = setStatusIfDownloading(serverId, itemIds, status, updatedAt) > 0
        setStatusIfQueued(serverId, itemIds, status, updatedAt)
        return tookLiveTransfer
    }

    @Query(
        "UPDATE downloads SET status = :status, errorMessage = NULL, updatedAt = :updatedAt " +
            "WHERE serverId = :serverId AND itemId IN (:itemIds) AND status = 'DOWNLOADING'",
    )
    suspend fun setStatusIfDownloading(
        serverId: UUID,
        itemIds: List<UUID>,
        status: DownloadStatus,
        updatedAt: Instant,
    ): Int

    @Query(
        "UPDATE downloads SET status = :status, errorMessage = NULL, updatedAt = :updatedAt " +
            "WHERE serverId = :serverId AND itemId IN (:itemIds) AND status = 'QUEUED'",
    )
    suspend fun setStatusIfQueued(
        serverId: UUID,
        itemIds: List<UUID>,
        status: DownloadStatus,
        updatedAt: Instant,
    ): Int

    /**
     * Clearing [DownloadEntity.attemptCount] is why this is not a plain status write: a row that exhausted
     * its retry budget must get a full one back, or *Retry* would be worth exactly one attempt. One statement
     * for the whole batch — per-row mutations would stop/restart the WorkManager job once per row.
     */
    @Query(
        "UPDATE downloads SET status = 'QUEUED', errorMessage = NULL, attemptCount = 0, " +
            "updatedAt = :updatedAt WHERE serverId = :serverId AND itemId IN (:itemIds)",
    )
    suspend fun requeueForUser(
        serverId: UUID,
        itemIds: List<UUID>,
        updatedAt: Instant,
    )

    /** The status test keeps this from resurrecting an item cancelled or paused while it was in flight. */
    @Query(
        "UPDATE downloads SET status = 'QUEUED', errorMessage = NULL, attemptCount = :attemptCount, " +
            "updatedAt = :updatedAt WHERE serverId = :serverId AND itemId = :itemId AND status = 'DOWNLOADING'",
    )
    suspend fun requeueForRetry(
        serverId: UUID,
        itemId: UUID,
        attemptCount: Int,
        updatedAt: Instant,
    )

    @Query("UPDATE downloads SET attemptCount = 0 WHERE serverId = :serverId AND itemId = :itemId")
    suspend fun clearAttempts(
        serverId: UUID,
        itemId: UUID,
    )

    /**
     * Runs up to twice a second for the length of a multi-gigabyte transfer, so it stays a targeted `UPDATE`
     * that cannot race the queue's status writes. A `null` [projectedBytes] clears the projection.
     */
    @Query(
        "UPDATE downloads SET bytesDownloaded = :bytesDownloaded, bytesTotal = :bytesTotal, " +
            "projectedBytes = :projectedBytes, updatedAt = :updatedAt " +
            "WHERE serverId = :serverId AND itemId = :itemId",
    )
    @Suppress(
        // One parameter per column written, plus the two that name the row.
        "LongParameterList",
    )
    suspend fun updateProgress(
        serverId: UUID,
        itemId: UUID,
        bytesDownloaded: Long,
        bytesTotal: Long,
        projectedBytes: Long?,
        updatedAt: Instant,
    )

    @Query(
        "UPDATE downloads SET queuePosition = :position, updatedAt = :updatedAt " +
            "WHERE serverId = :serverId AND itemId = :itemId",
    )
    suspend fun setQueuePosition(
        serverId: UUID,
        itemId: UUID,
        position: Int,
        updatedAt: Instant,
    )

    /**
     * Run at worker start; the `WHERE` clause is the point — a paused, finished or failed row is not
     * interrupted and must keep the status it was given. Every server's rows: one transfer runs at a time,
     * so a `DOWNLOADING` row at worker start was interrupted whichever server it belongs to.
     */
    @Query(
        "UPDATE downloads SET status = 'QUEUED', updatedAt = :updatedAt WHERE status = 'DOWNLOADING'",
    )
    suspend fun requeueInterrupted(updatedAt: Instant)

    /**
     * The status test must stay in the statement: *Pause* writes `PAUSED` and *then* cancels the work, so an
     * unconditional requeue here overwrites it and [nextRunnable] picks the item straight back up.
     */
    @Query(
        "UPDATE downloads SET status = 'QUEUED', updatedAt = :updatedAt " +
            "WHERE serverId = :serverId AND itemId = :itemId AND status = 'DOWNLOADING'",
    )
    suspend fun requeueIfDownloading(
        serverId: UUID,
        itemId: UUID,
        updatedAt: Instant,
    )

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertFile(file: DownloadFileEntity): Long

    @Update
    suspend fun updateFile(file: DownloadFileEntity)

    @Query(
        "UPDATE download_files SET bytesDownloaded = :bytesDownloaded, bytesTotal = :bytesTotal " +
            "WHERE id = :fileId",
    )
    suspend fun updateFileProgress(
        fileId: Long,
        bytesDownloaded: Long,
        bytesTotal: Long,
    )

    @Query("UPDATE download_files SET status = :status WHERE id = :fileId")
    suspend fun setFileStatus(
        fileId: Long,
        status: DownloadStatus,
    )

    /** Keeps a `UserDataEntity` that still owes the server a change; the cascade drops only synced rows. */
    @Query("DELETE FROM user_data WHERE serverId = :serverId AND itemId IN (:itemIds) AND toBeSynced = 0")
    suspend fun deleteSyncedUserData(
        serverId: UUID,
        itemIds: List<UUID>,
    )
}
