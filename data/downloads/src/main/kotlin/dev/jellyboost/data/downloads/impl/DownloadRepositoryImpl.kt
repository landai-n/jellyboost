package dev.jellyboost.data.downloads.impl

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.core.common.model.DownloadStatus
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.database.TransactionRunner
import dev.jellyboost.core.database.dao.DownloadDao
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.entities.DownloadProgress
import dev.jellyboost.core.database.entities.DownloadWithFiles
import dev.jellyboost.core.datastore.AppPreferences
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.connectivity.ConnectivityMonitor
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.identity
import dev.jellyboost.data.cache.ItemEntityMapper
import dev.jellyboost.data.downloads.DownloadRepository
import dev.jellyboost.data.downloads.model.DownloadItem
import dev.jellyboost.data.downloads.model.DownloadKey
import dev.jellyboost.data.downloads.model.StorageLocations
import dev.jellyboost.data.downloads.model.StorageUsage
import dev.jellyboost.data.downloads.model.StorageVolumeOption
import dev.jellyboost.data.downloads.storage.DownloadStorage
import dev.jellyboost.data.downloads.storage.DownloadVolume
import dev.jellyboost.data.downloads.storage.StorageLocationManager
import dev.jellyboost.data.downloads.work.DownloadScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.Clock
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * [DownloadRepository] over Room, the storage backend and WorkManager.
 *
 * Every mutation ends by (re)starting the queue: the worker is idempotent and drains whatever Room
 * says is pending, so there is exactly one place where downloading actually happens.
 *
 * Two kinds of caller, two ways of naming a row. The Downloads tab lists every server's rows and acts
 * on a [DownloadKey] it got from the row itself; the browsing screens act on the item they show, which
 * is always the active session's server — those calls resolve the server from the session state and
 * fail [AppError.Unauthorized] without one, rather than guess.
 */
