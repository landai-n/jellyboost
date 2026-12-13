package dev.jellyboost.data.cache

import dev.jellyboost.core.common.model.CollectionKind
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.model.LibraryView
import dev.jellyboost.core.database.entities.ItemEntity
import dev.jellyboost.core.database.entities.ItemSource
import dev.jellyboost.core.database.entities.LibraryViewEntity
import dev.jellyboost.core.database.entities.UserDataEntity
import dev.jellyboost.core.network.toSdkInstant
import dev.jellyboost.data.mapper.ArtworkRequestWidths
import dev.jellyboost.data.mapper.ImageKind
import dev.jellyboost.data.mapper.ImageUrlFactory
import dev.jellyboost.data.mapper.ItemMapper
import dev.jellyboost.data.mapper.toItemType
import dev.jellyboost.data.userdata.toDomain
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.ImageType
import timber.log.Timber
import java.io.File
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Two rules shape this class:
 *
 * 1. **The blob is the source of truth for reading** — deserialised and run through the same
 *    [ItemMapper] the online path uses, so a cached item and a fetched one are indistinguishable.
 * 2. **The columns are for querying only.** Nothing reconstructs an item from them.
 *
 * An undecodable blob is treated as absent rather than crashing the caller — see [toDomainOrNull].
 */
