package dev.jellyboost.data.cache

import dev.jellyboost.core.database.TransactionRunner
import dev.jellyboost.core.database.dao.ItemDao
import dev.jellyboost.core.database.entities.ItemEntity
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.data.mapper.FakeImageUrlFactory
import dev.jellyboost.data.mapper.ItemMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.NameGuidPair
import org.jellyfin.sdk.model.api.UserItemDataDto
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Rows run real DTOs through the real [ItemEntityMapper] rather than hand-writing `ItemEntity`
 * literals: the blob is what the offline path reads back, so a faked one would test nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LongParameterList")
internal object CacheFixtures {
    val NOW: Instant = Instant.parse("2026-07-28T10:00:00Z")
    val USER_ID: UUID = UUID.fromString("99999999-9999-9999-9999-999999999999")

    /** The identity every single-server test runs as: [USER_ID] on [SERVER_A]. */
    val SERVER_A: UUID = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd")
    val USER_A: UUID = USER_ID
    val IDENTITY_A = SessionIdentity(serverId = SERVER_A, userId = USER_A)

    /** A second server that hands out the same item ids — the case the scoping exists for. */
    val SERVER_B: UUID = UUID.fromString("eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee")
    val USER_B: UUID = UUID.fromString("88888888-8888-8888-8888-888888888888")
    val IDENTITY_B = SessionIdentity(serverId = SERVER_B, userId = USER_B)
    val MOVIES_LIBRARY: UUID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    val SHOWS_LIBRARY: UUID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
    val MUSIC_LIBRARY: UUID = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")

    val mapper = ItemEntityMapper(ItemMapper(FakeImageUrlFactory()), FakeImageUrlFactory())

    /** For every test *not* about atomicity; `BrowseCacheWriterTest` has a recording one. */
    val directTransactionRunner =
        object : TransactionRunner {
            override suspend fun <T> inTransaction(block: suspend () -> T): T = block()
        }

    /**
     * Real rather than mocked: `onWriteThrough` is an atomic increment for all but every
     * `WRITES_BETWEEN_SWEEPS`th call, so a handful of writes never touches [itemDao].
     */
    fun maintenance(
        scope: CoroutineScope,
        itemDao: ItemDao,
        clock: Clock,
    ) = BrowseCacheMaintenance(
        itemDao = itemDao,
        clock = clock,
        scope = scope,
        ioDispatcher = UnconfinedTestDispatcher(),
    )

    fun uuid(seed: Int): UUID = UUID.fromString("00000000-0000-0000-0000-%012d".format(seed))

    fun movieDto(
        id: UUID,
        name: String,
        parentId: UUID? = MOVIES_LIBRARY,
        sortName: String? = null,
        productionYear: Int? = 2016,
        genres: List<String> = listOf("Science Fiction"),
        officialRating: String? = "PG-13",
    ): BaseItemDto =
        BaseItemDto(
            id = id,
            type = BaseItemKind.MOVIE,
            name = name,
            sortName = sortName,
            parentId = parentId,
            productionYear = productionYear,
            genres = genres,
            officialRating = officialRating,
            runTimeTicks = 60_000_000_000L,
        )

    fun episodeDto(
        id: UUID,
        name: String,
        seriesId: UUID,
        seriesName: String,
        seasonId: UUID,
        seasonNumber: Int,
        episodeNumber: Int,
        seriesPrimaryImageTag: String? = null,
    ): BaseItemDto =
        BaseItemDto(
            id = id,
            type = BaseItemKind.EPISODE,
            name = name,
            seriesId = seriesId,
            seriesName = seriesName,
            seasonId = seasonId,
            parentId = seasonId,
            parentIndexNumber = seasonNumber,
            indexNumber = episodeNumber,
            runTimeTicks = 24_000_000_000L,
            seriesPrimaryImageTag = seriesPrimaryImageTag,
        )

    fun seriesDto(
        id: UUID,
        name: String,
        parentId: UUID = SHOWS_LIBRARY,
        primaryImageTag: String? = null,
    ): BaseItemDto =
        BaseItemDto(
            id = id,
            type = BaseItemKind.SERIES,
            name = name,
            parentId = parentId,
            imageTags = primaryImageTag?.let { mapOf(ImageType.PRIMARY to it) },
        )

