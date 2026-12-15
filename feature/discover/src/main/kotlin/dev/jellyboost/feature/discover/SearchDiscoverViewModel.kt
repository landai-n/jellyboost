package dev.jellyboost.feature.discover

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverMeta
import dev.jellyboost.core.common.discover.DiscoverRepository
import dev.jellyboost.core.common.discover.DiscoverStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * Under the library results of Search: "Not in your library", the Discover titles matching (movies and series by
 * popularity, at most [ROW_LENGTH]), then "Request other seasons", the matching series the library has. Both drawn
 * with the live status; empty while Discover is absent or nothing matches.
 */
@Immutable
internal data class SearchDiscoverUi(
    val notInLibrary: List<DiscoverItem> = emptyList(),
    val otherSeasons: List<DiscoverItem> = emptyList(),
) {
    val isEmpty: Boolean get() = notInLibrary.isEmpty() && otherSeasons.isEmpty()
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
internal class SearchDiscoverViewModel
    @Inject
    constructor(
        private val repository: DiscoverRepository,
        clock: ElapsedClock,
    ) : ViewModel() {
        private val query = MutableStateFlow("")
        val meta: StateFlow<DiscoverMeta?> = repository.meta
        val live = DiscoverLiveFeed(repository, viewModelScope, clock)

        val sheet =
            TitleSheetController(
                repository = repository,
                live = live,
                canRequest = meta.map { it?.canRequest == true }.stateIn(viewModelScope, SharingStarted.Eagerly, false),
                scope = viewModelScope,
            )

        private val results: StateFlow<SearchDiscoverUi> =
            combine(meta.map { it != null }.distinctUntilChanged(), query) { on, query ->
                query.trim().takeIf {
                    on &&
                        it.isNotEmpty()
                }
            }.distinctUntilChanged()
                .flatMapLatest { query ->
                    if (query ==
                        null
                    ) {
                        flowOf(SearchDiscoverUi())
                    } else {
                        flow { emit(search(query)) }
                    }
                }.stateIn(viewModelScope, SharingStarted.Eagerly, SearchDiscoverUi())

        val ui: StateFlow<SearchDiscoverUi> =
            combine(results, live.state) { results, live ->
                SearchDiscoverUi(results.notInLibrary.map(live::apply), results.otherSeasons.map(live::apply))
            }.distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.Eagerly, SearchDiscoverUi())

        init {
            live.start(combine(meta, results) { meta, results -> meta != null && !results.isEmpty })
        }

        fun onQuery(text: String) {
            query.value = text
        }

        fun onResume() = live.onResume()

        fun onPause() = live.onPause()

        private suspend fun search(query: String): SearchDiscoverUi =
            coroutineScope {
                val movies = async { repository.search(query, DiscoverMediaType.MOVIE, 1) }
                val series = async { repository.search(query, DiscoverMediaType.TV, 1) }
                val movieItems = (movies.await() as? AppResult.Success)?.value?.items.orEmpty()
                val shows = (series.await() as? AppResult.Success)?.value?.items.orEmpty()
                SearchDiscoverUi(
                    notInLibrary = (movieItems + shows).filter { it.status != DiscoverStatus.AVAILABLE }.byPopularity(),
                    otherSeasons = shows.filter { it.status == DiscoverStatus.AVAILABLE }.byPopularity(),
                )
            }

        private fun List<DiscoverItem>.byPopularity(): List<DiscoverItem> =
            sortedByDescending {
                it.popularity
            }.take(ROW_LENGTH)

        companion object {
            const val ROW_LENGTH = 20
        }
    }
