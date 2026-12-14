package dev.jellyboost.core.common.discover

import java.time.Instant
import java.time.LocalDate

enum class DiscoverMediaType(
    val wire: String,
) {
    MOVIE("movie"),
    TV("tv"),
}

/** Where a title stands next to the library. A status this app does not know reads [MISSING]. */
enum class DiscoverStatus {
    AVAILABLE,
    PARTIAL,
    REQUESTED,
    MISSING,
    ;

    /** Whole seasons missing, or partly there: what can still be requested. */
    val requestable: Boolean get() = this == MISSING || this == PARTIAL
}

enum class DiscoverRowKind {
    TOP10,
    NEW,
    RECENT,
    POPULAR,
}

enum class DiscoverSort(
    val wire: String,
) {
    POPULAR("popular"),
    RECENT("recent"),
    RATED("rated"),
}

enum class DiscoverRequestState {
    UNRELEASED,
    SEARCHING,
    NOT_FOUND,
}

/**
 * An image URL. A library poster's names the server, so it never reaches a log: [toString] leaves it out.
 * TMDB images are on `image.tmdb.org`, loaded without any credential.
 */
@JvmInline
value class DiscoverImage(
    val url: String,
) {
    override fun toString(): String = "DiscoverImage(<redacted>)"
}

/**
 * One title as Discover sends it, keyed by [key] (`movie:123`) like the server's live statuses.
 *
 * @property poster the library's own poster when the title is there, else TMDB's.
 * @property jellyfinId the library item, dashed, when the title is in the library.
 * @property because on recommendations, the watched title this one is recommended for.
 */
data class DiscoverItem(
    val tmdbId: Int,
    val mediaType: DiscoverMediaType,
    val title: String,
    val year: Int? = null,
    val poster: DiscoverImage? = null,
    val backdrop: DiscoverImage? = null,
    val overview: String? = null,
    val popularity: Double = 0.0,
    val rank: Int? = null,
    val status: DiscoverStatus = DiscoverStatus.MISSING,
    val jellyfinId: String? = null,
    val download: DiscoverDownload? = null,
    val request: DiscoverRequest? = null,
    val because: String? = null,
    val becauseFavorite: Boolean = false,
) {
    val key: String get() = keyOf(mediaType, tmdbId)

    companion object {
        fun keyOf(
            mediaType: DiscoverMediaType,
            tmdbId: Int,
        ): String = "${mediaType.wire}:$tmdbId"
    }
}

/**
 * One download to the Jellyfin server (not to this device). [status] is the server's word (`queued`, `downloading`,
 * `paused`, `delay`, `completed`, `warning`, `failed`); an unknown one is shown as it comes.
 *
 * @property progress 0 to 1.
 * @property eta only while downloading.
 */
data class DiscoverDownloadEntry(
    val title: String?,
    val status: String,
    val progress: Float,
    val size: Long,
    val sizeLeft: Long,
    val eta: Instant?,
    val seasons: List<Int>,
    val episodes: Int,
) {
    val stalled: Boolean get() = status == "warning" || status == "failed"

    /** Paused and queued downloads are waiting: their bar and ring are drawn muted. */
    val waiting: Boolean get() = status == "paused" || status == "queued" || status == "delay"
}

/** Every download of a title summed up in [summary], with the downloads themselves in [entries]. */
data class DiscoverDownload(
    val summary: DiscoverDownloadEntry,
    val entries: List<DiscoverDownloadEntry>,
)

/** A request not downloading yet. [requestedBy] `null` when nobody asked through Discover. */
data class DiscoverRequest(
    val state: DiscoverRequestState,
    val requestedAt: Instant?,
    val requestedBy: String?,
    val seasons: List<Int>,
)

/** A configured row. [mediaType] `null`: both media types. */
data class DiscoverRow(
    val id: String,
    val kind: DiscoverRowKind,
    val providerId: Int,
    val providerName: String,
    val mediaType: DiscoverMediaType?,
) {
    fun showsType(type: DiscoverMediaType): Boolean = mediaType == null || mediaType == type
}

data class DiscoverService(
    val providerId: Int,
    val name: String,
    val logo: DiscoverImage?,
)

/**
 * What Discover adds to the home page. [position] `-1` puts it after every home section, `N` after section N
 * (0 is the first).
 */
data class DiscoverHome(
    val show: Boolean,
    val position: Int,
    val recommendations: Boolean,
)

/**
 * @property canRequest this account may ask for titles.
 * @property recommendations "Recommended for you" in Discover (titles not in the library).
 */
data class DiscoverMeta(
    val rows: List<DiscoverRow>,
    val services: List<DiscoverService>,
    val home: DiscoverHome,
    val canRequest: Boolean,
    val recommendations: Boolean,
)

/** [week] is the Top 10's week. A next page exists while [page] is below [totalPages]. */
data class DiscoverPage(
    val items: List<DiscoverItem>,
    val page: Int,
    val totalPages: Int,
    val week: LocalDate? = null,
) {
    val nextPage: Int? get() = if (page < totalPages) page + 1 else null
}

/**
 * @property downloads titles downloading now, most advanced first.
 * @property requests requested titles not downloading yet, newest first.
 * @property statuses by [DiscoverItem.key]; a title absent from it is missing.
 */
data class DiscoverLive(
    val downloads: List<DiscoverItem>,
    val requests: List<DiscoverItem>,
    val statuses: Map<String, DiscoverStatus>,
)

data class DiscoverGenre(
    val id: Int,
    val name: String,
)

/** [runtime] in minutes; [seasons] never holds season 0. */
data class DiscoverDetails(
    val item: DiscoverItem,
    val genres: List<String>,
    val runtime: Int?,
    val providers: List<String>,
    val seasons: List<DiscoverSeason>,
)

data class DiscoverSeason(
    val seasonNumber: Int,
    val name: String?,
    val episodeCount: Int,
    val status: DiscoverStatus,
)
