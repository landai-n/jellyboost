package dev.jellyboost.data

import android.database.sqlite.SQLiteException
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.IoDispatcher
import dev.jellyboost.core.common.map
import dev.jellyboost.core.common.model.CollectionKind
import dev.jellyboost.core.common.model.FilterFacets
import dev.jellyboost.core.common.model.FilterOptions
import dev.jellyboost.core.common.model.ItemQuery
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.model.LibraryView
import dev.jellyboost.core.common.model.SortOrder
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.common.music.Lyrics
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.dao.LibraryViewDao
import dev.jellyboost.core.database.dao.UserDataDao
import dev.jellyboost.core.database.entities.DownloadedItemKey
import dev.jellyboost.core.database.entities.ItemEntity
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.database.entities.LatestDownloadKey
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.identity
import dev.jellyboost.data.cache.ItemEntityMapper
import dev.jellyboost.data.paging.ItemPage
import dev.jellyboost.data.paging.ItemPagingSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [JellyfinRepository] served entirely from Room — no network, ever.
 *
 * Scope is [ItemSource.DOWNLOAD] for every *list*; [getItem] serves any cached row, because cached
 * parents of downloaded items must still open. A missing item is never an error — [getItem] answers
 * with an `available = false` placeholder, so a stale deep-link is not a crash-shaped error screen.
 *
 * Every read is the signed-in identity's: rows of its server only (two servers can hand out the same
 * item id), user data and libraries of its account only. With no identity there is nothing to read,
 * and every call answers empty.
 *
 * [ownedBy] reads another server's rows instead, whoever is signed in: each item's `user_data` is that of
 * the account its download row names (the cached blob where there is none, or no download row), artwork
 * from that server's stored files, and the lists that need an account (libraries, home rows, the grid,
 * search) answer empty.
 */