@Singleton
// One override per operation of the repository interface, which is the surface being implemented.
@Suppress(
    "TooManyFunctions",
)
internal class DownloadRepositoryImpl
    @Suppress(
        "LongParameterList",
    )
    @Inject
    constructor(
        private val downloadDao: DownloadDao,
        private val itemDao: ItemDao,
        private val itemMapper: ItemEntityMapper,
        private val enqueuer: DownloadEnqueuer,
        private val deleter: DownloadDeleter,
        private val scheduler: DownloadScheduler,
        private val storage: DownloadStorage,
        private val locations: StorageLocationManager,
        private val preferences: AppPreferences,
        private val sessionRepository: SessionRepository,
        private val connectivity: ConnectivityMonitor,
        private val clock: Clock,
        private val transactionRunner: TransactionRunner,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        @ApplicationScope private val appScope: CoroutineScope,
    ) : DownloadRepository {
        /**
         * The one Room subscription every `DownloadBadge` reads from: four ViewModels call
         * [observeStates], and a cold flow each would be four independent `observeProgress()`
         * collectors re-running the same map over the same rows. Re-subscribed when the session moves to
         * another server, so a card never wears another server's mark for the same item id.
         *
         * `by lazy` because this is a constructor property — building the chain eagerly would call
         * `observeProgress()` in every unit test that never subscribes.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        private val downloadStates: StateFlow<Map<String, DownloadState>> by lazy {
            activeServer()
                .flatMapLatest { serverId ->
                    if (serverId == null) {
                        flowOf(emptyMap())
                    } else {
                        downloadDao
                            .observeProgress(serverId)
                            .map { rows -> rows.associate { it.itemId.toString() to it.toDownloadState() } }
                    }
                }
                // Progress writes land up to twice a second; without this every card in the app recomposes on each.
                .distinctUntilChanged()
                .flowOn(ioDispatcher)
                .stateIn(
                    scope = appScope,
                    started = SharingStarted.WhileSubscribed(STATES_STOP_TIMEOUT_MS),
                    initialValue = emptyMap(),
                )
        }

        override fun observeStates(): Flow<Map<String, DownloadState>> = downloadStates

        /** The server the session is on; `null` while signed out. Only a change of server re-emits. */
        private fun activeServer(): Flow<UUID?> =
            sessionRepository.sessionState
                .map { it.identity?.serverId }
                .distinctUntilChanged()

        private fun activeIdentity(): SessionIdentity? = sessionRepository.sessionState.value.identity

        /**
         * The download list, with each row joined to the item it belongs to.
         *
         * The join is **memoised** per subscription: rebuilding it would `Json.decodeFromString` every
         * downloaded item's full `BaseItemDto` on every emission, two to six times a second for the
         * length of a transfer. The cache lives *inside* the flow, so it is touched only by this
         * flow's own collector — which is what makes it safe without a lock — and dies with the
         * subscription instead of holding every item's metadata for the life of the process.
         *
         * Every server's rows: the downloads are the device's. Each is joined to its **own** server's
         * cached item, so two servers' downloads of the same item id stay two rows with two titles.
         * Another server's rows draw the artwork they stored, never the signed-in server's URLs; the
         * memo starts over at the first emission after the session moves to another server, since which
         * rows are another server's changes with it.
         */
        override fun observeDownloads(): Flow<List<DownloadItem>> =
            flow {
                var builtFor: UUID? = activeIdentity()?.serverId
                var metadata = DownloadMetadataCache(itemDao, itemMapper)
                var seasons = SeasonArtworkCache(itemDao, itemMapper)
                emitAll(
                    downloadDao.observeAll().map { rows ->
                        val active = activeIdentity()?.serverId
                        if (active != builtFor) {
                            builtFor = active
                            metadata = DownloadMetadataCache(itemDao, itemMapper)
                            seasons = SeasonArtworkCache(itemDao, itemMapper)
                        }
                        toDownloadItems(rows, metadata, seasons)
                    },
                )
            }
                // `observeAll` is a `@Transaction` over two tables, so one throttled progress update
                // re-emits it two or three times — once for the file row, once for the item row.
                .distinctUntilChanged()
                .flowOn(ioDispatcher)

        /**
         * How much of the volume the downloads root occupies, and how much of it is left.
         *
         * `usedBytes()` is a `stat()` of *every* file under the root, so it must not be keyed on
         * `observeProgress` — which lands twice a second for the whole of a transfer. Three coarser
         * things move it instead: the *shape* of the download table, a slow [STORAGE_WALK_INTERVAL]
         * tick while anything is `DOWNLOADING` (the file grows without any row's shape changing), and
         * the selected volume — switching location with an empty queue changes no download row, so the
         * header would otherwise keep reporting the old volume's free space.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        override fun observeStorage(): Flow<StorageUsage> =
            combine(downloadShape, locations.selectedVolumeId) { shape, _ -> shape }
                .flatMapLatest { shape -> if (shape.transferring) walkTicks() else flowOf(Unit) }
                .map {
                    StorageUsage(
                        usedBytes = storage.usedBytes(),
                        availableBytes = storage.availableBytes(),
                        rootPath = storage.rootPath,
                    )
                }.distinctUntilChanged()
                .flowOn(ioDispatcher)

        /**
         * Bytes [itemId] occupies on disk right now. An id that does not parse names nothing on disk
         * either, so it answers `null` rather than failing the screen over it.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        override fun observeBytesOnDisk(itemId: String): Flow<Long?> {
            val id = itemId.toUuidOrNull() ?: return flowOf(null)
            return activeServer()
                .flatMapLatest { serverId ->
                    if (serverId == null) flowOf(null) else downloadDao.observeBytesOnDisk(serverId, id)
                }
                // `download_files` is written on every throttled progress sample of *any* item in the
                // queue, and Room re-runs the `SUM` for each of them.
                .distinctUntilChanged()
                .flowOn(ioDispatcher)
        }

        override fun observeStatesOf(serverId: String): Flow<Map<String, DownloadState>> {
            val server = serverId.toUuidOrNull() ?: return flowOf(emptyMap())
            return downloadDao
                .observeProgress(server)
                .map { rows -> rows.associate { it.itemId.toString() to it.toDownloadState() } }
                .distinctUntilChanged()
                .flowOn(ioDispatcher)
        }

        override fun observeBytesOnDiskOf(row: DownloadKey): Flow<Long?> {
            val id = row.toRowId() ?: return flowOf(null)
            return downloadDao
                .observeBytesOnDisk(id.serverId, id.itemId)
                .distinctUntilChanged()
                .flowOn(ioDispatcher)
        }

        /**
         * The download table reduced to what changes which files exist.
         *
         * Two flows subscribe ([observeStorage] and [observeStorageLocations]) and the Downloads
         * screen shows both at once, so a cold flow would mean two full reads of the table per
         * progress sample — the samples this projection exists to *not* pay for.
         *
         * `shareIn(replay = 1)` rather than `stateIn`: a `StateFlow` needs an initial value, and the
         * only honest one is an empty table, which both consumers would briefly believe. `by lazy` for
         * [downloadStates]' reason.
         *
         * Every server's rows: the files on the volume, and the count that gates a location switch, are
         * the device's whoever enqueued them.
         */
        private val downloadShape: Flow<DownloadShape> by lazy {
            downloadDao
                .observeProgressOnAllServers()
                .map { rows ->
                    DownloadShape(rows.mapTo(mutableSetOf()) { DownloadRowId(it.serverId, it.itemId) to it.status })
                }.distinctUntilChanged()
                .flowOn(ioDispatcher)
                .shareIn(
                    scope = appScope,
                    started = SharingStarted.WhileSubscribed(STATES_STOP_TIMEOUT_MS),
                    replay = 1,
                )
        }

        /**
         * `locations.resolve()` re-scans the mounted volumes, so it must not be keyed on raw progress;
         * only the *count* of downloads matters, which [downloadShape] answers.
         */
        override fun observeStorageLocations(): Flow<StorageLocations> =
            combine(downloadShape, locations.selectedVolumeId) { shape, selectedId ->
                val selection = locations.resolve(selectedId)
                StorageLocations(
                    volumes = selection.volumes.map(DownloadVolume::toOption),
                    activeVolumeId = selection.active?.id,
                    selectedVolumeMissing = selection.selectionMissing,
                    downloadCount = shape.rows.size,
                )
            }.distinctUntilChanged()
                .flowOn(ioDispatcher)

        override suspend fun setStorageLocation(
            volumeId: String,
            deleteExistingDownloads: Boolean,
        ): AppResult<Unit> =
            withContext(ioDispatcher) {
                @Suppress("TooGenericExceptionCaught")
                try {
                    // Refuse an id no mounted volume answers to rather than storing it: the manager
                    // would fall back to the primary, and the picker would show a selection the user
                    // never made.
                    if (locations.resolve(volumeId).active?.id != volumeId) {
                        return@withContext AppResult.Failure(AppError.NotFound(volumeId))
                    }

                    if (locations.activeVolume()?.id == volumeId) {
                        // Already writing here, so nothing moves and nothing has to be deleted. This
                        // is also the path that clears a *stale* choice the user can no longer reach.
                        locations.select(volumeId)
                        return@withContext AppResult.Success(Unit)
                    }

                    // Every server's: the files of all of them are on the volume being left.
                    val existing = downloadDao.observeAll().first().map { DownloadRowId(it.download) }
                    if (existing.isNotEmpty() && !deleteExistingDownloads) {
                        // Not an exception: the caller asked whether it could, and the answer is no.
                        Timber.w("Refusing to switch storage to %s: %d downloads exist", volumeId, existing.size)
                        return@withContext AppResult.Failure(AppError.Storage())
                    }

                    if (existing.isNotEmpty()) {
                        // Claim, stop, then delete — before the root moves, or the cascade would look
                        // on the new volume for files that are on the old one, and the downloader
                        // could still be holding a handle. The claim is not decoration:
                        // `deleteUnlessRunnable` skips rows the queue can still reach, so an
                        // unclaimed QUEUED row would survive the switch pointing at the old volume.
                        downloadDao.demoteRunnable(existing, DownloadStatus.CANCELLED, clock.instant())
                        scheduler.stop()
                        deleter.deleteAll(existing)
                    }

                    locations.select(volumeId)
                    AppResult.Success(Unit)
                } catch (cancellation: CancellationException) {
                    // Settings' scope, so this is the user leaving the screen mid-switch rather than
                    // a switch that failed.
                    throw cancellation
                } catch (error: Exception) {
                    // Stays broad: the block mixes Room, the filesystem and WorkManager, so narrowing
                    // to `SQLiteException` would let an ejected card crash instead of answering.
                    Timber.e(error, "Could not switch download storage to %s", volumeId)
                    AppResult.Failure(AppError.Storage(error))
                }
            }

        override val wifiOnly: Flow<Boolean> get() = preferences.downloadOverWifiOnly

        override val onMeteredNetwork: Flow<Boolean> get() = connectivity.isMetered

        override suspend fun setWifiOnly(enabled: Boolean) {
            preferences.setDownloadOverWifiOnly(enabled)
            // A running job keeps the constraints it was enqueued with, so the new rule only takes
            // effect on a restart.
            scheduler.restart()
        }

        override suspend fun enqueue(itemId: String): AppResult<Unit> {
            val id = itemId.toUuidOrNull() ?: return AppResult.Failure(AppError.NotFound(itemId))
            val identity = activeIdentity() ?: return AppResult.Failure(AppError.Unauthorized())

            return when (val result = enqueuer.enqueue(id, identity)) {
                is AppResult.Failure -> result
                is AppResult.Success -> {
                    scheduler.ensureRunning()
                    AppResult.Success(Unit)
                }
            }
        }

        override suspend fun resume(itemId: String): AppResult<Unit> {
            val serverId = activeIdentity()?.serverId ?: return AppResult.Failure(AppError.Unauthorized())
            return resume(DownloadKey(serverId = serverId.toString(), itemId = itemId))
        }

        override suspend fun deleteAll(itemIds: List<String>): AppResult<Long> {
            val serverId = activeIdentity()?.serverId ?: return AppResult.Failure(AppError.Unauthorized())
            return deleteRows(itemIds.map { DownloadKey(serverId = serverId.toString(), itemId = it) })
        }

        override suspend fun pause(row: DownloadKey): AppResult<Unit> = pauseAll(listOf(row))

        override suspend fun resume(row: DownloadKey): AppResult<Unit> =
            mutateAll(listOf(row)) { rows ->
                rows.forEach { (serverId, itemId) ->
                    downloadDao.setStatus(serverId, itemId, DownloadStatus.QUEUED, clock.instant())
                    // A user asking again is a fresh start: a row that spent its retry budget on a
                    // server that was down must not be worth exactly one attempt now that it is back.
                    downloadDao.clearAttempts(serverId, itemId)
                }
                scheduler.restartOrJoin(downloadDao)
            }

        override suspend fun pauseAll(rows: List<DownloadKey>): AppResult<Unit> =
            mutateAll(rows) { ids ->
                // One transaction per server decides *and* writes: a separate read-then-write leaves a
                // window for the drain's claim, and the item the user just paused would download to
                // completion with nobody left to stop it. The batch already excludes the running
                // transcode, and stopping the worker for it anyway would restart that encode from byte
                // zero — the exact thing the button is designed not to do.
                val interruptsTransfer =
                    downloadDao.demoteRunnable(ids, DownloadStatus.PAUSED, clock.instant())
                if (interruptsTransfer) {
                    // Cancelling the work is the only way to interrupt a transfer already in flight.
                    scheduler.stop()
                    scheduler.ensureRunning()
                }
            }

        override suspend fun resumeAll(rows: List<DownloadKey>): AppResult<Unit> =
            mutateAll(rows) { ids ->
                ids.groupBy({ it.serverId }, { it.itemId }).forEach { (serverId, itemIds) ->
                    downloadDao.requeueForUser(serverId, itemIds, clock.instant())
                }
                scheduler.restartOrJoin(downloadDao)
            }

        override suspend fun delete(row: DownloadKey): AppResult<Long> = deleteRows(listOf(row))

        override suspend fun deleteRows(rows: List<DownloadKey>): AppResult<Long> {
            val ids = rows.map { it.toRowId() ?: return AppResult.Failure(AppError.NotFound(it.itemId)) }
            return deleteRowIds(ids)
        }

        override suspend fun deleteOwnedBy(
            serverId: String,
            userId: String,
        ): AppResult<Long> {
            val server = serverId.toUuidOrNull()
            val user = userId.toUuidOrNull()
            if (server == null || user == null) {
                return AppResult.Failure(AppError.NotFound(if (server == null) serverId else userId))
            }
            val owned = ownedRowIds(server, user) ?: return AppResult.Failure(AppError.Storage())
            return deleteRowIds(owned)
        }

        /** `null` when the rows cannot be read, which is not the same answer as "none". */
        private suspend fun ownedRowIds(
            serverId: UUID,
            userId: UUID,
        ): List<DownloadRowId>? =
            withContext(ioDispatcher) {
                @Suppress("TooGenericExceptionCaught")
                try {
                    downloadDao.ownedBy(serverId, userId).map(::DownloadRowId)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Exception) {
                    Timber.e(error, "Could not list the downloads of the account signing out")
                    null
                }
            }

        private suspend fun deleteRowIds(ids: List<DownloadRowId>): AppResult<Long> {
            // Nothing to unlink, so nothing worth stopping the queue for.
            if (ids.isEmpty()) return AppResult.Success(0L)

            return withContext(ioDispatcher) {
                @Suppress("TooGenericExceptionCaught")
                try {
                    // Take the targets out of the queue's reach *before* unlinking anything: the same
                    // transaction flips every runnable target to CANCELLED and answers whether the
                    // live transfer was among them, so a later claim refuses the row and `stop()` is
                    // guaranteed to be behind us. Conditional on that answer, or an unrelated
                    // in-flight transcode is cancelled from byte zero.
                    if (downloadDao.demoteRunnable(ids, DownloadStatus.CANCELLED, clock.instant())) {
                        scheduler.stop()
                    }
                    // One cascade for the whole batch — a per-row loop would re-run the orphan prune
                    // (a full-table metadata read) once per deleted item.
                    val freed = deleter.deleteAll(ids)
                    // Something else may still be queued behind the deleted items.
                    scheduler.ensureRunning()
                    AppResult.Success(freed)
                } catch (cancellation: CancellationException) {
                    // See `mutateAll` below: a cancelled caller is not a failed delete.
                    throw cancellation
                } catch (error: Exception) {
                    // Broad on purpose — `deleter.deleteAll` unlinks files, so this catches an ejected volume too.
                    Timber.e(error, "Could not delete downloads %s", ids)
                    AppResult.Failure(AppError.Storage(error))
                }
            }
        }

        /**
         * `unfinished()`, not `pending()`: this must renumber exactly the list the user reordered, or
         * the rows the engine skips keep a stale position and drift past the ones they were listed
         * between. The target arrives as a **key** for the same reason — the caller cannot index into
         * a snapshot it does not hold — and the key doubles as the guard: a target that finished or was
         * deleted between the tap and this read is absent here, there is no place left to take, and
         * nothing is written. A no-op rather than a failure, since the row aimed at is already gone
         * from the list it was aimed at in.
         */
        override suspend fun move(
            row: DownloadKey,
            target: DownloadKey,
        ): AppResult<Unit> =
            mutateAll(listOf(row)) { (moved) ->
                // One transaction, per the read-decide-write rule: the identity guard and the
                // renumber both resolve against this snapshot, and a row changing status between
                // the read and the last write would split the list the guard promised to keep.
                transactionRunner.inTransaction {
                    val targetId = target.toRowId() ?: return@inTransaction
                    val queue = downloadDao.unfinished()
                    // Resolved before the moved row leaves the list: dropping it first would shift
                    // every index below it and land a downward move one place short.
                    val targetIndex =
                        queue.indexOfFirst { DownloadRowId(it) == targetId }.takeIf { it >= 0 }
                            ?: return@inTransaction

                    val reordered = queue.filter { DownloadRowId(it) != moved }.toMutableList()
                    downloadDao.get(moved.serverId, moved.itemId)?.let {
                        reordered.add(targetIndex.coerceAtMost(reordered.size), it)
                    }

                    val now = clock.instant()
                    // Renumbered from zero on every move: gaps left by completed or deleted items
                    // would otherwise make "position" mean something other than "place in the list".
                    reordered.forEachIndexed { index, entry ->
                        if (entry.queuePosition != index) {
                            downloadDao.setQueuePosition(entry.serverId, entry.itemId, index, now)
                        }
                    }
                }
            }

        /**
         * Runs a mutation over a set of rows: the block is called **once**, with every row. An empty list
         * is a success that does nothing — a bulk action whose targets all finished while the user was
         * reaching for the button must not stop and restart the queue for nothing.
         */
        private suspend fun mutateAll(
            rows: List<DownloadKey>,
            block: suspend (List<DownloadRowId>) -> Unit,
        ): AppResult<Unit> {
            val ids = rows.map { it.toRowId() ?: return AppResult.Failure(AppError.NotFound(it.itemId)) }
            if (ids.isEmpty()) return AppResult.Success(Unit)

            return withContext(ioDispatcher) {
                @Suppress("TooGenericExceptionCaught")
                try {
                    block(ids)
                    AppResult.Success(Unit)
                } catch (cancellation: CancellationException) {
                    // Every mutation runs in the *caller's* coroutine — a ViewModel scope that dies
                    // with the screen — and a cancelled scope is not a failed pause.
                    throw cancellation
                } catch (error: Exception) {
                    // Not narrowed to `SQLiteException`: `block` also drives `DownloadScheduler`, and
                    // a pause that cannot reach WorkManager is a failed pause, not a crash.
                    Timber.e(error, "Download operation failed for %s", rows)
                    AppResult.Failure(AppError.Storage(error))
                }
            }
        }

        /**
         * Joins download rows to the cached items they belong to — one lookup for the whole list, since
         * the Downloads screen re-reads on every throttled progress write. The seasons the episodes
         * belong to are a **second** batched lookup over the same cached table, not a query per row.
         */
        private suspend fun toDownloadItems(
            rows: List<DownloadWithFiles>,
            metadata: DownloadMetadataCache,
            seasons: SeasonArtworkCache,
        ): List<DownloadItem> {
            // Both asked even for an empty list, which is what lets the caches forget a deleted download.
            val items = metadata.itemsFor(rows.map { DownloadRowId(it.download) })
            val seasonArtwork = seasons.artworkFor(items)
            if (rows.isEmpty()) return emptyList()

            return rows.map { row ->
                val key = DownloadRowId(row.download)
                val item = items[key]
                DownloadItem(
                    itemId = row.download.itemId.toString(),
                    serverId = row.download.serverId.toString(),
                    title = row.download.itemName,
                    seriesName = row.download.seriesName,
                    status = row.download.status,
                    bytesDownloaded = row.download.bytesDownloaded,
                    bytesTotal = row.download.bytesTotal,
                    bytesOnDisk = row.bytesOnDisk,
                    queuePosition = row.download.queuePosition,
                    quality = row.download.quality,
                    projectedBytes = row.download.projectedBytes,
                    sizeIsExact = row.download.sizeIsExact,
                    errorMessage = row.download.errorMessage,
                    itemType = row.download.itemType,
                    albumName = row.download.albumName,
                    artistName = row.download.artistName,
                    groupId = row.download.groupId,
                    item = item,
                    seasonArtworkUrl = item?.seasonId?.let { seasonArtwork[SeasonRef(key.serverId, it)] },
                )
            }
        }

        internal companion object {
            /**
             * Long enough that the walk costs nothing measurable over a transfer, short enough that the
             * Downloads header is never more than a quarter-minute stale.
             */
            val STORAGE_WALK_INTERVAL: Duration = 15.seconds

            /**
             * Long enough to survive a rotation or a there-and-back between two badge-showing screens
             * without dropping and re-querying; short enough that leaving them all stops the query.
             */
            const val STATES_STOP_TIMEOUT_MS = 5_000L
        }
    }

