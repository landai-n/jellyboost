package dev.jellyboost.feature.discover

import androidx.compose.runtime.Immutable
import dev.jellyboost.core.common.discover.DiscoverGenre
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverRow
import dev.jellyboost.core.common.discover.DiscoverRowKind
import dev.jellyboost.core.common.discover.DiscoverSort

/**
 * What the Discover destination shows (the web's `ViewState`): movies or series, Featured ([service] `null`) or one
 * service, a row's See all, the catalogue's sort and genre.
 */
@Immutable
internal data class DiscoverView(
    val type: DiscoverMediaType = DiscoverMediaType.MOVIE,
    val service: Int? = null,
    val seeAll: String? = null,
    val sort: DiscoverSort = DiscoverSort.POPULAR,
    val genre: Int? = null,
) {
    /** Movies and series are never mixed. Genre ids differ between the two, so the genre is reset. */
    fun withType(type: DiscoverMediaType): DiscoverView =
        if (type ==
            this.type
        ) {
            this
        } else {
            copy(type = type, genre = null)
        }

    /** Another service starts from its defaults, and See all is left. */
    fun withService(service: Int?): DiscoverView = DiscoverView(type = type, service = service)

    fun withSort(sort: DiscoverSort): DiscoverView = copy(sort = sort)

    fun withGenre(genre: Int?): DiscoverView = copy(genre = genre)

    fun withSeeAll(rowId: String?): DiscoverView = copy(seeAll = rowId)
}

/** A genre the media type does not have falls back to every genre. */
internal fun validGenre(
    genre: Int?,
    genres: List<DiscoverGenre>?,
): Int? = genre?.takeIf { id -> genres?.any { it.id == id } == true }

/** Featured: the Top 10s, then what is new on every service, for the media type. */
internal fun featuredRows(
    rows: List<DiscoverRow>,
    type: DiscoverMediaType,
): List<DiscoverRow> =
    rows.filter {
        it.showsType(type) &&
            (it.kind == DiscoverRowKind.TOP10 || it.kind == DiscoverRowKind.NEW)
    }

internal fun serviceRows(
    rows: List<DiscoverRow>,
    type: DiscoverMediaType,
    providerId: Int,
): List<DiscoverRow> = rows.filter { it.showsType(type) && it.providerId == providerId }
