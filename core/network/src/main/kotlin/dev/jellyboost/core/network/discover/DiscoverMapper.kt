package dev.jellyboost.core.network.discover

import dev.jellyboost.core.common.discover.DiscoverDetails
import dev.jellyboost.core.common.discover.DiscoverDownload
import dev.jellyboost.core.common.discover.DiscoverDownloadEntry
import dev.jellyboost.core.common.discover.DiscoverHome
import dev.jellyboost.core.common.discover.DiscoverImage
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverLive
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverMeta
import dev.jellyboost.core.common.discover.DiscoverPage
import dev.jellyboost.core.common.discover.DiscoverRequest
import dev.jellyboost.core.common.discover.DiscoverRequestState
import dev.jellyboost.core.common.discover.DiscoverRow
import dev.jellyboost.core.common.discover.DiscoverRowKind
import dev.jellyboost.core.common.discover.DiscoverSeason
import dev.jellyboost.core.common.discover.DiscoverService
import dev.jellyboost.core.common.discover.DiscoverStatus
import dev.jellyboost.core.common.runCatchingUnlessCancelled
import dev.jellyboost.core.network.jellyboost.JellyboostDiscoverDetailsDto
import dev.jellyboost.core.network.jellyboost.JellyboostDiscoverDownloadDto
import dev.jellyboost.core.network.jellyboost.JellyboostDiscoverDownloadEntryDto
import dev.jellyboost.core.network.jellyboost.JellyboostDiscoverItemDto
import dev.jellyboost.core.network.jellyboost.JellyboostDiscoverPageDto
import dev.jellyboost.core.network.jellyboost.JellyboostDiscoverRowsDto
import dev.jellyboost.core.network.jellyboost.JellyboostLiveDiscoverDto
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * The seam's Discover answers as `:core:common` models. A title of a media type this app does not know is dropped,
 * as is a row of an unknown kind; an unknown status reads missing.
 *
 * @param libraryPoster the URL of a library item's Primary image with a tag, `null` when it cannot be built.
 */
