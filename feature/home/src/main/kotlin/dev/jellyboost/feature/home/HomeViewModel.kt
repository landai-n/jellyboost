package dev.jellyboost.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverRepository
import dev.jellyboost.core.common.getOrNull
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.core.common.model.HomeSectionType
import dev.jellyboost.core.common.model.ItemQuery
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.model.LibraryView
import dev.jellyboost.core.common.model.UserData
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.ui.error.AppErrorCopy
import dev.jellyboost.core.ui.error.toUiText
import dev.jellyboost.core.ui.prune.PruneMessage
import dev.jellyboost.core.ui.text.UiText
import dev.jellyboost.data.ConnectivityRefresher
import dev.jellyboost.data.JellyfinRepository
import dev.jellyboost.data.downloads.DownloadRepository
import dev.jellyboost.data.downloads.observeBadgeStates
import dev.jellyboost.data.homelayout.HomeLayoutRepository
import dev.jellyboost.data.reloadOnChange
import dev.jellyboost.data.userdata.UserDataEventBus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import dev.jellyboost.core.ui.R as CoreUiR

/**
 * Failure policy: only a failing `getUserViews` produces an error screen — without libraries there
 * is nothing to render. An individual row that fails is left empty, matching jellyfin-web.
 */
@HiltViewModel
class HomeViewModel
    // Each is a separate source the page draws from; bundling them would only rename the list.
    @Suppress("LongParameterList")
    @Inject
    constructor(
        private val repository: JellyfinRepository,
        private val homeLayout: HomeLayoutRepository,
        private val userDataEvents: UserDataEventBus,
        private val downloads: DownloadRepository,
        private val connectivityRefresher: ConnectivityRefresher,
        prune: PruneRepository,
        private val discover: DiscoverRepository,
    ) : ViewModel() {
        private val _uiState = MutableStateFlow(HomeUiState())

        val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

        /** The leaving row's state and taps; the screen calls it directly. */
        internal val leaving = HomeLeaving(prune, repository, viewModelScope)

        /** Kept out of [uiState]: the row changes on its own clock (keeps, countdowns), not on a load. */
        val leavingRow: StateFlow<HomeLeavingRow> = leaving.row

        val leavingMessage: StateFlow<PruneMessage?> = leaving.actions.message

        /** Last download-state map seen, re-applied whenever a load replaces the rows. */
        private var downloadStates: Map<String, DownloadState> = emptyMap()

        /**
         * The newest user data this app itself published, per item, since the last full load.
         * Re-applied over anything the membership refresh fetches, so a read that overtakes its own
         * write cannot resurrect what the user just changed. Only touched from `viewModelScope`.
         */
        private val knownUserData = mutableMapOf<String, UserData>()

        /**
         * Items the resume rows did not show when a synced change of theirs already queued a membership refresh,
         * since the last full load. Only touched from `viewModelScope`.
         */
        private val unshownAlreadyAsked = mutableSetOf<String>()

        private val membershipRefreshRequests =
            MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        /** Bumped by [refresh]: "Recommended for you" is asked again with the rest of the page. */
        private val discoverReloads = MutableStateFlow(0)

        init {
            load(isRefresh = false)
            observeUserDataChanges()
            observeSyncedPlayStates()
            observeMembershipRefreshRequests()
            observeDownloadStates()
            observeConnectivityChanges()
            observeDiscover()
            leaving.start()
        }

        /**
         * Discover's home rows. `play` and a stock server have no Discover ([DiscoverRepository.meta] stays `null`), so
         * nothing is drawn and nothing asked. A failed "Recommended for you" keeps what it showed.
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        private fun observeDiscover() {
            viewModelScope.launch {
                combine(discover.meta, discoverReloads) { meta, _ -> meta }.collectLatest { meta ->
                    if (meta == null) {
                        _uiState.update { it.copy(discover = null) }
                        return@collectLatest
                    }
                    val home = meta.home
                    val tiles = home.show && meta.services.isNotEmpty()
                    if (!tiles && !home.recommendations) {
                        _uiState.update { it.copy(discover = null) }
                        return@collectLatest
                    }
                    _uiState.update { state ->
                        state.copy(
                            discover =
                                HomeDiscover(
                                    position = home.position,
                                    recommended =
                                        state.discover
                                            ?.recommended
                                            .orEmpty()
                                            .takeIf { home.recommendations }
                                            .orEmpty(),
                                    tiles = tiles,
                                ),
                        )
                    }
                    if (home.recommendations) {
                        val items = fetchRecommended() ?: return@collectLatest
                        _uiState.update { state -> state.copy(discover = state.discover?.copy(recommended = items)) }
                    }
                }
            }
        }

        /** `null` when either call failed. */
        private suspend fun fetchRecommended(): List<JellyfinItem>? {
            val page = discover.recommendations(type = null, owned = true).getOrNull() ?: return null
            val ids =
                page.items
                    .mapNotNull { it.jellyfinId }
                    .distinct()
                    .take(ItemQuery.DEFAULT_PAGE_SIZE)
            return if (ids.isEmpty()) emptyList() else libraryItemsInOrder(ids)
        }

        private suspend fun libraryItemsInOrder(ids: List<String>): List<JellyfinItem>? {
            val items = repository.getItems(ItemQuery(ids = ids, limit = ids.size)).getOrNull() ?: return null
            val order = ids.withIndex().associate { (index, id) -> id.normalizedId() to index }
            return items.sortedBy { order[it.id.normalizedId()] ?: Int.MAX_VALUE }
        }

        /** Jellyfin ids compare without dashes and case: the two spellings the server writes. */
        private fun String.normalizedId(): String = filter { it != '-' }.map(Char::lowercaseChar).joinToString("")

        private fun observeConnectivityChanges() {
            connectivityRefresher.reloadOnChange(viewModelScope) { refresh() }
        }

        private fun observeDownloadStates() {
            viewModelScope.launch {
                downloads.observeBadgeStates(screen = "home").collect { states ->
                    downloadStates = states
                    _uiState.update { it.withDownloadStates(states) }
                }
            }
        }

        /** A patch is never a refetch: the rows change in place, in the frame the write lands. */
        private fun observeUserDataChanges() {
            viewModelScope.launch {
                userDataEvents.changes.collect { change ->
                    knownUserData[change.itemId] = change.userData
                    _uiState.update { it.withUserData(change.itemId, change.userData) }
                }
            }
        }

        /**
         * What a patch cannot express — which episode replaces a watched one in *Next up*, an item returning
         * after being un-marked, *Mark watched* on a series whose id no row contains, the first position of an
         * item the resume rows do not show yet (*Latest* or *Next up* may) — queues a debounced
         * [refreshMembershipRows] pass, once the server holds the change: before that, the rows it would fetch are
         * still the old ones. A position on an item the resume rows show, or on one already asked about, does
         * not: `PlaybackReporter` writes one every five seconds, which would turn the debounce into a poll for the
         * length of a film.
         */
        private fun observeSyncedPlayStates() {
            viewModelScope.launch {
                userDataEvents.synced.collect { synced ->
                    val unshown = (synced.playedItemIds + synced.positionItemIds).filterNot(::inResumeRows)
                    val newlyUnshown = unshown.filter { unshownAlreadyAsked.add(it) }
                    if (synced.playedItemIds.isNotEmpty() || newlyUnshown.isNotEmpty()) {
                        membershipRefreshRequests.tryEmit(Unit)
                    }
                }
            }
        }

        private fun inResumeRows(itemId: String): Boolean =
            with(_uiState.value) { resume.any { it.id == itemId } || resumeAudio.any { it.id == itemId } }

        /**
         * Silent by design: no spinner, no `isRefreshing`, no error state. It runs because the user
         * toggled something elsewhere, so a failure must leave the screen exactly as it was.
         */
        @OptIn(FlowPreview::class)
        private fun observeMembershipRefreshRequests() {
            viewModelScope.launch {
                membershipRefreshRequests
                    .debounce(MEMBERSHIP_REFRESH_DEBOUNCE_MS)
                    .collect { refreshMembershipRows() }
            }
        }

        private suspend fun refreshMembershipRows() {
            // Offline the rows come from Room and the patch above is the whole update.
            if (!connectivityRefresher.isOnline) return

            // A row the layout does not include costs no request here either.
            val sections = _uiState.value.sections
            val wantsResume = HomeSectionType.RESUME in sections
            val wantsNextUp = HomeSectionType.NEXT_UP in sections
            val wantsResumeAudio = HomeSectionType.RESUME_AUDIO in sections
            if (!wantsResume && !wantsNextUp && !wantsResumeAudio) return

            val (resume, nextUp, resumeAudio) =
                coroutineScope {
                    val resumeCall = async { if (wantsResume) repository.getResumeItems() else null }
                    val nextUpCall = async { if (wantsNextUp) repository.getNextUp() else null }
                    val resumeAudioCall = async { if (wantsResumeAudio) repository.getResumeAudioItems() else null }
                    Triple(resumeCall.await(), nextUpCall.await(), resumeAudioCall.await())
                }

            _uiState.update { state ->
                state
                    .copy(
                        // A row whose call failed keeps what it had: one flaky request must not
                        // empty a shelf the user is looking at.
                        resume = resume?.getOrNull()?.mergeLocalUserData(knownUserData) ?: state.resume,
                        nextUp = nextUp?.getOrNull()?.mergeLocalUserData(knownUserData) ?: state.nextUp,
                        resumeAudio =
                            resumeAudio?.getOrNull()?.mergeLocalUserData(knownUserData) ?: state.resumeAudio,
                    ).withDownloadStates(downloadStates)
            }
        }

        fun refresh() {
            load(isRefresh = true)
            discoverReloads.update { it + 1 }
            leaving.refresh()
        }

        private fun load(isRefresh: Boolean) {
            // A deliberate reload asks for the server's answer, so the local overrides stop
            // applying; anything still unsynced comes back on the bus when `UserDataSyncer` resolves.
            knownUserData.clear()
            unshownAlreadyAsked.clear()
            viewModelScope.launch {
                _uiState.update {
                    it.copy(isLoading = !isRefresh, isRefreshing = isRefresh, errorMessage = null)
                }

                // Cannot fail. Never resolved on a timer: a full load is the whole freshness story.
                val layout = homeLayout.getHomeLayout()
                val sections = layout.sections
                _uiState.update { it.copy(slots = layout.slots) }

                if (LIBRARY_BACKED_SECTIONS.none { it in sections }) {
                    // Skipping `getUserViews` also skips the only call that can produce an error screen.
                    emitRows(sections, libraries = emptyList())
                    return@launch
                }

                when (val views = repository.getUserViews()) {
                    is AppResult.Failure ->
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                sections = sections,
                                errorMessage = views.error.toMessage(),
                            )
                        }

                    is AppResult.Success -> emitRows(sections, views.value)
                }
            }
        }

        private suspend fun emitRows(
            sections: List<HomeSectionType>,
            libraries: List<LibraryView>,
        ) {
            val rows = fetchRows(sections, libraries)
            _uiState.update {
                it
                    .copy(
                        isLoading = false,
                        isRefreshing = false,
                        sections = sections,
                        libraries = rows.libraries,
                        // Anything toggled while the fetch was in flight still wins: the load
                        // cleared the overrides before starting, so only those changes are left.
                        resume = rows.resume.mergeLocalUserData(knownUserData),
                        nextUp = rows.nextUp.mergeLocalUserData(knownUserData),
                        resumeAudio = rows.resumeAudio.mergeLocalUserData(knownUserData),
                        latest = rows.latest,
                        errorMessage = null,
                    ).withDownloadStates(downloadStates)
            }
        }

        private suspend fun fetchRows(
            sections: List<HomeSectionType>,
            libraries: List<LibraryView>,
        ): Rows =
            coroutineScope {
                val wantsLatest = HomeSectionType.LATEST_MEDIA in sections
                val resume =
                    async {
                        if (HomeSectionType.RESUME in sections) {
                            repository.getResumeItems().getOrNull().orEmpty()
                        } else {
                            emptyList()
                        }
                    }
                val nextUp =
                    async {
                        if (HomeSectionType.NEXT_UP in sections) {
                            repository.getNextUp().getOrNull().orEmpty()
                        } else {
                            emptyList()
                        }
                    }
                val resumeAudio =
                    async {
                        if (HomeSectionType.RESUME_AUDIO in sections) {
                            repository.getResumeAudioItems().getOrNull().orEmpty()
                        } else {
                            emptyList()
                        }
                    }
                val latest =
                    if (wantsLatest) {
                        libraries
                            .map { library -> async { library to repository.getLatestMedia(library.id) } }
                            .awaitAll()
                    } else {
                        emptyList()
                    }

                Rows(
                    // A *Latest* call that succeeded empty means the library is empty — offline,
                    // every library with no downloads, since `getUserViews` answers from the full
                    // cached list. A library whose call *failed* is kept: flakiness must not delete
                    // a card. With *Latest* hidden there is nothing to filter by at all.
                    libraries =
                        if (wantsLatest) {
                            latest.filterNot { (_, items) -> items.isKnownEmpty() }.map { it.first }
                        } else {
                            libraries
                        },
                    resume = resume.await(),
                    nextUp = nextUp.await(),
                    resumeAudio = resumeAudio.await(),
                    latest =
                        latest.mapNotNull { (library, result) ->
                            result
                                .getOrNull()
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { LatestSection(library, it) }
                        },
                )
            }

        /** `true` only when the server (or Room) answered, and answered with nothing. */
        private fun AppResult<List<JellyfinItem>>.isKnownEmpty(): Boolean = this is AppResult.Success && value.isEmpty()

        private data class Rows(
            val libraries: List<LibraryView>,
            val resume: List<JellyfinItem>,
            val nextUp: List<JellyfinItem>,
            val resumeAudio: List<JellyfinItem>,
            val latest: List<LatestSection>,
        )

        private companion object {
            /** The sections that need `getUserViews`. */
            val LIBRARY_BACKED_SECTIONS =
                setOf(
                    HomeSectionType.SMALL_LIBRARY_TILES,
                    HomeSectionType.LIBRARY_BUTTONS,
                    HomeSectionType.LATEST_MEDIA,
                )

            /**
             * Long enough for two jobs: collapsing a per-episode burst into one pair of requests,
             * and giving the write time to reach the server — `UserDataRepositoryImpl` publishes on
             * the bus *before* it pushes, so a read fired immediately races its own write.
             */
            const val MEMBERSHIP_REFRESH_DEBOUNCE_MS = 1_500L
        }
    }

/** Home asks for the user's *views*, so a 404 here is a missing library, not a missing title. */
internal val HomeErrorCopy =
    AppErrorCopy(
        unknown = R.string.home_error_unknown,
        notFound = CoreUiR.string.error_not_found_library,
    )

internal fun AppError.toMessage(): UiText = toUiText(HomeErrorCopy)
