package dev.jellyboost.feature.discover

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverDetails
import dev.jellyboost.core.common.discover.DiscoverGenre
import dev.jellyboost.core.common.discover.DiscoverHome
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverLive
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverMeta
import dev.jellyboost.core.common.discover.DiscoverPage
import dev.jellyboost.core.common.discover.DiscoverRepository
import dev.jellyboost.core.common.discover.DiscoverRequestOutcome
import dev.jellyboost.core.common.discover.DiscoverRow
import dev.jellyboost.core.common.discover.DiscoverRowKind
import dev.jellyboost.core.common.discover.DiscoverService
import dev.jellyboost.core.common.discover.DiscoverSort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

/** Answers what the test sets; every call is recorded in [calls] as `name(args)`. */
internal class FakeDiscoverRepository : DiscoverRepository {
    override val meta = MutableStateFlow<DiscoverMeta?>(null)
    val calls = mutableListOf<String>()

    var rowPages: suspend (rowId: String, page: Int, type: DiscoverMediaType?) -> AppResult<DiscoverPage> =
        { _, _, _ -> AppResult.Success(DiscoverPage(emptyList(), 1, 1)) }
    var liveAnswer: AppResult<DiscoverLive> = AppResult.Success(DiscoverLive(emptyList(), emptyList(), emptyMap()))
    var catalogPages: (page: Int) -> AppResult<DiscoverPage> = { AppResult.Success(DiscoverPage(emptyList(), 1, 1)) }
    var searchPages: (query: String, type: DiscoverMediaType) -> AppResult<DiscoverPage> =
        { _, _ -> AppResult.Success(DiscoverPage(emptyList(), 1, 1)) }
    var genreLists: (DiscoverMediaType) -> AppResult<List<DiscoverGenre>> = { AppResult.Success(emptyList()) }
    var detailsAnswer: suspend (
        DiscoverMediaType,
        Int,
    ) -> AppResult<DiscoverDetails> = { _, _ -> AppResult.Failure(AppError.NotFound("x")) }
    var recommendationsAnswer: AppResult<DiscoverPage> = AppResult.Success(DiscoverPage(emptyList(), 1, 1))

    /** Completed by the test to answer a request or a search again; a fresh one per call. */
    var requestGate: () -> CompletableDeferred<DiscoverRequestOutcome> = {
        CompletableDeferred(DiscoverRequestOutcome.Sent)
    }

    override suspend fun row(
        rowId: String,
        page: Int,
        type: DiscoverMediaType?,
    ): AppResult<DiscoverPage> {
        calls += "row($rowId,$page,${type?.wire})"
        return rowPages(rowId, page, type)
    }

    override suspend fun live(): AppResult<DiscoverLive> {
        calls += "live"
        return liveAnswer
    }

    override suspend fun catalog(
        providerId: Int,
        type: DiscoverMediaType,
        sort: DiscoverSort,
        genre: Int?,
        page: Int,
    ): AppResult<DiscoverPage> {
        calls += "catalog($providerId,${type.wire},${sort.wire},$genre,$page)"
        return catalogPages(page)
    }

    override suspend fun search(
        query: String,
        type: DiscoverMediaType,
        page: Int,
    ): AppResult<DiscoverPage> {
        calls += "search($query,${type.wire},$page)"
        return searchPages(query, type)
    }

    override suspend fun genres(type: DiscoverMediaType): AppResult<List<DiscoverGenre>> {
        calls += "genres(${type.wire})"
        return genreLists(type)
    }

    override suspend fun details(
        type: DiscoverMediaType,
        tmdbId: Int,
    ): AppResult<DiscoverDetails> {
        calls += "details(${type.wire},$tmdbId)"
        return detailsAnswer(type, tmdbId)
    }

    /** `{}` by default: no trailer. */
    var trailerAnswer: suspend (DiscoverMediaType, Int) -> AppResult<String?> =
        { _, _ -> AppResult.Success(null) }

    override suspend fun trailer(
        type: DiscoverMediaType,
        tmdbId: Int,
    ): AppResult<String?> {
        calls += "trailer(${type.wire},$tmdbId)"
        return trailerAnswer(type, tmdbId)
    }

    override suspend fun recommendations(
        type: DiscoverMediaType?,
        owned: Boolean,
    ): AppResult<DiscoverPage> {
        calls += "recommendations(${type?.wire},$owned)"
        return recommendationsAnswer
    }

    override suspend fun request(
        type: DiscoverMediaType,
        tmdbId: Int,
        seasons: List<Int>?,
    ): DiscoverRequestOutcome {
        calls += "request(${type.wire},$tmdbId,$seasons)"
        return requestGate().await()
    }

    override suspend fun searchAgain(
        type: DiscoverMediaType,
        tmdbId: Int,
        seasons: List<Int>?,
    ): DiscoverRequestOutcome {
        calls += "searchAgain(${type.wire},$tmdbId,$seasons)"
        return requestGate().await()
    }
}

internal object Fixtures {
    val top10 = DiscoverRow("top10-8-all", DiscoverRowKind.TOP10, 8, "Streamer One", null)
    val newOne = DiscoverRow("new-8-all", DiscoverRowKind.NEW, 8, "Streamer One", null)
    val newTwo = DiscoverRow("new-9-movie", DiscoverRowKind.NEW, 9, "Streamer Two", DiscoverMediaType.MOVIE)
    val newTv = DiscoverRow("new-9-tv", DiscoverRowKind.NEW, 9, "Streamer Two", DiscoverMediaType.TV)
    val recentOne = DiscoverRow("recent-8-all", DiscoverRowKind.RECENT, 8, "Streamer One", null)

    fun meta(
        rows: List<DiscoverRow> = listOf(top10, newOne, newTwo, newTv, recentOne),
        canRequest: Boolean = true,
        recommendations: Boolean = true,
    ) = DiscoverMeta(
        rows = rows,
        services = listOf(DiscoverService(8, "Streamer One", null), DiscoverService(9, "Streamer Two", null)),
        home = DiscoverHome(show = true, position = -1, recommendations = true),
        canRequest = canRequest,
        recommendations = recommendations,
    )

    fun movie(
        tmdbId: Int,
        title: String = "Movie $tmdbId",
    ) = DiscoverItem(tmdbId = tmdbId, mediaType = DiscoverMediaType.MOVIE, title = title, year = 2024)

    fun series(
        tmdbId: Int,
        title: String = "Series $tmdbId",
    ) = DiscoverItem(tmdbId = tmdbId, mediaType = DiscoverMediaType.TV, title = title, year = 2022)

    fun page(
        vararg items: DiscoverItem,
        page: Int = 1,
        totalPages: Int = 1,
    ) = AppResult.Success(DiscoverPage(items.toList(), page, totalPages))
}