internal class DiscoverMapper(
    private val libraryPoster: (itemId: String, tag: String) -> String?,
) {
    fun meta(dto: JellyboostDiscoverRowsDto): DiscoverMeta =
        DiscoverMeta(
            rows =
                dto.rows.mapNotNull { row ->
                    DiscoverRow(
                        id = row.id,
                        kind = rowKind(row.kind) ?: return@mapNotNull null,
                        providerId = row.providerId,
                        providerName = row.providerName,
                        mediaType = mediaType(row.mediaType),
                    )
                },
            services =
                dto.services.map { DiscoverService(it.providerId, it.name, tmdbImage(it.logoPath, LOGO_SIZE)) },
            home = DiscoverHome(dto.home.show, dto.home.position, dto.home.recommendations),
            canRequest = dto.canRequest,
            recommendations = dto.recommendations,
        )

    fun page(dto: JellyboostDiscoverPageDto): DiscoverPage =
        DiscoverPage(
            items = dto.items.mapNotNull(::item),
            page = dto.page,
            totalPages = dto.totalPages,
            week =
                dto.week?.let {
                    runCatchingUnlessCancelled {
                        LocalDate.parse(
                            it.take(ISO_DATE_LENGTH),
                        )
                    }.getOrNull()
                },
        )

    fun live(dto: JellyboostLiveDiscoverDto): DiscoverLive =
        DiscoverLive(
            downloads = dto.downloads.mapNotNull(::item),
            requests = dto.requests.mapNotNull(::item),
            statuses =
                buildMap {
                    dto.statuses.forEach { (name, keys) ->
                        val status = status(name)
                        if (status != DiscoverStatus.MISSING) keys.forEach { put(it, status) }
                    }
                },
        )

    fun details(dto: JellyboostDiscoverDetailsDto): DiscoverDetails? =
        item(dto.item)?.let { item ->
            DiscoverDetails(
                item = item,
                genres = dto.genres,
                runtime = dto.runtime?.takeIf { it > 0 },
                providers = dto.providers,
                seasons =
                    dto.seasons
                        .filter { it.seasonNumber > 0 }
                        .map { DiscoverSeason(it.seasonNumber, it.name, it.episodeCount, status(it.status)) },
            )
        }

    fun item(dto: JellyboostDiscoverItemDto): DiscoverItem? {
        val mediaType = mediaType(dto.mediaType) ?: return null
        val jellyfinId = dto.jellyfinId?.toUUIDOrNull()?.toString()
        val libraryPoster =
            jellyfinId?.let { id -> dto.posterImageTag?.takeIf { it.isNotBlank() }?.let { libraryPoster(id, it) } }
        return DiscoverItem(
            tmdbId = dto.tmdbId,
            mediaType = mediaType,
            title = dto.title,
            year = dto.year,
            poster = libraryPoster?.let(::DiscoverImage) ?: tmdbImage(dto.posterPath, POSTER_SIZE),
            backdrop = tmdbImage(dto.backdropPath, BACKDROP_SIZE),
            overview = dto.overview?.takeIf { it.isNotBlank() },
            popularity = dto.popularity,
            rank = dto.rank?.takeIf { it > 0 },
            status = status(dto.status),
            jellyfinId = jellyfinId,
            download = dto.download?.let(::download),
            request =
                dto.request?.let { request ->
                    DiscoverRequest(
                        state = requestState(request.state),
                        requestedAt = instant(request.requestedAt),
                        requestedBy = request.requestedBy?.takeIf { it.isNotBlank() },
                        seasons = request.seasons.distinct().sorted(),
                    )
                },
            because = dto.because?.takeIf { it.isNotBlank() },
            becauseFavorite = dto.becauseFavorite,
        )
    }

    private fun download(dto: JellyboostDiscoverDownloadDto): DiscoverDownload =
        DiscoverDownload(
            summary =
                entry(
                    JellyboostDiscoverDownloadEntryDto(
                        title = dto.title,
                        status = dto.status,
                        progress = dto.progress,
                        size = dto.size,
                        sizeLeft = dto.sizeLeft,
                        eta = dto.eta,
                        seasons = dto.seasons,
                        episodes = dto.episodes,
                    ),
                ),
            entries = dto.entries.map(::entry),
        )

    private fun entry(dto: JellyboostDiscoverDownloadEntryDto): DiscoverDownloadEntry =
        DiscoverDownloadEntry(
            title = dto.title?.takeIf { it.isNotBlank() },
            status = dto.status,
            progress =
                dto.progress
                    .toFloat()
                    .takeIf { it.isFinite() }
                    ?.coerceIn(0f, 1f) ?: 0f,
            size = dto.size.coerceAtLeast(0),
            sizeLeft = dto.sizeLeft.coerceIn(0, dto.size.coerceAtLeast(0)),
            eta = instant(dto.eta),
            seasons = dto.seasons.distinct().sorted(),
            episodes = dto.episodes.coerceAtLeast(0),
        )

    companion object {
        const val POSTER_SIZE = "w342"
        const val BACKDROP_SIZE = "w1280"
        const val LOGO_SIZE = "w300"
        private const val ISO_DATE_LENGTH = 10
        private const val TMDB_IMAGES = "https://image.tmdb.org/t/p/"

        /** A TMDB image in one of its renditions; a path that is not one (`/abc.jpg`) draws nothing. */
        fun tmdbImage(
            path: String?,
            size: String,
        ): DiscoverImage? = path?.takeIf { TMDB_PATH.matches(it) }?.let { DiscoverImage("$TMDB_IMAGES$size$it") }

        private val TMDB_PATH = Regex("^/[A-Za-z0-9_.-]+$")

        fun mediaType(wire: String): DiscoverMediaType? = DiscoverMediaType.entries.firstOrNull { it.wire == wire }

        fun status(wire: String): DiscoverStatus =
            when (wire) {
                "available" -> DiscoverStatus.AVAILABLE
                "partial" -> DiscoverStatus.PARTIAL
                "requested" -> DiscoverStatus.REQUESTED
                else -> DiscoverStatus.MISSING
            }

        private fun rowKind(wire: String): DiscoverRowKind? =
            when (wire) {
                "top10" -> DiscoverRowKind.TOP10
                "new" -> DiscoverRowKind.NEW
                "recent" -> DiscoverRowKind.RECENT
                "popular" -> DiscoverRowKind.POPULAR
                else -> null
            }

        private fun requestState(wire: String): DiscoverRequestState =
            when (wire) {
                "unreleased" -> DiscoverRequestState.UNRELEASED
                "notFound" -> DiscoverRequestState.NOT_FOUND
                else -> DiscoverRequestState.SEARCHING
            }

        /** The server's UTC timestamp, with or without its `Z` (a `DateTime` of unspecified kind has none). */
        fun instant(value: String?): Instant? {
            if (value.isNullOrBlank()) return null
            return runCatchingUnlessCancelled { Instant.parse(value) }.getOrNull()
                ?: runCatchingUnlessCancelled { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC) }.getOrNull()
        }
    }
}
