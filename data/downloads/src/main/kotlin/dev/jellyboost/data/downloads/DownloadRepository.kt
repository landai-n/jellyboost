package dev.jellyboost.data.downloads

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.data.downloads.model.DownloadItem
import dev.jellyboost.data.downloads.model.DownloadKey
import dev.jellyboost.data.downloads.model.StorageLocations
import dev.jellyboost.data.downloads.model.StorageUsage
import kotlinx.coroutines.flow.Flow

/**
 * Everything the UI can do with downloads — the only type `:feature:*` modules see from
 * `:data:downloads`. Every read is a Room `Flow` and nothing here caches: the screens are a projection
 * of the database and stay correct across process death by construction.
 */
@Suppress(
    "TooManyFunctions",
)
interface DownloadRepository {
    /**
     * The active server's download states, keyed by item id: a card is an item of the server being
     * browsed, and another server's download of the same id is not this item's. Items with no row are
     * absent from the map; callers default to [DownloadState.NotDownloaded]. Empty while signed out.
     */
    fun observeStates(): Flow<Map<String, DownloadState>>

    /**
     * Every download on the device, every server's, queue order first — the Downloads screen's two tabs
     * come from this one list, and each row carries its own [DownloadItem.serverId].
     */
    fun observeDownloads(): Flow<List<DownloadItem>>

    fun observeStorage(): Flow<StorageUsage>

    /** Bytes the active server's [itemId] occupies on disk, or `null` when nothing of it is downloaded. */
    fun observeBytesOnDisk(itemId: String): Flow<Long?>

    /**
     * [serverId]'s download states, keyed by item id, whoever is signed in: another server's detail page
     * marks its own downloads, never the signed-in server's rows of the same ids.
     */
    fun observeStatesOf(serverId: String): Flow<Map<String, DownloadState>>

    /** [observeBytesOnDisk] for a row of any server. */
    fun observeBytesOnDiskOf(row: DownloadKey): Flow<Long?>

    fun observeStorageLocations(): Flow<StorageLocations>

    /**
     * Points future downloads at [volumeId]. **A location change is only allowed when no downloads
     * exist**, or when the caller has agreed to delete them all first: a finished download's file rows
     * hold absolute paths that nothing rewrites, so files left on the old volume would still be found —
     * until the card is pulled, at which point offline playback silently falls back to streaming.
     *
     * @param deleteExistingDownloads required when any download exists; the call fails otherwise, and
     *   nothing is changed.
     */
    suspend fun setStorageLocation(
        volumeId: String,
        deleteExistingDownloads: Boolean,
    ): AppResult<Unit>

    /** `true` while downloads are restricted to unmetered networks. */
    val wifiOnly: Flow<Boolean>

    suspend fun setWifiOnly(enabled: Boolean)

    /**
     * `true` while the network the device would use right now is metered. Paired with [wifiOnly] it is
     * what lets a screen say *why* a queue is standing still rather than only that it is; `false` when
     * there is no network at all, so an offline device never reads as "waiting for Wi-Fi".
     *
     * The `Flow` half of a deliberate pair — the synchronous one-shot is
     * `engine/MeteredConnection.isMetered()`, internal to this module. See its KDoc for why both exist.
     */
    val onMeteredNetwork: Flow<Boolean>

    /**
     * Re-fetches [itemId] in full, caches it and its parents as downloaded, queues it and makes sure
     * the queue is running. A container — season, series, album, artist, playlist — is expanded into
     * one download per child in the server's own order, skipping what is already on the device, so
     * callers never have to check the item's type. Always the active server's item.
     */
    suspend fun enqueue(itemId: String): AppResult<Unit>

    /** Puts the active server's download of [itemId] back in the queue — the detail screen's retry. */
    suspend fun resume(itemId: String): AppResult<Unit>

    /**
     * Removes the active server's downloads of [itemIds] — the detail screen's cancel and delete, which
     * act on the item being browsed. One batch, for [deleteRows]' reason.
     *
     * @return total bytes freed on disk.
     */
    suspend fun deleteAll(itemIds: List<String>): AppResult<Long>

    /** Stops the queue and marks [row] paused; its partial files stay on disk. */
    suspend fun pause(row: DownloadKey): AppResult<Unit>

    suspend fun resume(row: DownloadKey): AppResult<Unit>

    /**
     * Pauses several rows at once. Not a loop over [pause], and that is the entire point: every
     * single-item mutation stops and restarts the WorkManager job, so a bulk action built out of them
     * issued forty overlapping `REPLACE` enqueues, each drain running `requeueInterrupted` over rows
     * another was still writing. Rows that name nothing are not matched; the call still succeeds.
     */
    suspend fun pauseAll(rows: List<DownloadKey>): AppResult<Unit>

    /** Puts several paused or failed rows back in the queue — one transition, one restart. */
    suspend fun resumeAll(rows: List<DownloadKey>): AppResult<Unit>

    /**
     * Removes several rows entirely, whichever servers they belong to. The queue is stopped **once**,
     * before anything is unlinked, and started again once at the end; the files still go one item at a
     * time, each with its own cascade.
     *
     * @return total bytes freed on disk.
     */
    suspend fun deleteRows(rows: List<DownloadKey>): AppResult<Long>

    /**
     * Removes [row] entirely — files, rows and orphaned metadata. The same operation backs *Cancel* on
     * a queued item and *Delete* on a finished one.
     *
     * @return bytes freed on disk.
     */
    suspend fun delete(row: DownloadKey): AppResult<Long>

    /**
     * Removes every download [userId] enqueued on [serverId] — what *delete downloads too* means at
     * sign-out. The account is the caller's to capture before the session ends; other accounts'
     * downloads stay.
     *
     * @return total bytes freed on disk.
     */
    suspend fun deleteOwnedBy(
        serverId: String,
        userId: String,
    ): AppResult<Long>

    /**
     * Moves [row] into the queue place [target] holds, renumbering the rest. The queue is the device's
     * one queue, every server's rows in it.
     *
     * A **target, not an index**: the caller's list and the queue this renumbers are different
     * projections of the table — the screen shows every unfinished row, this one orders the rows the
     * engine can actually pick up — so the same integer names two different rows. Only identity
     * survives the gap. A target that is no longer pending leaves the queue untouched.
     */
    suspend fun move(
        row: DownloadKey,
        target: DownloadKey,
    ): AppResult<Unit>
}