/**
 * The parsed metadata of the downloaded items, kept across the emissions of one subscription.
 *
 * `revisedAt` is the whole key, and **not** `cachedAt`: two writers deliberately carry a row's old
 * `cachedAt` across an in-place rewrite to keep the offline "recently downloaded" order still
 * (`DownloadedMetadataRefresher.store`, `BrowseCacheWriter.mergeRows`), so a memo keyed on it would
 * hold a decoded blob that no longer exists — a replaced poster tag or a renamed season would never
 * reach an open screen. `revisedAt` is stamped by every upsert path, so an entry survives exactly as
 * long as the blob it was decoded from. [ItemDao.getCacheKeys] reads both columns *without* the `dto`
 * blob, which is what makes the steady state of a transfer one narrow query per emission instead of a
 * full re-parse.
 *
 * A failed parse is cached as a `null` item rather than dropped, or a corrupt blob would be re-decoded
 * on every progress write. Not thread-safe by design — see [DownloadRepositoryImpl.observeDownloads].
 */
private class DownloadMetadataCache(
    private val itemDao: ItemDao,
    private val itemMapper: ItemEntityMapper,
) {
    private val parsed = mutableMapOf<DownloadRowId, CachedMetadata>()

    /**
     * The items behind [ids], parsing only the rows whose cached blob changed since last time. Each id
     * is looked up on its own server: the same item id on two servers is two cached rows.
     *
     * The `getCacheKeys` probe runs on **every** emission on purpose: it is the only thing that
     * notices a *metadata* refresh written behind an open Downloads screen, which is pinned by
     * `DownloadRepositoryImplTest`.
     */
    suspend fun itemsFor(ids: List<DownloadRowId>): Map<DownloadRowId, JellyfinItem> {
        if (ids.isEmpty()) {
            parsed.clear()
            return emptyMap()
        }

        val keys =
            ids.groupBy({ it.serverId }, { it.itemId }).flatMap { (serverId, itemIds) ->
                val serverKeys = itemDao.getCacheKeys(serverId, itemIds)
                val stale = serverKeys.filter { parsed[DownloadRowId(serverId, it.id)]?.revisedAt != it.revisedAt }

                if (stale.isNotEmpty()) {
                    val artwork = itemMapper.artworkOf(serverId)
                    itemDao.getItems(serverId, stale.map { it.id }).forEach { entity ->
                        parsed[DownloadRowId(serverId, entity.id)] =
                            CachedMetadata(entity.revisedAt, itemMapper.toDomainOrNull(entity, null, artwork))
                    }
                }
                serverKeys.map { DownloadRowId(serverId, it.id) }
            }

        // A deleted download must not keep its metadata alive for the rest of the subscription.
        parsed.keys.retainAll(keys.toSet())

        return buildMap {
            keys.forEach { key -> parsed[key]?.item?.let { put(key, it) } }
        }
    }
}