    fun seasonDto(
        id: UUID,
        name: String,
        seriesId: UUID,
        seasonNumber: Int,
    ): BaseItemDto =
        BaseItemDto(
            id = id,
            type = BaseItemKind.SEASON,
            name = name,
            seriesId = seriesId,
            parentId = seriesId,
            indexNumber = seasonNumber,
        )

    // ---- music fixtures ---------------------------------------------------------------------

    fun audioDto(
        id: UUID,
        name: String,
        albumId: UUID? = null,
        albumArtistId: UUID? = null,
        discNumber: Int? = null,
        trackNumber: Int? = null,
        parentId: UUID? = albumId,
        /** Cached on the DTO's own `userData`, the way a server response actually carries it. */
        playCount: Int = 0,
        /** The album's own name and artwork, which a track carries so a card can be built without it. */
        album: String? = null,
        albumPrimaryImageTag: String? = null,
    ): BaseItemDto =
        BaseItemDto(
            id = id,
            type = BaseItemKind.AUDIO,
            name = name,
            albumId = albumId,
            album = album,
            albumPrimaryImageTag = albumPrimaryImageTag,
            albumArtists = albumArtistId?.let { listOf(NameGuidPair(id = it, name = "Artist")) },
            parentIndexNumber = discNumber,
            indexNumber = trackNumber,
            parentId = parentId,
            runTimeTicks = 200_000_000L,
            // `UserItemDataDto`'s constructor has no defaults, unlike `BaseItemDto`'s.
            userData =
                if (playCount > 0) {
                    UserItemDataDto(
                        rating = null,
                        playedPercentage = null,
                        unplayedItemCount = null,
                        playbackPositionTicks = 0L,
                        playCount = playCount,
                        isFavorite = false,
                        likes = null,
                        lastPlayedDate = null,
                        played = false,
                        key = id.toString(),
                        itemId = id,
                    )
                } else {
                    null
                },
        )

    fun albumDto(
        id: UUID,
        name: String,
        albumArtistId: UUID? = null,
        productionYear: Int? = null,
    ): BaseItemDto =
        BaseItemDto(
            id = id,
            type = BaseItemKind.MUSIC_ALBUM,
            name = name,
            albumArtists = albumArtistId?.let { listOf(NameGuidPair(id = it, name = "Artist")) },
            productionYear = productionYear,
        )

    fun artistDto(
        id: UUID,
        name: String,
    ): BaseItemDto = BaseItemDto(id = id, type = BaseItemKind.MUSIC_ARTIST, name = name)

    fun entity(
        dto: BaseItemDto,
        source: ItemSource = ItemSource.DOWNLOAD,
        cachedAt: Instant = NOW,
        serverId: UUID = SERVER_A,
    ): ItemEntity = mapper.toEntity(dto, serverId, source, cachedAt)

    fun userData(
        itemId: UUID,
        played: Boolean = false,
        positionTicks: Long = 0L,
        lastPlayedDate: Instant? = null,
        isFavorite: Boolean = false,
        owner: SessionIdentity = IDENTITY_A,
    ): UserDataEntity =
        UserDataEntity(
            itemId = itemId,
            userId = owner.userId,
            serverId = owner.serverId,
            played = played,
            isFavorite = isFavorite,
            playbackPositionTicks = positionTicks,
            lastPlayedDate = lastPlayedDate,
            updatedAt = NOW,
        )
}

/**
 * Runs the block and records enough for a test to assert *that* the work happened inside one
 * transaction — the property no amount of mocked DAO calls can otherwise see.
 */
internal class RecordingTransactionRunner : TransactionRunner {
    var depth: Int = 0
        private set

    var opened: Int = 0
        private set

    /** Room's rollback path. */
    var rolledBack: Int = 0
        private set

    override suspend fun <T> inTransaction(block: suspend () -> T): T {
        opened++
        depth++
        var committed = false
        try {
            val result = block()
            committed = true
            return result
        } finally {
            depth--
            if (!committed) rolledBack++
        }
    }
}
