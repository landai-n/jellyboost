package dev.jellyboost.feature.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.distribution.DistributionFeatures
import dev.jellyboost.core.common.getOrNull
import dev.jellyboost.core.common.missing.MissingRepository
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.prune.PruneRepository
import dev.jellyboost.core.common.releases.ReleasesRepository
import dev.jellyboost.core.common.selection.BatchReport
import dev.jellyboost.core.common.selection.ItemSelection
import dev.jellyboost.core.common.selection.SelectionIntent
import dev.jellyboost.core.common.selection.runSelectionBatch
import dev.jellyboost.core.common.syncplay.SyncPlayGroupHandle
import dev.jellyboost.core.common.syncplay.SyncPlaySession
import dev.jellyboost.core.ui.error.AppErrorCopy
import dev.jellyboost.core.ui.error.toUiText
import dev.jellyboost.core.ui.prune.PruneMessage
import dev.jellyboost.core.ui.text.UiText
import dev.jellyboost.data.ConnectivityRefresher
import dev.jellyboost.data.JellyfinRepository
import dev.jellyboost.data.downloads.DownloadProvenanceRepository
import dev.jellyboost.data.downloads.DownloadRepository
import dev.jellyboost.data.reloadOnChange
import dev.jellyboost.data.userdata.UserDataRepository
import dev.jellyboost.feature.detail.missing.DetailMissing
import dev.jellyboost.feature.detail.missing.MissingMessage
import dev.jellyboost.feature.detail.missing.MissingSubject
import dev.jellyboost.feature.detail.missing.MissingUi
import dev.jellyboost.feature.detail.missing.RealRef
import dev.jellyboost.feature.detail.releases.DetailTracks
import dev.jellyboost.feature.detail.releases.Tracks
import dev.jellyboost.feature.detail.releases.TracksSectionUi
import dev.jellyboost.feature.detail.releases.TracksSubject
import dev.jellyboost.feature.detail.trailer.TrailerPreviewDependencies
import dev.jellyboost.feature.detail.trailer.TrailerProgress
import dev.jellyboost.feature.detail.trailer.TrailerSubject
import dev.jellyboost.feature.detail.trailer.TrailerUi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * The detail path deliberately re-fetches the item in full rather than reusing the lean one a list
 * handed it. Failure policy matches the home screen: only the item itself failing produces an error
 * state; a related row that fails is simply absent.
 *
 * With an owner server on the route (another server's download) the page is read from that server's
 * rows on this device and nothing else: no request to the signed-in server, no download enqueue, no
 * SyncPlay, no leaving panel. Watched and favourite are written locally for the account that downloaded
 * the item ([UserDataRepository.writeForDownloadOwner]); removing the download is the other action left.
 */
@HiltViewModel
@Suppress("TooManyFunctions") // The page's own actions; its sections' live in their delegates.
class ItemDetailViewModel
    @Suppress("LongParameterList")
    @Inject
    constructor(
        private val repository: JellyfinRepository,
        private val userDataRepository: UserDataRepository,
        private val downloads: DownloadRepository,
        private val connectivityRefresher: ConnectivityRefresher,
        private val syncPlaySession: SyncPlaySession,
        savedStateHandle: SavedStateHandle,
        prune: PruneRepository,
        localCopies: JellyfinRepository.LocalCopies,
        private val provenance: DownloadProvenanceRepository,
        releases: ReleasesRepository,
        missingRepository: MissingRepository,
        distribution: DistributionFeatures,
        trailers: TrailerPreviewDependencies,
    ) : ViewModel() {
        /** Navigation stores a type-safe route's arguments under its property names. */
        private val itemId: String =
            requireNotNull(savedStateHandle.get<String>(ARG_ITEM_ID)) {
                "ItemDetail route is missing its '$ARG_ITEM_ID' argument"
            }

        private val ownerServerId: String? = savedStateHandle.get<String>(ARG_SERVER_ID)

        private val isForeign: Boolean = ownerServerId != null

        private val reads: JellyfinRepository = ownerServerId?.let(localCopies::of) ?: repository

        private val _uiState = MutableStateFlow(ItemDetailUiState(ownerServerId = ownerServerId))

        /** Not injectable: three of its four collaborators are this instance's own. */
        private val downloadsDelegate =
            DetailDownloadsDelegate(
                downloads = downloads,
                state = _uiState,
                itemId = itemId,
                scope = viewModelScope,
                ownerServerId = ownerServerId,
            )

        /** Stateless, and both its collaborators are already this ViewModel's — so built, not injected. */
        private val playLauncher = VideoPlayLauncher(repository, syncPlaySession)

        val uiState: StateFlow<ItemDetailUiState> = _uiState.asStateFlow()

        /**
         * The leaving panel and keep-forever toggle; the screen calls it directly. Never fed another
         * server's title.
         */
        internal val leaving =
            DetailLeaving(prune, if (isForeign) flowOf(null) else _uiState.map { it.item }, viewModelScope)

        /** Its own flow: a countdown or a keep must not recompose the page with the download progress. */
        val leavingUi: StateFlow<DetailLeavingUi> = leaving.ui

        val leavingMessage: StateFlow<PruneMessage?> = leaving.actions.message

        /** "Audio and subtitles": the file's own languages, and the better version offer where there is one. */
        internal val tracks =
            DetailTracks(
                releases = releases,
                distribution = distribution,
                subject = _uiState.map { it.tracksSubject(isForeign) }.distinctUntilChanged(),
                scope = viewModelScope,
                onMessage = { _uiState.update { it.copy(userMessage = UserMessage.BetterVersionSearching) } },
                onUpdated = { load(isRefresh = true) },
            )

        /** Its own flow, like [leavingUi]: a 3 s poll must not recompose the page with the download progress. */
        internal val tracksUi: StateFlow<TracksSectionUi> = tracks.ui

        /** Seasons and episodes the library does not have, slotted among the real ones. */
        internal val missing =
            DetailMissing(
                repository = missingRepository,
                distribution = distribution,
                subject = _uiState.map { it.missingSubject(isForeign) }.distinctUntilChanged(),
                scope = viewModelScope,
                onMessage = { message -> _uiState.update { it.copy(userMessage = message.toUserMessage()) } },
                onArrived = { load(isRefresh = true) },
            )

        internal val missingUi: StateFlow<MissingUi> = missing.ui

        /** The hero's trailer preview; the screen reports the page's lifecycle and the hero's place to it. */
        internal val trailer =
            trailers.trailer(
                subject = _uiState.map { state -> state.item?.let { TrailerSubject(it.id, it.type, isForeign) } },
                scope = viewModelScope,
            )

        /** Its own flows, like [leavingUi]; [trailerProgress] ticks while the trailer plays. */
        internal val trailerUi: StateFlow<TrailerUi> = trailer.ui

        internal val trailerProgress: StateFlow<TrailerProgress> = trailer.progress

        private val _selection = MutableStateFlow(ItemSelection())

        /**
         * Episode rows only (docs/features/batch-selection.md). Kept out of [uiState] so a row
         * reading it is not also subscribed to download progress this page re-emits several times a
         * second.
         */
        val selection: StateFlow<ItemSelection> = _selection.asStateFlow()

        /**
         * Kept out of [uiState] for the same reason [selection] is. It also holds the whole feature's
         * SyncPlay dependency to one `:core:common` interface — `:feature:*` never sees `:player`.
         */
        val activeGroup: StateFlow<SyncPlayGroupHandle?> get() = syncPlaySession.activeGroup

        private val playRequestChannel = Channel<PlayRequest>(Channel.BUFFERED)

        /**
         * **Solo** plays only. In a group nothing is emitted here at all: the player is opened by
         * the server's answer, through `SyncPlayController.launchRequests`.
         */
        val playRequests: Flow<PlayRequest> = playRequestChannel.receiveAsFlow()

        init {
            load(isRefresh = false)
            downloadsDelegate.start()
            if (isForeign) {
                observeOwner()
            } else {
                observeUserDataChanges()
                observeConnectivityChanges()
                leaving.start()
                tracks.start()
                missing.start()
                trailer.start()
            }
        }

        override fun onCleared() {
            trailer.close()
        }

        /** The page coming back to the screen. */
        fun onScreenStart() {
            if (!isForeign) leaving.onStart()
        }

        /**
         * Both directions matter: offline, `getItem` answers with an `available = false` placeholder,
         * and the page has to swap between that and the real one without the user backing out.
         */
        private fun observeConnectivityChanges() {
            connectivityRefresher.reloadOnChange(viewModelScope) { refresh() }
        }

        fun refresh() {
            load(isRefresh = true)
            if (!isForeign) {
                leaving.refresh()
                tracks.refresh()
                missing.refresh()
            }
        }

        fun toggleWatched() {
            val item = _uiState.value.item ?: return
            if (isForeign) return writeForOwner(item, UserDataRepository.Write.Played(!item.userData.played))
            viewModelScope.launch {
                _uiState.report(
                    userDataRepository.setPlayed(item.id, !item.userData.played),
                    UserMessage.UserDataWriteFailed,
                )
            }
        }

        fun toggleFavorite() {
            val item = _uiState.value.item ?: return
            if (isForeign) return writeForOwner(item, UserDataRepository.Write.Favorite(!item.userData.isFavorite))
            viewModelScope.launch {
                _uiState.report(
                    userDataRepository.setFavorite(item.id, !item.userData.isFavorite),
                    UserMessage.UserDataWriteFailed,
                )
            }
        }

        /** Patched from the write's own answer, since a foreign page does not follow the change feed. */
        private fun writeForOwner(
            item: JellyfinItem,
            write: UserDataRepository.Write,
        ) {
            val owner = ownerServerId ?: return
            if (!_uiState.value.offersWatchState) return
            viewModelScope.launch {
                val result = userDataRepository.writeForDownloadOwner(owner, item.id, write)
                if (result is AppResult.Success) _uiState.update { it.withUserData(item.id, result.value) }
                _uiState.report(result, UserMessage.UserDataWriteFailed)
            }
        }

        /**
         * The owner's writes and its server's name. The player's last write for the owner lands after this page is
         * back on screen (its stop is reported as the player is torn down), so the page follows the writes rather
         * than re-reading on return.
         */
        private fun observeOwner() {
            val owner = ownerServerId ?: return
            viewModelScope.launch {
                userDataRepository.downloadOwnerChanges(owner).collect { change ->
                    _uiState.update { it.withUserData(change.itemId, change.userData) }
                }
            }
            viewModelScope.launch {
                provenance
                    .observe()
                    .map { servers -> servers.nameOf(owner) }
                    .distinctUntilChanged()
                    .catch { error ->
                        Timber.w(error, "The server-name flow failed; the delete dialog names no server")
                        emit(null)
                    }.collect { name -> _uiState.update { it.copy(ownerServerName = name) } }
            }
        }

        fun onDownloadClick() = downloadsDelegate.onDownloadClick()

        fun confirmDeleteDownload() = downloadsDelegate.confirmDeleteDownload()

        fun dismissDeleteConfirmation() = downloadsDelegate.dismissDeleteConfirmation()

        /**
         * Unlike the library grid, the selection is *not* dropped on a reload — [emitDetail] keeps
         * whatever episodes came back — because a reload here is a background connectivity refresh,
         * not something the user asked for (docs/features/batch-selection.md).
         */
        fun onSelection(intent: SelectionIntent) {
            if (isForeign) return
            val ids = _selection.value.ids.toList()
            // Read before the `when` clears it: a Run acts on what was selected when it was tapped.
            val action = (intent as? SelectionIntent.Run)?.action

            when (intent) {
                is SelectionIntent.Toggle -> _selection.update { it.toggled(intent.itemId) }
                is SelectionIntent.SelectAll ->
                    _selection.update { it.selecting(_uiState.value.episodes.map(JellyfinItem::id)) }

                // Selection mode must end *before* the work starts: a batch takes a while, and a bar
                // left up over a live list invites a second tap on the same selection.
                is SelectionIntent.Clear, is SelectionIntent.Run -> _selection.update { it.cleared() }
            }

            if (action == null || ids.isEmpty()) return
            viewModelScope.launch {
                val outcome =
                    runSelectionBatch(
                        action = action,
                        ids = ids,
                        downloadStates = downloadsDelegate.states,
                        setPlayed = userDataRepository::setPlayed,
                        enqueue = downloads::enqueue,
                    )
                _uiState.update { it.copy(userMessage = UserMessage.BatchFinished(BatchReport(action, outcome))) }
            }
        }

        /** In a group this deliberately **does not navigate** — see [VideoLaunch.SENT_TO_GROUP]. */
        fun onPlay(target: JellyfinItem) {
            val startPositionTicks = playbackStartTicks(target)
            if (ownerServerId != null) {
                // From disk, through the foreign player route: no group, no launch negotiation.
                viewModelScope.launch {
                    playRequestChannel.send(PlayRequest(target.id, startPositionTicks, ownerServerId))
                }
                return
            }
            viewModelScope.launch {
                when (playLauncher.launch(target.id, startPositionTicks, target)) {
                    VideoLaunch.OPEN_PLAYER -> playRequestChannel.send(PlayRequest(target.id, startPositionTicks))
                    VideoLaunch.SENT_TO_GROUP ->
                        _uiState.update { it.copy(userMessage = UserMessage.GroupPlayRequested) }

                    VideoLaunch.GROUP_REFUSED ->
                        _uiState.update { it.copy(userMessage = UserMessage.GroupPlayRefused) }
                }
            }
        }

        /**
         * The snackbar can only claim the *request* went out: the group's queue is the server's and
         * the result arrives on the SyncPlay websocket (key decision 11). Silently a no-op with no
         * group or nothing playable — reaching that is a race with the group ending, not an error.
         */
        fun onGroupAction(action: GroupAction) {
            if (isForeign) return
            val target = _uiState.value.groupTarget ?: return
            if (syncPlaySession.activeGroup.value == null) return

            viewModelScope.launch {
                sendGroupAction(action, target)
                _uiState.update { it.copy(userMessage = UserMessage.GroupActionSent(action)) }
            }
        }

        /**
         * Neither queue action carries a resume position, deliberately: an item added to a queue is
         * not a resume, and the group would be surprised to find it starting in the middle.
         */
        private suspend fun sendGroupAction(
            action: GroupAction,
            target: JellyfinItem,
        ) {
            when (action) {
                GroupAction.PLAY_NEXT -> syncPlaySession.addToGroupQueue(target.id, next = true)
                GroupAction.ADD_TO_QUEUE -> syncPlaySession.addToGroupQueue(target.id, next = false)
            }
        }

        fun consumeMessage() {
            _uiState.update { it.copy(userMessage = null) }
        }

        private fun observeUserDataChanges() {
            viewModelScope.launch {
                userDataRepository.changes.collect { change ->
                    _uiState.update { it.withUserData(change.itemId, change.userData) }
                }
            }
        }

        private fun load(isRefresh: Boolean) {
            viewModelScope.launch {
                _uiState.update {
                    it.copy(isLoading = !isRefresh, isRefreshing = isRefresh, errorMessage = null)
                }

                when (val result = reads.getItem(itemId)) {
                    is AppResult.Failure ->
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                errorMessage = result.error.toMessage(),
                            )
                        }

                    is AppResult.Success -> emitDetail(result.value)
                }
            }
        }

        /** Concurrent: a series page is bound by its slowest request, not the sum of three. */
        private suspend fun fetchRelated(item: JellyfinItem): Related =
            coroutineScope {
                val isSeries = item.type == ItemType.SERIES
                val isEpisode = item.type == ItemType.EPISODE
                val seasonId = item.id.takeIf { item.type == ItemType.SEASON }
                val seriesId = item.seriesId
                val episodeSeasonId = item.seasonId

                val seasons =
                    if (isSeries) async { reads.getSeasons(item.id).getOrNull().orEmpty() } else null
                val nextUp =
                    if (isSeries) async { reads.getNextUpForSeries(item.id).getOrNull() } else null
                val episodes =
                    if (seasonId != null && seriesId != null) {
                        async { reads.getEpisodes(seriesId, seasonId).getOrNull().orEmpty() }
                    } else {
                        null
                    }
                // Must stay a separate fetch from `episodes` above, which also drives
                // batch-selection and download.
                val seasonEpisodes =
                    if (isEpisode && seriesId != null && episodeSeasonId != null) {
                        async { reads.getEpisodes(seriesId, episodeSeasonId).getOrNull().orEmpty() }
                    } else {
                        null
                    }
                // Not `getNextUpForSeries`: that is next-*unwatched* and wrong on a rewatch.
                val seriesEpisodesForNext =
                    if (isEpisode && seriesId != null) {
                        async { reads.getSeriesEpisodes(seriesId).getOrNull().orEmpty() }
                    } else {
                        null
                    }
                val similar =
                    if (item.type in SIMILAR_TYPES) {
                        async { reads.getSimilarItems(item.id).getOrNull().orEmpty() }
                    } else {
                        null
                    }

                val allSeriesEpisodes = seriesEpisodesForNext?.await().orEmpty()
                val nextEpisode =
                    allSeriesEpisodes
                        .indexOfFirst { it.id == item.id }
                        .takeIf { it >= 0 }
                        ?.let { allSeriesEpisodes.getOrNull(it + 1) }

                Related(
                    seasons = seasons?.await().orEmpty(),
                    episodes = episodes?.await().orEmpty(),
                    nextUp = nextUp?.await(),
                    nextEpisode = nextEpisode,
                    seasonEpisodes = seasonEpisodes?.await().orEmpty(),
                    similar = similar?.await().orEmpty(),
                )
            }

        private suspend fun emitDetail(item: JellyfinItem) {
            val related = fetchRelated(item)
            // An open selection survives a reload, but episodes the server no longer returns must
            // fall out of it: a batch must never act on a row that is not on the screen.
            _selection.update { it.retaining(related.episodes.map(JellyfinItem::id)) }
            _uiState.update {
                it
                    .copy(
                        isLoading = false,
                        isRefreshing = false,
                        item = item,
                        seasons = related.seasons,
                        episodes = related.episodes,
                        nextUp = related.nextUp,
                        nextEpisode = related.nextEpisode,
                        seasonEpisodes = related.seasonEpisodes,
                        similar = related.similar,
                        errorMessage = null,
                    ).withDownloadStates(downloadsDelegate.states)
            }
        }

        companion object {
            /** Must match `Routes.ItemDetail`'s property name. */
            const val ARG_ITEM_ID = "itemId"

            /** Must match `Routes.ItemDetail`'s property name. */
            const val ARG_SERVER_ID = "serverId"
        }
    }

