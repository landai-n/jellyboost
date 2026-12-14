package dev.jellyboost.feature.discover

import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import dev.jellyboost.core.common.AppErrorException
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverPage

/**
 * A grid of titles read a page at a time (a row's See all, a service's catalogue), next page while the last one
 * says there is more. A title a later page repeats is left out: the first occurrence wins.
 */
internal class DiscoverPagingSource(
    private val load: suspend (page: Int) -> AppResult<DiscoverPage>,
) : PagingSource<Int, DiscoverItem>() {
    private val seen = mutableSetOf<String>()

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, DiscoverItem> {
        val page = params.key ?: 1
        return when (val result = load(page)) {
            is AppResult.Success ->
                LoadResult.Page(
                    data = result.value.items.distinctTitles(seen),
                    prevKey = null,
                    nextKey = result.value.nextPage,
                )
            is AppResult.Failure -> LoadResult.Error(AppErrorException(result.error))
        }
    }

    /** Always from the first page: the pages are not stable enough to resume in the middle. */
    override fun getRefreshKey(state: PagingState<Int, DiscoverItem>): Int? = null

    companion object {
        /** The server's page is 20 titles; the grid asks for the next while two rows of posters are left. */
        val Config =
            PagingConfig(pageSize = 20, prefetchDistance = 10, enablePlaceholders = false, initialLoadSize = 20)
    }
}
