package dev.jellyboost.feature.discover

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.map
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverGenre
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverMeta
import dev.jellyboost.core.common.discover.DiscoverPage
import dev.jellyboost.core.common.discover.DiscoverRepository
import dev.jellyboost.core.common.discover.DiscoverRow
import dev.jellyboost.core.common.discover.DiscoverService
import dev.jellyboost.core.common.discover.DiscoverSort
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import javax.inject.Inject

/** A configured row's first page, keyed by row and media type. */
internal sealed interface RowState {
    data object Loading : RowState

    data class Loaded(
        val page: DiscoverPage,
    ) : RowState

    /** Drawn as nothing, like an empty row: one service that does not answer must not break the page. */
    data object Failed : RowState
}

internal data class RowKey(
    val rowId: String,
    val type: DiscoverMediaType,
)

/** A configured row as drawn: placeholders while it loads, its titles once it has them, nothing otherwise. */
@Immutable
internal data class FeedRowUi(
    val row: DiscoverRow,
    val loading: Boolean,
    val items: List<DiscoverItem>,
    val week: LocalDate?,
) {
    val hidden: Boolean get() = !loading && items.isEmpty()
}

/**
 * Featured. Until [settled], placeholder rows stand in, so no row appears above the others afterwards and pushes the
 * page under the finger: the live rows, "Recommended for you" and the first configured rows must have answered, or
 * [SETTLE_TIMEOUT_MS] passed.
 */
@Immutable
internal data class FeaturedUi(
    val settled: Boolean,
    val downloading: List<DiscoverItem>,
    val requested: List<DiscoverItem>,
    val forYou: List<DiscoverItem>,
    val rows: List<FeedRowUi>,
) {
    /** No configured row for the media type: "Nothing here yet." */
    val empty: Boolean get() = rows.isEmpty()
}

@Immutable
internal data class ServiceUi(
    val service: DiscoverService,
    val rows: List<FeedRowUi>,
    val genres: List<DiscoverGenre>,
    val activeGenre: Int?,
    val sort: DiscoverSort,
)

/** A row's See all: its title and Top 10 week; the grid itself is [DiscoverViewModel.seeAllItems]. */
@Immutable
internal data class SeeAllUi(
    val row: DiscoverRow,
    val week: LocalDate?,
)

/** The page as drawn, `null` fields for the parts not on screen. */
@Immutable
internal data class DiscoverScreenUi(
    val type: DiscoverMediaType,
    val services: List<DiscoverService>,
    val selectedService: Int?,
    val featured: FeaturedUi?,
    val service: ServiceUi?,
    val seeAll: SeeAllUi?,
    /** The See all row no longer exists. */
    val seeAllGone: Boolean,
)

