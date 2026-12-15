package dev.jellyboost.data.mapper

import dev.jellyboost.core.common.model.ArtistRef
import dev.jellyboost.core.common.model.CollectionKind
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.PersonKind
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.BaseItemPerson
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.MediaProtocol
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaSourceType
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.NameGuidPair
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID
import org.jellyfin.sdk.model.api.PersonKind as SdkPersonKind

class ItemMapperTest {
    private val mapper = ItemMapper(FakeImageUrlFactory())

    private val movieId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val seriesId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val parentId = UUID.fromString("33333333-3333-3333-3333-333333333333")

    private val originalTimeZone: TimeZone = TimeZone.getDefault()

    /**
     * The SDK's date serializer works in the *device's* zone, so date assertions are only meaningful
     * under a non-UTC one.
     */
    @BeforeEach
    fun pinTimeZone() {
        TimeZone.setDefault(TimeZone.getTimeZone(TEST_ZONE))
    }

    @AfterEach
    fun restoreTimeZone() {
        TimeZone.setDefault(originalTimeZone)
    }

    @Test
    fun `maps the scalar fields of a movie`() {
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.MOVIE,
                name = "Arrival",
                overview = "Linguist meets heptapods.",
                productionYear = 2016,
                runTimeTicks = 6_000_000_000L,
                communityRating = 7.9f,
                officialRating = "PG-13",
                genres = listOf("Drama", "Science Fiction"),
                primaryImageAspectRatio = 0.666,
            )

        val item = mapper.toDomain(dto)