private class CachedMetadata(
    val revisedAt: Instant,
    val item: JellyfinItem?,
)

/**
 * The poster of every season the downloaded episodes belong to, keyed by the `seasonId` the episode
 * itself carries. The season is a cached parent row of its own — `DownloadedMetadataRefresher` and
 * `DownloadEnqueuer` both write it — so resolving it here is a join, not a network read.
 *
 * A second [DownloadMetadataCache] rather than the item one: that cache evicts every id it was not
 * just asked for, and the seasons are not downloads. It therefore inherits that cache's `revisedAt`
 * key, which is what makes a season **rewritten in place** by the metadata refresh — new poster tag,
 * renamed season, same `cachedAt` — reach a screen that is already open. Both probes are
 * `getCacheKeys`, which reads no blob, so the steady state of a transfer stays two narrow queries per
 * emission and no parse — the same bargain the item join makes, and the reason a header's poster
 * costs nothing on the two-to-six-writes-a-second progress path.
 */
private class SeasonArtworkCache(
    itemDao: ItemDao,
    itemMapper: ItemEntityMapper,
) {
    private val metadata = DownloadMetadataCache(itemDao, itemMapper)

    /** An episode's season, on its server → the season's primary image; absent where either is gone. */
    suspend fun artworkFor(items: Map<DownloadRowId, JellyfinItem>): Map<SeasonRef, String> {
        // Parsed once per distinct season, and the raw id is kept: it is what the episode is keyed by,
        // so the lookup never has to agree with `UUID.toString()` about formatting. A season is looked
        // up on its episode's own server, where the enqueue cached it.
        val ids =
            items.entries
                .mapNotNullTo(LinkedHashSet()) { (key, item) -> item.seasonId?.let { SeasonRef(key.serverId, it) } }
                .mapNotNull { ref -> ref.seasonId.toUuidOrNull()?.let { ref to DownloadRowId(ref.serverId, it) } }
        val seasons = metadata.itemsFor(ids.map { (_, id) -> id })
        return buildMap {
            ids.forEach { (ref, id) -> seasons[id]?.primaryImageUrl?.let { put(ref, it) } }
        }
    }
}