/**
 * The Discover destination: Movies | Series (remembered), Featured or one service, rows, See all and the catalogue
 * (Paging 3), the title sheet, and the live status polled every 30 s while the screen is resumed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
internal class DiscoverViewModel
    @Inject
    constructor(
        private val repository: DiscoverRepository,
        private val typePreference: DiscoverTypePreference,
        private val launcher: DiscoverLaunch,
        clock: ElapsedClock,
        private val savedStateHandle: SavedStateHandle,
    ) : ViewModel() {
        val meta: StateFlow<DiscoverMeta?> = repository.meta

        private val mutableView =
            MutableStateFlow(
                DiscoverView(
                    type = savedStateHandle.get<String>(KEY_TYPE)?.let(::mediaTypeOf) ?: typePreference.read(),
                    service = savedStateHandle.get<Int>(KEY_SERVICE),
                ),
            )
        val view: StateFlow<DiscoverView> = mutableView.asStateFlow()

        val live = DiscoverLiveFeed(repository, viewModelScope, clock)

        val sheet =
            TitleSheetController(
                repository = repository,
                live = live,
                canRequest = meta.map { it?.canRequest == true }.stateIn(viewModelScope, SharingStarted.Eagerly, false),
                scope = viewModelScope,
            )

        private val rowStates = MutableStateFlow<Map<RowKey, RowState>>(emptyMap())
        private val recommendationStates = MutableStateFlow<Map<DiscoverMediaType, RowState>>(emptyMap())
        private val genreLists = MutableStateFlow<Map<DiscoverMediaType, List<DiscoverGenre>>>(emptyMap())
        private val timedOut = MutableStateFlow(false)

        val ui: StateFlow<DiscoverScreenUi?> =
            combine(
                meta,
                view,
                live.state,
                combine(rowStates, recommendationStates, genreLists, timedOut, ::Loads),
            ) { meta, view, live, loads -> meta?.let { screen(it, view, live, loads) } }
                .distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /** The open service's whole catalogue for the media type, sort and (valid) genre, live status laid over it. */
        val catalogItems: Flow<PagingData<DiscoverItem>> =
            combine(view, genreLists) { view, genres ->
                view.service?.let { service ->
                    val known = genres[view.type]
                    // A genre of the other media type may not exist here; before the genres answer it stands.
                    CatalogKey(
                        service,
                        view.type,
                        view.sort,
                        if (known != null) validGenre(view.genre, known) else view.genre,
                    )
                }
            }.distinctUntilChanged()
                .flatMapLatest { key ->
                    key?.let {
                        Pager(DiscoverPagingSource.Config) {
                            DiscoverPagingSource { page ->
                                repository.catalog(it.service, it.type, it.sort, it.genre, page)
                            }
                        }.flow.startingEmpty()
                    } ?: flowOf(PagingData.empty())
                }.cachedIn(viewModelScope)
                .withLive()

        /**
         * A new key starts from an empty list: the grid's presenter keeps the previous key's titles until the new first
         * page lands, so a slow or failed first page would leave another service's catalogue under this one's chips.
         */
        private fun Flow<PagingData<DiscoverItem>>.startingEmpty(): Flow<PagingData<DiscoverItem>> =
            onStart { emit(PagingData.empty()) }

        /** The See all row's every page. */
        val seeAllItems: Flow<PagingData<DiscoverItem>> =
            view
                .map { view -> view.seeAll?.let { RowKey(it, view.type) } }
                .distinctUntilChanged()
                .flatMapLatest { key ->
                    key?.let {
                        Pager(DiscoverPagingSource.Config) {
                            DiscoverPagingSource { page -> repository.row(it.rowId, page, it.type) }
                        }.flow.startingEmpty()
                    } ?: flowOf(PagingData.empty())
                }.cachedIn(viewModelScope)
                .withLive()

        /**
         * Rows the screen has drawn. A row still on screen when the media type changes is not drawn anew (its id is
         * the same for both types), so the view's own load asks for it in the new type.
         */
        private val shownRows = mutableSetOf<String>()

        init {
            live.start(meta.map { it != null })
            viewModelScope.launch { loadWhatTheViewNeeds() }
            viewModelScope.launch {
                view.map { it.type }.distinctUntilChanged().collectLatest {
                    timedOut.value = false
                    delay(SETTLE_TIMEOUT_MS)
                    timedOut.value = true
                }
            }
            viewModelScope.launch {
                // Each launch is taken once: a later meta emission (offline and back) must not replay it.
                launcher.service.filterNotNull().collect { service ->
                    val meta = meta.filterNotNull().first()
                    launcher.consume(service)
                    if (meta.services.any { it.providerId == service }) selectService(service)
                }
            }
        }

        fun onResume() = live.onResume()

        fun onPause() = live.onPause()

        fun selectType(type: DiscoverMediaType) {
            if (type == mutableView.value.type) return
            typePreference.write(type)
            setView(mutableView.value.withType(type))
        }

        /** [providerId] `null`: Featured. */
        fun selectService(providerId: Int?) {
            if (providerId == mutableView.value.service && mutableView.value.seeAll == null) return
            setView(mutableView.value.withService(providerId))
        }

        fun selectSort(sort: DiscoverSort) = setView(mutableView.value.withSort(sort))

        fun selectGenre(genre: Int?) = setView(mutableView.value.withGenre(genre))

        fun openSeeAll(rowId: String) = setView(mutableView.value.withSeeAll(rowId))

        fun closeSeeAll() = setView(mutableView.value.withSeeAll(null))

        /** A row scrolled into view: its first page is read once per media type. */
        fun onRowShown(rowId: String) {
            shownRows += rowId
            load(RowKey(rowId, mutableView.value.type))
        }

        private fun setView(view: DiscoverView) {
            mutableView.value = view
            savedStateHandle[KEY_TYPE] = view.type.wire
            savedStateHandle[KEY_SERVICE] = view.service
        }

        /** The first rows of the page, its recommendations and its genres, as the view and the setup change. */
        private suspend fun loadWhatTheViewNeeds() {
            combine(meta.filterNotNull(), view) { meta, view -> meta to view }.collect { (meta, view) ->
                val service = view.service?.takeIf { id -> meta.services.any { it.providerId == id } }
                if (service == null) {
                    val rows = featuredRows(meta.rows, view.type)
                    rows.take(EAGER_ROWS).forEach { load(RowKey(it.id, view.type)) }
                    rows.filter { it.id in shownRows }.forEach { load(RowKey(it.id, view.type)) }
                    if (meta.recommendations) loadRecommendations(view.type)
                } else {
                    val rows = serviceRows(meta.rows, view.type, service)
                    rows.take(EAGER_SERVICE_ROWS).forEach { load(RowKey(it.id, view.type)) }
                    rows.filter { it.id in shownRows }.forEach { load(RowKey(it.id, view.type)) }
                    loadGenres(view.type)
                }
            }
        }

        private fun load(key: RowKey) {
            var claimed = false
            rowStates.update { states ->
                if (states[key] != null && states[key] != RowState.Failed) {
                    states
                } else {
                    claimed = true
                    states + (key to RowState.Loading)
                }
            }
            if (!claimed) return
            viewModelScope.launch {
                val state =
                    when (val result = repository.row(key.rowId, 1, key.type)) {
                        is AppResult.Success -> RowState.Loaded(result.value)
                        is AppResult.Failure -> RowState.Failed
                    }
                rowStates.update { it + (key to state) }
            }
        }

        private fun loadRecommendations(type: DiscoverMediaType) {
            var claimed = false
            recommendationStates.update { states ->
                if (states[type] != null) {
                    states
                } else {
                    claimed = true
                    states + (type to RowState.Loading)
                }
            }
            if (!claimed) return
            viewModelScope.launch {
                val state =
                    when (val result = repository.recommendations(type, owned = false)) {
                        is AppResult.Success -> RowState.Loaded(result.value)
                        is AppResult.Failure -> RowState.Failed
                    }
                recommendationStates.update { it + (type to state) }
            }
        }

        private fun loadGenres(type: DiscoverMediaType) {
            if (genreLists.value[type] != null) return
            viewModelScope.launch {
                (repository.genres(type) as? AppResult.Success)?.value?.let { genres ->
                    genreLists.update { it + (type to genres.sortedBy { genre -> genre.name.lowercase() }) }
                }
            }
        }

        private fun screen(
            meta: DiscoverMeta,
            view: DiscoverView,
            live: LiveState,
            loads: Loads,
        ): DiscoverScreenUi {
            val service = view.service?.let { id -> meta.services.firstOrNull { it.providerId == id } }
            val seeAllRow = view.seeAll?.let { id -> meta.rows.firstOrNull { it.id == id } }
            return DiscoverScreenUi(
                type = view.type,
                services = meta.services,
                selectedService = service?.providerId,
                featured = if (service == null && view.seeAll == null) featured(meta, view.type, live, loads) else null,
                service =
                    if (service != null && view.seeAll == null) {
                        val genres = loads.genres[view.type]
                        ServiceUi(
                            service = service,
                            rows =
                                serviceRows(
                                    meta.rows,
                                    view.type,
                                    service.providerId,
                                ).map { feedRow(it, view.type, live, loads) },
                            genres = genres.orEmpty(),
                            activeGenre = if (genres != null) validGenre(view.genre, genres) else view.genre,
                            sort = view.sort,
                        )
                    } else {
                        null
                    },
                seeAll =
                    seeAllRow?.let {
                        SeeAllUi(it, (loads.rows[RowKey(it.id, view.type)] as? RowState.Loaded)?.page?.week)
                    },
                seeAllGone = view.seeAll != null && seeAllRow == null,
            )
        }

        private fun featured(
            meta: DiscoverMeta,
            type: DiscoverMediaType,
            live: LiveState,
            loads: Loads,
        ): FeaturedUi {
            val rows = featuredRows(meta.rows, type)
            val recommendations = if (meta.recommendations) loads.recommendations[type] ?: RowState.Loading else null
            val settled =
                loads.timedOut ||
                    (
                        live.snapshot != null &&
                            recommendations != RowState.Loading &&
                            rows.take(EAGER_ROWS).all {
                                loads.rows[RowKey(it.id, type)].let { s ->
                                    s != null &&
                                        s != RowState.Loading
                                }
                            }
                    )
            return FeaturedUi(
                settled = settled,
                downloading =
                    live.snapshot
                        ?.downloadItems
                        .orEmpty()
                        .filter { it.mediaType == type },
                requested =
                    live.snapshot
                        ?.requestItems
                        .orEmpty()
                        .filter { it.mediaType == type },
                forYou =
                    (recommendations as? RowState.Loaded)
                        ?.page
                        ?.items
                        .orEmpty()
                        .map(live::apply),
                rows = rows.map { feedRow(it, type, live, loads) },
            )
        }

        private fun feedRow(
            row: DiscoverRow,
            type: DiscoverMediaType,
            live: LiveState,
            loads: Loads,
        ): FeedRowUi {
            val state = loads.rows[RowKey(row.id, type)]
            val page = (state as? RowState.Loaded)?.page
            return FeedRowUi(
                row = row,
                loading = state == null || state == RowState.Loading,
                items = page?.items.orEmpty().map(live::apply),
                week = page?.week,
            )
        }

        private fun Flow<PagingData<DiscoverItem>>.withLive(): Flow<PagingData<DiscoverItem>> =
            combine(this, live.state) { data, live -> data.map(live::apply) }

        private data class Loads(
            val rows: Map<RowKey, RowState>,
            val recommendations: Map<DiscoverMediaType, RowState>,
            val genres: Map<DiscoverMediaType, List<DiscoverGenre>>,
            val timedOut: Boolean,
        )

        private data class CatalogKey(
            val service: Int,
            val type: DiscoverMediaType,
            val sort: DiscoverSort,
            val genre: Int?,
        )

        companion object {
            /** How many rows load at once at the top of Featured; the rest load as they scroll into view. */
            const val EAGER_ROWS = 3
            const val EAGER_SERVICE_ROWS = 2

            /** Past this, Featured is drawn even if a top row has not answered (a slow service). */
            const val SETTLE_TIMEOUT_MS = 4_000L
            private const val KEY_TYPE = "discover.type"
            private const val KEY_SERVICE = "discover.service"

            private fun mediaTypeOf(wire: String): DiscoverMediaType? =
                DiscoverMediaType.entries.firstOrNull {
                    it.wire ==
                        wire
                }
        }
    }