        item.id shouldBe movieId.toString()
        item.name shouldBe "Arrival"
        item.type shouldBe ItemType.MOVIE
        item.overview shouldBe "Linguist meets heptapods."
        item.productionYear shouldBe 2016
        item.runTimeTicks shouldBe 6_000_000_000L
        item.communityRating shouldBe 7.9f
        item.officialRating shouldBe "PG-13"
        item.genres shouldContainExactly listOf("Drama", "Science Fiction")
        item.primaryImageAspectRatio shouldBe 0.666
    }

    @Test
    fun `maps a missing name to an empty string rather than null`() {
        val item = mapper.toDomain(BaseItemDto(id = movieId, type = BaseItemKind.MOVIE))

        item.name shouldBe ""
    }

    @Test
    fun `maps every supported BaseItemKind and folds the rest into UNKNOWN`() {
        fun typeOf(kind: BaseItemKind) = mapper.toDomain(BaseItemDto(id = movieId, type = kind)).type

        typeOf(BaseItemKind.MOVIE) shouldBe ItemType.MOVIE
        typeOf(BaseItemKind.SERIES) shouldBe ItemType.SERIES
        typeOf(BaseItemKind.SEASON) shouldBe ItemType.SEASON
        typeOf(BaseItemKind.EPISODE) shouldBe ItemType.EPISODE
        typeOf(BaseItemKind.COLLECTION_FOLDER) shouldBe ItemType.COLLECTION_FOLDER
        typeOf(BaseItemKind.USER_VIEW) shouldBe ItemType.COLLECTION_FOLDER
        typeOf(BaseItemKind.FOLDER) shouldBe ItemType.FOLDER
        typeOf(BaseItemKind.AUDIO) shouldBe ItemType.AUDIO
        typeOf(BaseItemKind.MUSIC_ALBUM) shouldBe ItemType.MUSIC_ALBUM
        typeOf(BaseItemKind.MUSIC_ARTIST) shouldBe ItemType.MUSIC_ARTIST
        typeOf(BaseItemKind.PLAYLIST) shouldBe ItemType.PLAYLIST
        // Audiobooks are out of scope and still fold into UNKNOWN.
        typeOf(BaseItemKind.AUDIO_BOOK) shouldBe ItemType.UNKNOWN
    }

    // ---- music fields -------------------------------------------------------------------------

    @Test
    fun `maps a track's album and artist fields`() {
        val artistId = UUID.fromString("55555555-5555-5555-5555-555555555555")
        val albumArtistId = UUID.fromString("66666666-6666-6666-6666-666666666666")
        val albumId = UUID.fromString("77777777-7777-7777-7777-777777777777")
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.AUDIO,
                name = "Comfortably Numb",
                album = "The Wall",
                albumId = albumId,
                albumArtist = "Pink Floyd",
                artists = listOf("Pink Floyd"),
                artistItems = listOf(NameGuidPair(name = "Pink Floyd", id = artistId)),
                albumArtists = listOf(NameGuidPair(name = "Pink Floyd", id = albumArtistId)),
                indexNumber = 6,
                parentIndexNumber = 2,
            )

        val item = mapper.toDomain(dto)

        item.type shouldBe ItemType.AUDIO
        item.album shouldBe "The Wall"
        item.albumId shouldBe albumId.toString()
        item.albumArtist shouldBe "Pink Floyd"
        item.artists shouldContainExactly listOf("Pink Floyd")
        item.artistRefs shouldContainExactly listOf(ArtistRef(id = artistId.toString(), name = "Pink Floyd"))
        // Track/disc numbers reuse the existing episode fields rather than new ones.
        item.indexNumber shouldBe 6
        item.parentIndexNumber shouldBe 2
    }

    @Test
    fun `falls back to the album artists for a track's artist refs when it names none of its own`() {
        val albumArtistId = UUID.fromString("88888888-8888-8888-8888-888888888888")
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.AUDIO,
                artistItems = emptyList(),
                albumArtists = listOf(NameGuidPair(name = "Pink Floyd", id = albumArtistId)),
            )

        mapper.toDomain(dto).artistRefs shouldContainExactly
            listOf(ArtistRef(id = albumArtistId.toString(), name = "Pink Floyd"))
    }

    @Test
    fun `an album's artist refs come from its own album artists`() {
        val albumArtistId = UUID.fromString("99999999-9999-9999-9999-999999999998")
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.MUSIC_ALBUM,
                name = "The Wall",
                albumArtists = listOf(NameGuidPair(name = "Pink Floyd", id = albumArtistId)),
            )

        mapper.toDomain(dto).artistRefs shouldContainExactly
            listOf(ArtistRef(id = albumArtistId.toString(), name = "Pink Floyd"))
    }

    @Test
    fun `leaves the music fields at their defaults for a non-music item`() {
        val item = mapper.toDomain(BaseItemDto(id = movieId, type = BaseItemKind.MOVIE))

        item.album.shouldBeNull()
        item.albumId.shouldBeNull()
        item.albumArtist.shouldBeNull()
        item.artists.shouldBeEmpty()
        item.artistRefs.shouldBeEmpty()
    }

    @Test
    fun `maps CollectionType MUSIC onto CollectionKind MUSIC, now inside what a library query keeps`() {
        CollectionType.MUSIC.toCollectionKind() shouldBe CollectionKind.MUSIC
        (CollectionKind.MUSIC in CollectionKind.SUPPORTED) shouldBe true
    }

    @Test
    fun `prefers the item's own primary image`() {
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.MOVIE,
                imageTags = mapOf(ImageType.PRIMARY to "own-tag"),
                seriesId = seriesId,
                seriesPrimaryImageTag = "series-tag",
            )

        val url = mapper.toDomain(dto).primaryImageUrl

        url!! shouldContain movieId.toString()
        url shouldContain "tag=own-tag"
    }

    @Test
    fun `falls back to the series primary image for an episode without its own`() {
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.EPISODE,
                seriesId = seriesId,
                seriesPrimaryImageTag = "series-tag",
            )

        val url = mapper.toDomain(dto).primaryImageUrl

        url!! shouldContain seriesId.toString()
        url shouldContain "tag=series-tag"
    }

    @Test
    fun `falls back to the parent primary image when there is no series image`() {
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.EPISODE,
                parentPrimaryImageItemId = parentId,
                parentPrimaryImageTag = "parent-tag",
            )

        val url = mapper.toDomain(dto).primaryImageUrl

        url!! shouldContain parentId.toString()
        url shouldContain "tag=parent-tag"
    }

    @Test
    fun `falls back to the album cover, under the album's own tag, for a track without its own`() {
        val albumId = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.AUDIO,
                albumId = albumId,
                albumPrimaryImageTag = "album-tag",
            )

        val url = mapper.toDomain(dto).primaryImageUrl

        url!! shouldContain albumId.toString()
        url shouldContain "tag=album-tag"
    }

    @Test
    fun `falls back to the parent logo under the parent logo tag`() {
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.EPISODE,
                parentLogoItemId = parentId,
                parentLogoImageTag = "parent-logo",
            )

        val url = mapper.toDomain(dto).logoImageUrl

        url!! shouldContain parentId.toString()
        url shouldContain "tag=parent-logo"
    }

    @Test
    fun `a changed tag is a changed url, for every image and every inherited one`() {
        fun dto(tag: String) =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.EPISODE,
                seriesId = seriesId,
                seriesPrimaryImageTag = "series-$tag",
                parentBackdropItemId = parentId,
                parentBackdropImageTags = listOf("backdrop-$tag"),
                parentThumbItemId = parentId,
                parentThumbImageTag = "thumb-$tag",
                parentLogoItemId = parentId,
                parentLogoImageTag = "logo-$tag",
                people = listOf(BaseItemPerson(id = parentId, name = "Ada", primaryImageTag = "person-$tag")),
            )

        val english = mapper.toDomain(dto("en"))
        val french = mapper.toDomain(dto("fr"))

        listOf(
            english.primaryImageUrl to french.primaryImageUrl,
            english.backdropImageUrl to french.backdropImageUrl,
            english.thumbImageUrl to french.thumbImageUrl,
            english.logoImageUrl to french.logoImageUrl,
            english.people.single().primaryImageUrl to french.people.single().primaryImageUrl,
        ).forEach { (before, after) ->
            before!! shouldContain "-en"
            after!! shouldContain "-fr"
        }
    }

    @Test
    fun `returns null image urls when the server has no artwork at all`() {
        val item = mapper.toDomain(BaseItemDto(id = movieId, type = BaseItemKind.MOVIE))

        item.primaryImageUrl.shouldBeNull()
        item.backdropImageUrl.shouldBeNull()
        item.thumbImageUrl.shouldBeNull()
        item.logoImageUrl.shouldBeNull()
    }

    @Test
    fun `uses the first backdrop tag, then the parent's`() {
        val own =
            mapper.toDomain(
                BaseItemDto(
                    id = movieId,
                    type = BaseItemKind.MOVIE,
                    backdropImageTags = listOf("backdrop-0", "backdrop-1"),
                ),
            )
        own.backdropImageUrl!! shouldContain "tag=backdrop-0"

        val inherited =
            mapper.toDomain(
                BaseItemDto(
                    id = movieId,
                    type = BaseItemKind.EPISODE,
                    parentBackdropItemId = parentId,
                    parentBackdropImageTags = listOf("parent-backdrop"),
                ),
            )
        inherited.backdropImageUrl!! shouldContain parentId.toString()
        inherited.backdropImageUrl!! shouldContain "tag=parent-backdrop"
    }

    @Test
    fun `falls back through thumb, series thumb and parent thumb`() {
        val seriesThumb =
            mapper.toDomain(
                BaseItemDto(
                    id = movieId,
                    type = BaseItemKind.EPISODE,
                    seriesId = seriesId,
                    seriesThumbImageTag = "series-thumb",
                ),
            )
        seriesThumb.thumbImageUrl!! shouldContain seriesId.toString()

        val parentThumb =
            mapper.toDomain(
                BaseItemDto(
                    id = movieId,
                    type = BaseItemKind.EPISODE,
                    parentThumbItemId = parentId,
                    parentThumbImageTag = "parent-thumb",
                ),
            )
        parentThumb.thumbImageUrl!! shouldContain "tag=parent-thumb"
    }

    @Test
    fun `an episode's still is its own primary image, never the series art the other fields inherit`() {
        val own =
            mapper.toDomain(
                BaseItemDto(
                    id = movieId,
                    type = BaseItemKind.EPISODE,
                    imageTags = mapOf(ImageType.PRIMARY to "own-still"),
                    seriesId = seriesId,
                    seriesPrimaryImageTag = "series-tag",
                    seriesThumbImageTag = "series-thumb",
                ),
            )
        own.stillImageUrl!! shouldContain movieId.toString()
        own.stillImageUrl shouldContain "tag=own-still"
        own.thumbImageUrl!! shouldContain seriesId.toString()

        val inheritedOnly =
            mapper.toDomain(
                BaseItemDto(
                    id = movieId,
                    type = BaseItemKind.EPISODE,
                    seriesId = seriesId,
                    seriesPrimaryImageTag = "series-tag",
                    seriesThumbImageTag = "series-thumb",
                ),
            )
        inheritedOnly.stillImageUrl.shouldBeNull()
        inheritedOnly.primaryImageUrl!! shouldContain seriesId.toString()
    }

    @Test
    fun `only an episode has a still`() {
        val movie =
            mapper.toDomain(
                BaseItemDto(id = movieId, type = BaseItemKind.MOVIE, imageTags = mapOf(ImageType.PRIMARY to "poster")),
            )

        movie.stillImageUrl.shouldBeNull()
    }

    @Test
    fun `maps user data including the UTC last played date`() {
        val lastPlayed = LocalDateTime.of(2026, 7, 1, 12, 30)
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.MOVIE,
                userData =
                    UserItemDataDto(
                        playbackPositionTicks = 12_000_000_000L,
                        playCount = 2,
                        isFavorite = true,
                        played = false,
                        playedPercentage = 20.0,
                        lastPlayedDate = lastPlayed,
                        key = "key",
                        itemId = movieId,
                    ),
            )

        val userData = mapper.toDomain(dto).userData

        userData.playbackPositionTicks shouldBe 12_000_000_000L
        userData.playCount shouldBe 2
        userData.isFavorite shouldBe true
        userData.played shouldBe false
        userData.playedPercentage shouldBe 20.0
        userData.lastPlayedDate shouldBe lastPlayed.atZone(ZoneId.of(TEST_ZONE)).toInstant()
        userData.isResumable shouldBe true
    }

    @Test
    fun `substitutes empty user data when the server omits it`() {
        val userData = mapper.toDomain(BaseItemDto(id = movieId, type = BaseItemKind.MOVIE)).userData

        userData.played shouldBe false
        userData.playbackPositionTicks shouldBe 0L
        userData.lastPlayedDate.shouldBeNull()
    }

    @Test
    fun `keeps movie, tv and music libraries when mapping user views`() {
        val views =
            listOf(
                library(UUID.randomUUID(), "Movies", CollectionType.MOVIES),
                library(UUID.randomUUID(), "Shows", CollectionType.TVSHOWS),
                library(UUID.randomUUID(), "Music", CollectionType.MUSIC),
                library(UUID.randomUUID(), "Photos", CollectionType.PHOTOS),
                library(UUID.randomUUID(), "Mystery", null),
            )

        val mapped = mapper.toLibraryViews(views)

        mapped.map { it.name } shouldContainExactly listOf("Movies", "Shows", "Music")
        mapped.map { it.collectionType } shouldContainExactly
            listOf(CollectionKind.MOVIES, CollectionKind.TVSHOWS, CollectionKind.MUSIC)
    }

    @Test
    fun `never reads a library's item count from the collection folder's ChildCount`() {
        val views =
            listOf(
                // `ChildCount` counts *media folders*, not titles — measured: 3 for a 177-movie
                // library. The repository counts recursively; the mapper must not guess.
                library(UUID.randomUUID(), "Movies", CollectionType.MOVIES, childCount = 3),
                library(UUID.randomUUID(), "Shows", CollectionType.TVSHOWS),
            )

        val mapped = mapper.toLibraryViews(views)

        mapped.map { it.itemCount } shouldContainExactly listOf(null, null)
    }

    @Test
    fun `maps a list preserving server order`() {
        val ids = List(3) { UUID.randomUUID() }
        val dtos = ids.map { BaseItemDto(id = it, type = BaseItemKind.MOVIE) }

        mapper.toDomain(dtos).map { it.id } shouldContainExactly ids.map { it.toString() }
    }

    // ---- detail-only fields ---------------------------------------------------------------------

    @Test
    fun `maps the detail-only fields a full item carries`() {
        val premiere = LocalDateTime.of(2016, 11, 11, 0, 0)
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.MOVIE,
                name = "Arrival",
                taglines = listOf("Why are they here?"),
                childCount = 4,
                premiereDate = premiere,
                studios = listOf(NameGuidPair(name = "Paramount", id = UUID.randomUUID())),
            )

        val item = mapper.toDomain(dto)

        item.taglines shouldContainExactly listOf("Why are they here?")
        item.childCount shouldBe 4
        item.premiereDate shouldBe premiere.atZone(ZoneId.of(TEST_ZONE)).toInstant()
        item.studios shouldContainExactly listOf("Paramount")
    }

    @Test
    fun `leaves the detail fields empty for a lean list item`() {
        val item = mapper.toDomain(BaseItemDto(id = movieId, type = BaseItemKind.MOVIE))

        item.taglines.shouldBeEmpty()
        item.studios.shouldBeEmpty()
        item.people.shouldBeEmpty()
        item.childCount.shouldBeNull()
        item.premiereDate.shouldBeNull()
        item.sizeBytes.shouldBeNull()
    }

    @Test
    fun `maps the media file size from the first media source`() {
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.MOVIE,
                mediaSources = listOf(mediaSource(size = 4_500_000_000L), mediaSource(size = 999L)),
            )

        mapper.toDomain(dto).sizeBytes shouldBe 4_500_000_000L
    }

    @Test
    fun `leaves the size null when the server reports no media sources`() {
        val dto = BaseItemDto(id = movieId, type = BaseItemKind.MOVIE, mediaSources = null)

        mapper.toDomain(dto).sizeBytes.shouldBeNull()
    }

    @Test
    fun `leaves the size null when the media sources list is empty`() {
        val dto = BaseItemDto(id = movieId, type = BaseItemKind.MOVIE, mediaSources = emptyList())

        mapper.toDomain(dto).sizeBytes.shouldBeNull()
    }

    @Test
    fun `maps credits, including the character an actor plays and their headshot`() {
        val actorId = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.MOVIE,
                people =
                    listOf(
                        BaseItemPerson(
                            id = actorId,
                            name = "Amy Adams",
                            role = "Louise Banks",
                            type = SdkPersonKind.ACTOR,
                            primaryImageTag = "headshot",
                        ),
                        BaseItemPerson(
                            id = UUID.randomUUID(),
                            name = "Denis Villeneuve",
                            type = SdkPersonKind.DIRECTOR,
                        ),
                    ),
            )

        val people = mapper.toDomain(dto).people

        people.map { it.name } shouldContainExactly listOf("Amy Adams", "Denis Villeneuve")
        people.first().kind shouldBe PersonKind.ACTOR
        people.first().role shouldBe "Louise Banks"
        people.first().primaryImageUrl!! shouldContain actorId.toString()
        people.last().kind shouldBe PersonKind.DIRECTOR
        people.last().role.shouldBeNull()
        people.last().primaryImageUrl.shouldBeNull()
    }

    @Test
    fun `folds credit kinds outside v1's scope into OTHER`() {
        fun kindOf(kind: SdkPersonKind) =
            mapper
                .toDomain(
                    BaseItemDto(
                        id = movieId,
                        type = BaseItemKind.MOVIE,
                        people = listOf(BaseItemPerson(id = movieId, name = "X", type = kind)),
                    ),
                ).people
                .single()
                .kind

        kindOf(SdkPersonKind.ACTOR) shouldBe PersonKind.ACTOR
        kindOf(SdkPersonKind.DIRECTOR) shouldBe PersonKind.DIRECTOR
        kindOf(SdkPersonKind.WRITER) shouldBe PersonKind.WRITER
        kindOf(SdkPersonKind.PRODUCER) shouldBe PersonKind.PRODUCER
        kindOf(SdkPersonKind.GUEST_STAR) shouldBe PersonKind.GUEST_STAR
        kindOf(SdkPersonKind.COMPOSER) shouldBe PersonKind.OTHER
    }

    @Test
    fun `treats a blank role as no role at all`() {
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.MOVIE,
                people =
                    listOf(BaseItemPerson(id = movieId, name = "X", role = "  ", type = SdkPersonKind.ACTOR)),
            )

        mapper
            .toDomain(dto)
            .people
            .single()
            .role
            .shouldBeNull()
    }

    // ---- timezone regression --------------------------------------------------------------------

    /**
     * SDK date fields are *local* wall-clock time, so reading one as UTC shifts every timestamp by
     * the device's offset.
     */
    @Test
    fun `reads an SDK date field as local wall-clock time, not as UTC`() {
        val dto =
            BaseItemDto(
                id = movieId,
                type = BaseItemKind.MOVIE,
                premiereDate = LocalDateTime.of(2016, 11, 11, 14, 30),
            )

        // 14:30 in Europe/Paris on 11 Nov is 13:30Z — reading it as UTC would have produced 14:30Z.
        mapper.toDomain(dto).premiereDate shouldBe Instant.parse("2016-11-11T13:30:00Z")
    }

    private fun library(
        id: UUID,
        name: String,
        collectionType: CollectionType?,
        childCount: Int? = null,
    ) = BaseItemDto(
        id = id,
        type = BaseItemKind.COLLECTION_FOLDER,
        name = name,
        collectionType = collectionType,
        childCount = childCount,
    )

    private fun mediaSource(size: Long?) =
        MediaSourceInfo(
            size = size,
            type = MediaSourceType.DEFAULT,
            protocol = MediaProtocol.FILE,
            isRemote = false,
            readAtNativeFramerate = false,
            ignoreDts = false,
            ignoreIndex = false,
            genPtsInput = false,
            supportsTranscoding = true,
            supportsDirectStream = true,
            supportsDirectPlay = true,
            isInfiniteStream = false,
            requiresOpening = false,
            requiresClosing = false,
            requiresLooping = false,
            supportsProbing = true,
            hasSegments = false,
            transcodingSubProtocol = MediaStreamProtocol.HTTP,
        )

    private companion object {
        /** A fixed non-UTC zone with a non-zero offset all year round. */
        const val TEST_ZONE = "Europe/Paris"
    }
}