/** A season as an episode names it: on the episode's server, spelled the way the episode spells it. */
private data class SeasonRef(
    val serverId: UUID,
    val seasonId: String,
)

/**
 * The coarse shape of the download table. Byte counts are deliberately absent: they are the part that
 * changes twice a second, and what they do to the files on disk is covered by the transfer tick.
 */
private data class DownloadShape(
    val rows: Set<Pair<DownloadRowId, DownloadStatus>>,
) {
    /** Whether some file is being written right now, and so is growing between two walks. */
    val transferring: Boolean get() = rows.any { (_, status) -> status == DownloadStatus.DOWNLOADING }
}

/**
 * What [restartOrJoin] consults before restarting the worker: a restart cancels the running job, and
 * a cancelled transcode restarts from byte zero. Pause and delete do *not* read this — their answer
 * has to be atomic with the status write, so they get it from `DownloadDao.demoteRunnable`.
 */
private suspend fun DownloadDao.isDownloadingAnything(): Boolean =
    pending().any { row -> row.status == DownloadStatus.DOWNLOADING }

/**
 * Brings the queue up for freshly re-queued rows without disturbing a live transfer. `restart()`
 * re-reads the constraints and breaks the worker out of a retry backoff, but it does so by
 * **cancelling** the running worker — discarding every byte of an unrelated mid-transcode. With a live
 * transfer the drain loop picks the re-queued rows up from `nextRunnable()` on its own, and
 * `ensureRunning` (KEEP) merely covers the race where it finishes in between.
 */