private data class Related(
    val seasons: List<JellyfinItem>,
    val episodes: List<JellyfinItem>,
    val nextUp: JellyfinItem?,
    val nextEpisode: JellyfinItem?,
    val seasonEpisodes: List<JellyfinItem>,
    val similar: List<JellyfinItem>,
)

/** Seasons are excluded: browsed through their series, "more like this season" would be noise. */
private val SIMILAR_TYPES = setOf(ItemType.MOVIE, ItemType.SERIES, ItemType.EPISODE)

/** Only `unknown` is overridden; the shared default for a missing thing already says "item". */
internal val DetailErrorCopy = AppErrorCopy(unknown = R.string.detail_error_unknown)

internal fun AppError.toMessage(): UiText = toUiText(DetailErrorCopy)

/** The page in front: a running search and moving requests are followed only while it is. */
internal fun ItemDetailViewModel.onScreenResumed(resumed: Boolean) {
    if (resumed) {
        tracks.onResume()
        missing.onResume()
    } else {
        tracks.onPause()
        missing.onPause()
    }
}

private fun ItemDetailUiState.tracksSubject(foreign: Boolean): TracksSubject? {
    val item = item ?: return null
    val solid =
        when (item.type) {
            ItemType.MOVIE, ItemType.EPISODE ->
                item.audioLanguages?.let { Tracks(it, item.subtitleLanguages.orEmpty()) }

            ItemType.SEASON -> {
                val known = episodes.filter { it.audioLanguages != null }
                if (known.isEmpty()) {
                    null
                } else {
                    Tracks(
                        audio = known.flatMap { it.audioLanguages.orEmpty() }.distinct(),
                        subtitles = known.flatMap { it.subtitleLanguages.orEmpty() }.distinct(),
                    )
                }
            }

            else -> null
        }
    return TracksSubject(item.id, item.type, solid, foreign)
}

private fun ItemDetailUiState.missingSubject(foreign: Boolean): MissingSubject? {
    val item = item ?: return null
    if (item.type != ItemType.SERIES && item.type != ItemType.SEASON) return null
    return MissingSubject(
        itemId = item.id,
        type = item.type,
        seasonNumber = item.indexNumber.takeIf { item.type == ItemType.SEASON },
        seasons = seasons.map(::RealRef),
        episodes = episodes.map(::RealRef),
        foreign = foreign,
    )
}

private fun MissingMessage.toUserMessage(): UserMessage =
    when (this) {
        MissingMessage.EpisodeRequested -> UserMessage.EpisodeRequested
        is MissingMessage.EpisodesRequested -> UserMessage.EpisodesRequested(count)
        is MissingMessage.SeasonRequested -> UserMessage.SeasonRequested(number)
        is MissingMessage.Failed -> UserMessage.RequestFailed(serverMessage)
    }