@Singleton
@Suppress(
    "TooManyFunctions",
)
internal class OfflineJellyfinRepository private constructor(
    private val itemDao: ItemDao,
    private val libraryViewDao: LibraryViewDao,
    private val userDataDao: UserDataDao,
    private val mapper: ItemEntityMapper,
    private val ioDispatcher: CoroutineDispatcher,
    private val readScope: () -> ReadScope?,
) : JellyfinRepository {
    @Inject
    constructor(
        itemDao: ItemDao,
        libraryViewDao: LibraryViewDao,
        userDataDao: UserDataDao,
        mapper: ItemEntityMapper,
        sessionRepository: SessionRepository,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        itemDao = itemDao,
        libraryViewDao = libraryViewDao,
        userDataDao = userDataDao,
        mapper = mapper,
        ioDispatcher = ioDispatcher,
        readScope = {
            sessionRepository.sessionState.value.identity
                ?.let { ReadScope(it.serverId, it.userId) }
        },
    )

    /** [serverId]'s downloaded items as this device holds them; never a request to anyone. */
    fun ownedBy(serverId: UUID): OfflineJellyfinRepository =
        OfflineJellyfinRepository(
            itemDao = itemDao,
            libraryViewDao = libraryViewDao,
            userDataDao = userDataDao,
            mapper = mapper,
            ioDispatcher = ioDispatcher,
            readScope = { ReadScope(serverId, userId = null) },
        )

    override suspend fun getUserViews(): AppResult<List<LibraryView>> =
        onIo {
            val owner = currentAccount() ?: return@onIo emptyList()
            libraryViewDao.getAll(owner.serverId, owner.userId).map(mapper::toDomain)
        }

    override suspend fun getResumeItems(limit: Int): AppResult<List<JellyfinItem>> =
        onIo {
            val owner = currentAccount() ?: return@onIo emptyList()
            itemDao
                .resumeDownloaded(owner.serverId, ItemSource.DOWNLOAD, owner.userId, VIDEO_RESUME_TYPES, limit)
                .withLocalUserData(owner)
                .asHomeCards()
        }

    override suspend fun getNextUp(limit: Int): AppResult<List<JellyfinItem>> =
        onIo {
            val owner = currentAccount() ?: return@onIo emptyList()
            itemDao
                .unwatchedDownloadedEpisodes(
                    serverId = owner.serverId,
                    source = ItemSource.DOWNLOAD,
                    userId = owner.userId,
                    episodeType = ItemType.EPISODE,
                    seriesId = null,
                )
                // Ordered series/season/episode, so each series' first row *is* its next episode.
                .distinctBy { it.seriesId }
                .take(limit)
                .withLocalUserData(owner)
                .asHomeCards()
        }

    /**
     * One card per series or album, matching the online row's `GroupItems=true`: group first,
     * *then* [limit], or a twenty-episode download fills the whole shelf.
     */
    override suspend fun getLatestMedia(
        parentId: String,
        limit: Int,
    ): AppResult<List<JellyfinItem>> =
        onIo {
            val owner = currentAccount() ?: return@onIo emptyList()
            val library = parentId.toUuidOrNull() ?: return@onIo emptyList()
            val types = typesOf(owner, library, LIST_ITEM_TYPES).ifEmpty { return@onIo emptyList() }
            itemDao
                .latestDownloadedKeys(
                    serverId = owner.serverId,
                    source = ItemSource.DOWNLOAD,
                    types = types,
                    episodeType = ItemType.EPISODE,
                    audioType = ItemType.AUDIO,
                )
                // Newest first already, so a group's surviving row is that show's latest download.
                .distinctBy { it.groupId }
                .take(limit)
                .let { groups -> latestCards(owner, groups).asHomeCards() }
        }

    private suspend fun latestCards(
        owner: SessionIdentity,
        groups: List<LatestDownloadKey>,
    ): List<JellyfinItem> {
        if (groups.isEmpty()) return emptyList()
        val ids = (groups.map { it.groupId } + groups.map { it.id }).distinct()
        // Not filtered to downloads: a group collapses into its parent series, the one
        // exception to the downloads-only rule.
        val rows = itemDao.getItems(owner.serverId, ids).associateBy { it.id }
        val userData: Map<UUID, UserDataEntity> =
            userDataDao.getUserDataFor(ids, owner.userId).associateBy { it.itemId }

        return groups.mapNotNull { group ->
            val card = rows[group.groupId]
            if (group.groupId == group.id || card?.type in GROUP_CARD_TYPES) {
                card?.let { mapper.toDomainOrNull(it, userData[it.id]) }
            } else {
                rows[group.id]?.let { child ->
                    mapper.groupCardOrNull(child)
                        ?: mapper.toDomainOrNull(child, userData[child.id])
                }
            }
        }
    }

    /** The parent a grouped row stands for, built from the child's own blob when it is uncached. */
    private fun ItemEntityMapper.groupCardOrNull(child: ItemEntity): JellyfinItem? =
        when (child.type) {
            ItemType.EPISODE -> toSeriesCardOrNull(child)
            ItemType.AUDIO -> toAlbumCardOrNull(child)
            else -> null
        }

    // ---- library grid & search ---------------------------------------------------------

    /**
     * @param onTotalCount never called: the count Room could report is what is on the device,
     *   not the library size the header labels (see [ItemPage]).
     */
    override fun getItemsPaged(
        query: ItemQuery,
        onTotalCount: (Int) -> Unit,
    ): Flow<PagingData<JellyfinItem>> =
        Pager(
            config =
                PagingConfig(
                    pageSize = ItemQuery.DEFAULT_PAGE_SIZE,
                    initialLoadSize = ItemQuery.DEFAULT_PAGE_SIZE,
                    enablePlaceholders = false,
                ),
            pagingSourceFactory = {
                ItemPagingSource(pageSize = ItemQuery.DEFAULT_PAGE_SIZE) { startIndex, limit, _ ->
                    getItems(query.copy(startIndex = startIndex, limit = limit))
                        .map { ItemPage(items = it) }
                }
            },
        ).flow

    override suspend fun getItems(query: ItemQuery): AppResult<List<JellyfinItem>> =
        onIo {
            val owner = currentAccount() ?: return@onIo emptyList()
            // An id list comes only from a server answer (Recommended for you), which offline cannot have.
            if (query.ids.isNotEmpty()) return@onIo emptyList()
            val requested = query.itemTypes.ifEmpty { LIST_ITEM_TYPES }
            val term = query.searchTerm?.trim()
            val rows =
                if (!term.isNullOrEmpty()) {
                    // Deliberately library-wide and unfiltered: no surface sets both a search
                    // term and filters, and offline the item you downloaded matters more than
                    // which grid you were in.
                    itemDao.searchDownloaded(owner.serverId, ItemSource.DOWNLOAD, requested, term, query.limit)
                } else {
                    gridPage(owner, query, requested)
                }
            rows.withLocalUserData(owner)
        }

    /**
     * Filter, *then* page — never a SQL `LIMIT` over the unfiltered set, because a short page is
     * how [ItemPagingSource] recognises the end of the library and the grid would stop early.
     * The filter cannot move into SQL: `genres` is a newline-joined column. `sortBy` degrades to
     * `sortName` offline (known limitation).
     */
    private suspend fun gridPage(
        owner: SessionIdentity,
        query: ItemQuery,
        requested: List<ItemType>,
    ): List<ItemEntity> {
        val types = typesOf(owner, query.parentId?.toUuidOrNull(), requested).ifEmpty { return emptyList() }
        val page =
            itemDao
                .downloadedListKeys(
                    serverId = owner.serverId,
                    source = ItemSource.DOWNLOAD,
                    types = types,
                    userId = owner.userId,
                    descending = query.sortOrder == SortOrder.DESCENDING,
                ).filter { it.matches(query.filters) }
                .drop(query.startIndex)
                .take(query.limit)

        if (page.isEmpty()) return emptyList()

        // `getItems` answers unordered; the statement's sort is re-imposed from the key list.
        val rows = itemDao.getItems(owner.serverId, page.map { it.id }).associateBy { it.id }
        return page.mapNotNull { rows[it.id] }
    }

    /**
     * A projection, not whole rows: facets are distinct values over the whole offline library so
     * the query has no `LIMIT`, and full rows would deserialise every `dto` blob per sheet open.
     */
    override suspend fun getFilterFacets(
        parentId: String?,
        itemTypes: List<ItemType>,
    ): AppResult<FilterFacets> =
        onIo {
            val owner = currentAccount() ?: return@onIo FilterFacets()
            val types =
                typesOf(owner, parentId?.toUuidOrNull(), itemTypes.ifEmpty { LIST_ITEM_TYPES })
                    .ifEmpty { return@onIo FilterFacets() }
            val rows = itemDao.facetKeysBySource(owner.serverId, ItemSource.DOWNLOAD, types)
            FilterFacets(
                genres = rows.flatMap { it.genres }.distinct().sorted(),
                years = rows.mapNotNull { it.productionYear }.distinct().sortedDescending(),
                officialRatings = rows.mapNotNull { it.officialRating }.distinct().sorted(),
            )
        }

    // ---- item detail -------------------------------------------------------------------

    override suspend fun getItem(id: String): AppResult<JellyfinItem> =
        onIo {
            val owner = readScope() ?: return@onIo unavailable(id)
            val uuid = id.toUuidOrNull() ?: return@onIo unavailable(id)
            val entity = itemDao.getItem(owner.serverId, uuid) ?: return@onIo unavailable(id)
            val userData =
                when (val userId = owner.userId) {
                    null -> userDataDao.getDownloadOwnersUserData(owner.serverId, listOf(uuid)).firstOrNull()
                    else -> userDataDao.getUserData(uuid, userId)
                }
            mapper.toDomainOrNull(entity, userData, mapper.artworkOf(owner.serverId)) ?: unavailable(id)
        }

    override suspend fun getSeasons(seriesId: String): AppResult<List<JellyfinItem>> =
        onIo {
            val owner = readScope() ?: return@onIo emptyList()
            val series = seriesId.toUuidOrNull() ?: return@onIo emptyList()
            itemDao
                .seasonsOfSeries(owner.serverId, ItemSource.DOWNLOAD, series, ItemType.SEASON)
                .withLocalUserData(owner)
        }

    override suspend fun getEpisodes(
        seriesId: String,
        seasonId: String,
    ): AppResult<List<JellyfinItem>> =
        onIo {
            val owner = readScope() ?: return@onIo emptyList()
            val season = seasonId.toUuidOrNull() ?: return@onIo emptyList()
            itemDao
                .episodesOfSeason(owner.serverId, ItemSource.DOWNLOAD, season, ItemType.EPISODE)
                .withLocalUserData(owner)
        }

    override suspend fun getSeriesEpisodes(seriesId: String): AppResult<List<JellyfinItem>> =
        onIo {
            val owner = readScope() ?: return@onIo emptyList()
            val series = seriesId.toUuidOrNull() ?: return@onIo emptyList()
            itemDao
                .episodesOfSeries(owner.serverId, ItemSource.DOWNLOAD, series, ItemType.EPISODE)
                .withLocalUserData(owner)
        }

    override suspend fun getNextUpForSeries(seriesId: String): AppResult<JellyfinItem?> =
        onIo {
            val owner = readScope() ?: return@onIo null
            val series = seriesId.toUuidOrNull() ?: return@onIo null
            val userId = owner.userId
            if (userId == null) {
                // The first episode its download's owner, or failing that its cached blob, calls unplayed.
                return@onIo itemDao
                    .episodesOfSeries(owner.serverId, ItemSource.DOWNLOAD, series, ItemType.EPISODE)
                    .withLocalUserData(owner)
                    .firstOrNull { !it.userData.played }
            }
            itemDao
                .unwatchedDownloadedEpisodes(
                    serverId = owner.serverId,
                    source = ItemSource.DOWNLOAD,
                    userId = userId,
                    episodeType = ItemType.EPISODE,
                    seriesId = series,
                ).firstOrNull()
                ?.let { mapper.toDomainOrNull(it, userDataDao.getUserData(it.id, userId)) }
        }

    /** Deliberately empty: a server recommendation over the whole library has no local stand-in. */
    override suspend fun getSimilarItems(
        id: String,
        limit: Int,
    ): AppResult<List<JellyfinItem>> = AppResult.Success(emptyList())

    // ---- music -----------------------------------------------------------------------------

    override suspend fun getAlbumTracks(albumId: String): AppResult<List<JellyfinItem>> =
        onIo {
            val owner = readScope() ?: return@onIo emptyList()
            val album = albumId.toUuidOrNull() ?: return@onIo emptyList()
            itemDao
                .tracksOfAlbum(owner.serverId, ItemSource.DOWNLOAD, album, ItemType.AUDIO)
                .withLocalUserData(owner)
        }

    override suspend fun getArtistAlbums(artistId: String): AppResult<List<JellyfinItem>> =
        onIo {
            val owner = readScope() ?: return@onIo emptyList()
            val artist = artistId.toUuidOrNull() ?: return@onIo emptyList()
            itemDao
                .albumsOfArtist(owner.serverId, ItemSource.DOWNLOAD, artist, ItemType.MUSIC_ALBUM, ItemType.AUDIO)
                .withLocalUserData(owner)
        }

    /**
     * A local approximation, not the server's ranking. `UserDataMapper` does not persist
     * [UserData.playCount], so a track with local user-data ranks at `0` — below one never touched.
     * Every track of the artist's own albums, plus the tracks crediting them on anyone else's.
     */
    override suspend fun getArtistTopTracks(
        artistId: String,
        limit: Int,
    ): AppResult<List<JellyfinItem>> =
        onIo {
            val owner = readScope() ?: return@onIo emptyList()
            val artist = artistId.toUuidOrNull() ?: return@onIo emptyList()
            val credit = artist.toString()
            val albums =
                itemDao.albumsOfArtist(
                    owner.serverId,
                    ItemSource.DOWNLOAD,
                    artist,
                    ItemType.MUSIC_ALBUM,
                    ItemType.AUDIO,
                )
            val tracks =
                albums.flatMap { album ->
                    val ofAlbum =
                        itemDao.tracksOfAlbum(owner.serverId, ItemSource.DOWNLOAD, album.id, ItemType.AUDIO)
                    if (album.albumArtistId == artist) {
                        ofAlbum
                    } else {
                        ofAlbum.filter { it.albumArtistId == artist || credit in it.artistIds }
                    }
                }
            tracks
                .withLocalUserData(owner)
                .sortedByDescending { it.userData.playCount }
                .take(limit)
        }

    /** Deliberately empty: Room has no playlist-membership relation ("offline playlist membership"). */
    override suspend fun getPlaylistItems(playlistId: String): AppResult<List<JellyfinItem>> =
        AppResult.Success(emptyList())

    // ---- Continue Listening ---------------------------------------------------------------

    override suspend fun getResumeAudioItems(limit: Int): AppResult<List<JellyfinItem>> =
        onIo {
            val owner = currentAccount() ?: return@onIo emptyList()
            itemDao
                .resumeDownloadedAudio(owner.serverId, ItemSource.DOWNLOAD, owner.userId, ItemType.AUDIO, limit)
                .withLocalUserData(owner)
                .asHomeCards()
        }

    // ---- Instant Mix & lyrics ---------------------------------------------------------------

    /**
     * Always refuses: a server recommendation has no offline analog. [AppError.Network] rather
     * than a new case — the same answer `PlaybackSourceResolver` gives for an undownloaded track.
     */
    override suspend fun getInstantMix(
        itemId: String,
        limit: Int,
    ): AppResult<List<JellyfinItem>> = AppResult.Failure(AppError.Network())

    /** Lyrics are not cached offline ("offline lyrics" is a deferred item). */
    override suspend fun getLyrics(itemId: String): AppResult<Lyrics> = AppResult.Failure(AppError.Network())

    // ---- helpers -------------------------------------------------------------------------

    /** Offline, `user_data` outranks the cached blob: a position written offline exists nowhere else. */
    private suspend fun List<ItemEntity>.withLocalUserData(owner: SessionIdentity): List<JellyfinItem> =
        withLocalUserData(ReadScope(owner.serverId, owner.userId))

    private suspend fun List<ItemEntity>.withLocalUserData(owner: ReadScope): List<JellyfinItem> {
        if (isEmpty()) return emptyList()
        val ids = map { row -> row.id }
        val userData: Map<UUID, UserDataEntity> =
            when (val userId = owner.userId) {
                null -> userDataDao.getDownloadOwnersUserData(owner.serverId, ids)
                else -> userDataDao.getUserDataFor(ids, userId)
            }.associateBy { it.itemId }
        return mapper.toDomain(this, userData, mapper.artworkOf(owner.serverId))
    }

    /**
     * Attributes an offline row to a library by *type*, because parent-id filtering cannot work:
     * a downloaded row's `parentId` is its containing folder, or `NULL`, never the library-view
     * id the grid asks about. A v1 simplification — two movie libraries would share downloads.
     * An unknown library id narrows nothing rather than emptying the grid; a *known* kind with
     * no downloadable type answers empty, and each caller then skips its query rather than pass
     * an empty `IN` list to SQLite.
     */
    private suspend fun typesOf(
        owner: SessionIdentity,
        libraryId: UUID?,
        requested: List<ItemType>,
    ): List<ItemType> {
        val id = libraryId ?: return requested
        val kind =
            libraryViewDao
                .getAll(owner.serverId, owner.userId)
                .firstOrNull { it.id == id }
                ?.let { view -> CollectionKind.entries.firstOrNull { it.name == view.collectionType } }

        val allowed =
            when (kind) {
                CollectionKind.MOVIES -> MOVIE_LIBRARY_TYPES
                CollectionKind.TVSHOWS -> TV_LIBRARY_TYPES
                CollectionKind.MUSIC -> MUSIC_LIBRARY_TYPES
                // Live TV, photos: nothing downloadable can be attributed to one, and falling
                // through to [requested] would fill it with every film on the device.
                CollectionKind.OTHER -> emptyList()
                // An id no cached view claims narrows nothing.
                null -> requested
            }
        if (allowed.isEmpty()) return emptyList()
        return requested.filter { it in allowed }.ifEmpty { allowed }
    }

    /** The scope of the reads that need an account; `null` for [ownedBy], which has none. */
    private fun currentAccount(): SessionIdentity? =
        readScope()?.let { scope -> scope.userId?.let { SessionIdentity(scope.serverId, it) } }

    private suspend fun <T> onIo(block: suspend () -> T): AppResult<T> =
        withContext(ioDispatcher) {
            try {
                AppResult.Success(block())
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: SQLiteException) {
                Timber.e(error, "Offline read failed")
                AppResult.Failure(AppError.Storage(error))
            }
        }

    private companion object {
        val LIST_ITEM_TYPES = listOf(ItemType.MOVIE, ItemType.SERIES, ItemType.EPISODE)

        /**
         * The downloadable kinds `getResumeItems` may answer with — the offline counterpart of
         * the online row's `mediaTypes = [VIDEO]`. A track is [ItemType.AUDIO] and belongs to
         * `getResumeAudioItems` alone.
         */
        val VIDEO_RESUME_TYPES = listOf(ItemType.MOVIE, ItemType.EPISODE)

        /** A grouped row's parent is only usable as a card when the cached row really is one. */
        val GROUP_CARD_TYPES = setOf(ItemType.SERIES, ItemType.MUSIC_ALBUM)

        val MOVIE_LIBRARY_TYPES = listOf(ItemType.MOVIE)

        /** Episodes are here because Latest lists them; the grid asks only for series. */
        val TV_LIBRARY_TYPES = listOf(ItemType.SERIES, ItemType.EPISODE)

        /**
         * Tracks are here because Latest groups them into albums. Artists earn their place by
         * being unreachable: nothing downloads *as* an artist, so the tab that asks for them
         * must answer empty rather than be widened into albums by the fallback below.
         */
        val MUSIC_LIBRARY_TYPES = listOf(ItemType.MUSIC_ALBUM, ItemType.AUDIO, ItemType.MUSIC_ARTIST)
    }
}