private suspend fun DownloadScheduler.restartOrJoin(dao: DownloadDao) {
    if (dao.isDownloadingAnything()) ensureRunning() else restart()
}

/**
 * A heartbeat for as long as a transfer is running. The first emission is immediate so a status change
 * is reflected at once; everything after it exists only so the number creeps while the bytes do.
 */
private fun walkTicks(): Flow<Unit> =
    flow {
        while (true) {
            emit(Unit)
            delay(DownloadRepositoryImpl.STORAGE_WALK_INTERVAL)
        }
    }

/** `availableBytes` is read here, on the IO dispatcher, rather than lazily on the main thread. */
private fun DownloadVolume.toOption(): StorageVolumeOption =
    StorageVolumeOption(
        id = id,
        description = description,
        isRemovable = isRemovable,
        path = directory.absolutePath,
        availableBytes = availableBytes,
    )

internal fun DownloadProgress.toDownloadState(): DownloadState = status.toDownloadState(bytesDownloaded, bytesTotal)

/**
 * `DownloadStatus` (persistence) becomes `DownloadState` (UI) here. They are deliberately separate
 * types: the UI's `Downloading` carries a progress fraction and has no use for `CANCELLED`, which only
 * ever exists between a cancel and the row's deletion.
 */
private fun DownloadStatus.toDownloadState(
    bytesDownloaded: Long,
    bytesTotal: Long,
): DownloadState =
    when (this) {
        DownloadStatus.QUEUED -> DownloadState.Queued
        DownloadStatus.DOWNLOADING ->
            DownloadState.Downloading(
                progress = if (bytesTotal <= 0L) 0f else (bytesDownloaded.toFloat() / bytesTotal).coerceIn(0f, 1f),
            )

        DownloadStatus.PAUSED -> DownloadState.Paused
        DownloadStatus.DOWNLOADED -> DownloadState.Downloaded
        DownloadStatus.ERROR -> DownloadState.Failed
        DownloadStatus.CANCELLED -> DownloadState.NotDownloaded
    }

/**
 * [DownloadDao.demoteRunnable] for rows of any number of servers: one transaction per server, each
 * answering whether it took the live transfer. Every group is demoted — the answers are collected
 * before they are combined, so no server's rows are skipped once an earlier one has answered `true`.
 */
private suspend fun DownloadDao.demoteRunnable(
    rows: List<DownloadRowId>,
    status: DownloadStatus,
    updatedAt: Instant,
): Boolean =
    rows
        .groupBy({ it.serverId }, { it.itemId })
        .map { (serverId, itemIds) -> demoteRunnable(serverId, itemIds, status, updatedAt) }
        .any { it }

private fun DownloadKey.toRowId(): DownloadRowId? {
    val server = serverId.toUuidOrNull() ?: return null
    val item = itemId.toUuidOrNull() ?: return null
    return DownloadRowId(server, item)
}

private fun String.toUuidOrNull(): UUID? = runCatching { UUID.fromString(this) }.getOrNull()