@Singleton
class ItemEntityMapper
    @Inject
    internal constructor(
        private val itemMapper: ItemMapper,
        private val imageUrls: ImageUrlFactory,
        private val widths: ArtworkRequestWidths = ArtworkRequestWidths.Default,
        private val origin: ArtworkOrigin = ArtworkOrigin.SignedInEverywhere,
    ) {
        /**
         * What another server's rows draw: references to the artwork its downloads stored on this device,
         * and nothing where none is stored — never a URL of the signed-in server, which may hand out the
         * same id for a different item. `null` for the signed-in server, whose rows draw its URLs.
         */
        suspend fun artworkOf(serverId: UUID): Artwork? =
            if (origin.isSignedIn(serverId)) {
                null
            } else {
                Artwork(serverId, StoredArtworkUrls(serverId, StoredArtworkIndex(origin.storedFiles(serverId))))
            }

        /**
         * The first stored file still on disk among those a [Artwork] reference names, the item's own
         * first, read again at load time so a refreshed, deleted or unmounted file is never served.
         * `null` for anything that is not such a reference.
         */
        suspend fun storedArtworkFile(reference: String): File? {
            val (serverId, image) = StoredArtworkReference.parse(reference) ?: return null
            return StoredArtworkIndex(origin.storedFiles(serverId))
                .candidatesFor(image)
                .firstNotNullOfOrNull { file -> File(file.path).takeIf { it.isFile } }
        }

        /** The images of a row with no [Artwork] of its server: the signed-in server's URLs, or none at all. */
        private fun defaultUrls(serverId: UUID): ImageUrlFactory =
            if (origin.isSignedIn(serverId)) imageUrls else NoImageUrls

        private fun urlsFor(
            serverId: UUID,
            artwork: Artwork?,
        ): ImageUrlFactory = artwork?.takeIf { it.serverId == serverId }?.urls ?: defaultUrls(serverId)

        private fun mapperFor(
            serverId: UUID,
            artwork: Artwork?,
        ): ItemMapper {
            val urls = urlsFor(serverId, artwork)
            return if (urls === imageUrls) itemMapper else ItemMapper(urls, widths)
        }

        /**
         * @param serverId the server [dto] was fetched from: item ids are only unique per server.
         * @param source browse-cache callers must go through [BrowseCacheWriter], which enforces
         *   that a download is never demoted.
         * @param cachedAt also the "recently downloaded" ordering key, and the write time this row is
         *   stamped `revisedAt` with. The two writers that preserve a previous `cachedAt` do so with a
         *   `copy` that leaves `revisedAt` alone, which is how every upsert path ends up recording when
         *   the blob was actually replaced — the one thing a metadata memo can trust.
         */
        fun toEntity(
            dto: BaseItemDto,
            serverId: UUID,
            source: ItemSource,
            cachedAt: Instant,
        ): ItemEntity =
            ItemEntity(
                id = dto.id,
                serverId = serverId,
                name = dto.name.orEmpty(),
                // Fall back to the display name: some servers send no explicit sort name.
                sortName = dto.sortName?.takeIf { it.isNotBlank() } ?: dto.name.orEmpty(),
                type = dto.type.toItemType(),
                source = source,
                cachedAt = cachedAt,
                revisedAt = cachedAt,
                productionYear = dto.productionYear,
                premiereDate = dto.premiereDate?.toSdkInstant(),
                communityRating = dto.communityRating,
                officialRating = dto.officialRating,
                runTimeTicks = dto.runTimeTicks,
                indexNumber = dto.indexNumber,
                parentIndexNumber = dto.parentIndexNumber,
                parentId = dto.parentId,
                seriesId = dto.seriesId,
                seriesName = dto.seriesName,
                seasonId = dto.seasonId,
                genres = dto.genres.orEmpty(),
                primaryImageTag = dto.imageTags?.get(ImageType.PRIMARY),
                backdropImageTag = dto.backdropImageTags?.firstOrNull(),
                thumbImageTag = dto.imageTags?.get(ImageType.THUMB),
                logoImageTag = dto.imageTags?.get(ImageType.LOGO),
                primaryImageAspectRatio = dto.primaryImageAspectRatio,
                albumId = dto.albumId,
                albumArtistId = dto.albumArtists?.firstOrNull()?.id,
                artistIds = creditedArtistIds(dto).map(UUID::toString),
                dto = json.encodeToString(BaseItemDto.serializer(), dto),
            )

        /**
         * @param userData offline this is *authoritative* over the blob, which carries only what the
         *   server said when the item was cached.
         */
        fun toDomainOrNull(
            entity: ItemEntity,
            userData: UserDataEntity? = null,
            artwork: Artwork? = null,
        ): JellyfinItem? {
            val dto = toDtoOrNull(entity) ?: return null
            val item = mapperFor(entity.serverId, artwork).toDomain(dto)
            return if (userData == null) item else item.copy(userData = userData.toDomain())
        }

        /**
         * Almost everything wants [toDomainOrNull]: `BaseItemDto` does not cross a repository
         * boundary. The download pipeline is the one exception — its file plan needs `mediaSources`,
         * `mediaStreams` and `trickplay`, which `JellyfinItem` deliberately omits.
         */
        fun toDtoOrNull(entity: ItemEntity): BaseItemDto? =
            try {
                decodeBlob(entity.dto)
            } catch (
                @Suppress("TooGenericExceptionCaught") error: Exception,
            ) {
                Timber.w(error, "Unreadable cached item %s; treating it as not cached", entity.id)
                null
            }

        /**
         * A blob written before SDK 1.9 has no `IsOriginal` on its media streams, a field 1.9 requires,
         * so it fails the strict decode; [withLegacyStreamDefaults] adds the server's own default and
         * the decode is retried once. Without it every download cached under the old SDK would read as
         * not cached and vanish offline.
         */
        private fun decodeBlob(blob: String): BaseItemDto =
            try {
                json.decodeFromString(BaseItemDto.serializer(), blob)
            } catch (strict: SerializationException) {
                val upgraded =
                    try {
                        withLegacyStreamDefaults(json.parseToJsonElement(blob))
                    } catch (notJson: SerializationException) {
                        notJson.addSuppressed(strict)
                        throw notJson
                    }
                json.decodeFromJsonElement(BaseItemDto.serializer(), upgraded)
            }

        /**
         * Fallback for the offline *Latest* grouping when a series' own cached row is missing (the
         * pipeline's parent fetch is best effort). Artwork comes from the episode's
         * `seriesPrimaryImageTag`/`seriesThumbImageTag` — the *series'* images, not an episode still.
         */
        @Suppress(
            "ReturnCount",
        )
        fun toSeriesCardOrNull(
            entity: ItemEntity,
            artwork: Artwork? = null,
        ): JellyfinItem? {
            val dto = toDtoOrNull(entity) ?: return null
            val urls = urlsFor(entity.serverId, artwork)
            val seriesId = dto.seriesId ?: return null
            val name = dto.seriesName?.takeIf { it.isNotBlank() } ?: return null
            return JellyfinItem(
                id = seriesId.toString(),
                name = name,
                type = ItemType.SERIES,
                primaryImageUrl =
                    urls.imageUrl(
                        seriesId,
                        ImageKind.PRIMARY,
                        dto.seriesPrimaryImageTag,
                        widths.poster,
                    ),
                thumbImageUrl =
                    urls.imageUrl(
                        seriesId,
                        ImageKind.THUMB,
                        dto.seriesThumbImageTag,
                        widths.thumb,
                    ),
            )
        }

        /**
         * The album counterpart of [toSeriesCardOrNull]: artwork is the *album's* primary image, not
         * the track's, so a shelf of albums does not turn into a shelf of identical thumbnails.
         */
        @Suppress(
            "ReturnCount",
        )
        fun toAlbumCardOrNull(
            entity: ItemEntity,
            artwork: Artwork? = null,
        ): JellyfinItem? {
            val dto = toDtoOrNull(entity) ?: return null
            val urls = urlsFor(entity.serverId, artwork)
            val albumId = dto.albumId ?: return null
            val name = dto.album?.takeIf { it.isNotBlank() } ?: return null
            return JellyfinItem(
                id = albumId.toString(),
                name = name,
                type = ItemType.MUSIC_ALBUM,
                primaryImageUrl =
                    urls.imageUrl(
                        albumId,
                        ImageKind.PRIMARY,
                        dto.albumPrimaryImageTag,
                        widths.poster,
                    ),
            )
        }

        /** Maps a whole page, dropping rows whose blob is unreadable. */
        fun toDomain(
            entities: List<ItemEntity>,
            userData: Map<UUID, UserDataEntity> = emptyMap(),
            artwork: Artwork? = null,
        ): List<JellyfinItem> = entities.mapNotNull { toDomainOrNull(it, userData[it.id], artwork) }

        // ---- library views --------------------------------------------------------------------

        /**
         * `null` for an unsupported library kind — the same filter the online path applies.
         *
         * @param serverId with [userId], the account whose `getUserViews` answered [dto]: which
         *   libraries exist is a per-account answer.
         */
        fun toEntity(
            dto: BaseItemDto,
            serverId: UUID,
            userId: UUID,
            sortIndex: Int,
            cachedAt: Instant,
        ): LibraryViewEntity? {
            val view = itemMapper.toLibraryView(dto) ?: return null
            return LibraryViewEntity(
                id = dto.id,
                serverId = serverId,
                userId = userId,
                name = view.name,
                collectionType = view.collectionType.name,
                sortIndex = sortIndex,
                cachedAt = cachedAt,
                primaryImageTag = dto.imageTags?.get(ImageType.PRIMARY),
                thumbImageTag = dto.imageTags?.get(ImageType.THUMB),
            )
        }

        /**
         * Image URLs are re-derived from the stored tags, never stored whole: the base URL changes
         * whenever the reachability probe rotates to another server address.
         *
         * [LibraryView.itemCount] stays `null` — the offline cache holds downloads, not the library,
         * so it could not answer honestly. Tiles hide the line instead.
         */
        fun toDomain(entity: LibraryViewEntity): LibraryView {
            val urls = defaultUrls(entity.serverId)
            return LibraryView(
                id = entity.id.toString(),
                name = entity.name,
                collectionType =
                    CollectionKind.entries.firstOrNull { it.name == entity.collectionType }
                        ?: CollectionKind.OTHER,
                primaryImageUrl =
                    urls.imageUrl(
                        entity.id,
                        ImageKind.PRIMARY,
                        entity.primaryImageTag,
                        widths.poster,
                    ),
                thumbImageUrl =
                    urls.imageUrl(
                        entity.id,
                        ImageKind.THUMB,
                        entity.thumbImageTag,
                        widths.thumb,
                    ),
            )
        }

        /** What one server's rows draw; built by [artworkOf], applied only to that server's rows. */
        class Artwork internal constructor(
            internal val serverId: UUID,
            internal val urls: ImageUrlFactory,
        )

        companion object {
            /** Whether [url] is a stored-artwork reference rather than a server URL. */
            fun isStoredArtworkReference(url: String): Boolean = StoredArtworkReference.isReference(url)

            /**
             * `ignoreUnknownKeys` lets a blob from an older build survive an SDK field rename;
             * `encodeDefaults = false` keeps it to what the server sent (`BaseItemDto` has 100+).
             */
            private val json =
                Json {
                    ignoreUnknownKeys = true
                    encodeDefaults = false
                }

            /**
             * What [ItemEntity.artistIds] holds, and the artist parents a download caches: album artists
             * first, then the item's own artists, each once. An album's `artistItems` is the union of its
             * tracks' artists — featured credits included — so it can name an artist its album artists
             * do not.
             */
            fun creditedArtistIds(dto: BaseItemDto): List<UUID> =
                (dto.albumArtists.orEmpty() + dto.artistItems.orEmpty()).map { it.id }.distinct()

            /** `MediaStreams` sits on the item and on each of its `MediaSources`; both get the default. */
            private const val MEDIA_STREAMS = "MediaStreams"
            private const val IS_ORIGINAL = "IsOriginal"

            /**
             * Every stream object under a `MediaStreams` array that lacks `IsOriginal` gets `false`,
             * the value Jellyfin itself defaults it to; everything else is left as it was.
             */
            private fun withLegacyStreamDefaults(element: JsonElement): JsonElement =
                when (element) {
                    is JsonObject ->
                        JsonObject(
                            element.mapValues { (key, value) ->
                                if (key == MEDIA_STREAMS && value is JsonArray) {
                                    JsonArray(value.map(::withOriginalFlag))
                                } else {
                                    withLegacyStreamDefaults(value)
                                }
                            },
                        )
                    is JsonArray -> JsonArray(element.map(::withLegacyStreamDefaults))
                    else -> element
                }

            private fun withOriginalFlag(stream: JsonElement): JsonElement =
                if (stream is JsonObject && IS_ORIGINAL !in stream) {
                    JsonObject(stream + (IS_ORIGINAL to JsonPrimitive(false)))
                } else {
                    stream
                }
        }
    }