@Singleton
internal class OfflineLocalCopies
    @Inject
    constructor(
        private val offline: OfflineJellyfinRepository,
    ) : JellyfinRepository.LocalCopies {
        /** An id that names no server reads nothing rather than the signed-in server's rows. */
        override fun of(serverId: String): JellyfinRepository = offline.ownedBy(serverId.toUuidOrNull() ?: NO_SERVER)

        private companion object {
            val NO_SERVER = UUID(0L, 0L)
        }
    }

/**
 * Whose rows a read sees: one server's, and one account's user data when [userId] is set; with none, each
 * item's download owner's.
 */
internal data class ReadScope(
    val serverId: UUID,
    val userId: UUID?,
)

/**
 * A download's cached blob is the *full* item, but online cards are fetched without `OVERVIEW`, so
 * the *Continue watching* hero grew a paragraph offline. Dropping it here keeps cached and fetched
 * cards indistinguishable downstream. `getItem` is untouched — detail is where the overview belongs.
 */
private fun List<JellyfinItem>.asHomeCards(): List<JellyfinItem> =
    map { if (it.overview == null) it else it.copy(overview = null) }

private fun unavailable(id: String): JellyfinItem =
    JellyfinItem(id = id, name = "", type = ItemType.UNKNOWN, available = false)

/** OR within a facet, AND across facets — the server's and jellyfin-web's reading of a filter. */
private fun DownloadedItemKey.matches(filters: FilterOptions): Boolean =
    (filters.genres.isEmpty() || genres.any { it in filters.genres }) &&
        (filters.years.isEmpty() || productionYear in filters.years) &&
        (filters.officialRatings.isEmpty() || officialRating in filters.officialRatings) &&
        (filters.isPlayed == null || played == filters.isPlayed) &&
        (filters.isFavorite == null || isFavorite == filters.isFavorite)

private fun String.toUuidOrNull(): UUID? = runCatching { UUID.fromString(this) }.getOrNull()
