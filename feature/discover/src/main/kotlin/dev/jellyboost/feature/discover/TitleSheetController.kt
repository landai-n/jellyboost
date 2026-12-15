package dev.jellyboost.feature.discover

import androidx.compose.runtime.Immutable
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverDetails
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverRefusal
import dev.jellyboost.core.common.discover.DiscoverRepository
import dev.jellyboost.core.common.discover.DiscoverRequestOutcome
import dev.jellyboost.core.common.discover.DiscoverSeason
import dev.jellyboost.core.common.discover.DiscoverStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A refusal shown in the sheet's error banner: the server's own sentence when it gave one. */
@Immutable
internal data class SheetError(
    val reason: DiscoverRefusal,
    val serverMessage: String?,
)

/** What the snackbar says after a request or a search again. */
internal sealed interface SheetMessage {
    data object RequestSent : SheetMessage

    data class RequestedSeasons(
        val count: Int,
    ) : SheetMessage

    data object SearchingAgain : SheetMessage

    data class SearchingAgainSeasons(
        val count: Int,
    ) : SheetMessage
}

/** The title sheet as drawn: the card's data with the details and the live status laid over it. */
@Immutable
internal data class TitleSheetUi(
    val item: DiscoverItem,
    val loading: Boolean,
    val genres: List<String>,
    val runtime: Int?,
    val providers: List<String>,
    val seasons: List<DiscoverSeason>,
    val canRequest: Boolean,
    val picked: Set<Int>,
    val requestPending: Boolean,
    val requested: Boolean,
    val requestError: SheetError?,
    val searchPicked: Set<Int>,
    val searchPending: Boolean,
    val searchError: SheetError?,
    /** The title's trailer on YouTube; `null` while unknown, when there is none, or when asking failed. */
    val trailerYouTubeId: String? = null,
) {
    val isTv: Boolean get() = item.mediaType == DiscoverMediaType.TV

    /** Whole seasons missing, or partly there. */
    val openSeasons: List<DiscoverSeason> get() = seasons.filter { it.status.requestable }

    val hasSomethingToRequest: Boolean
        get() = if (isTv) openSeasons.isNotEmpty() else item.status == DiscoverStatus.MISSING

    val showRequest: Boolean get() = !loading && canRequest && hasSomethingToRequest && !requested

    val requestEnabled: Boolean get() = !requestPending && (!isTv || picked.isNotEmpty())

    /** The count "Request {n} seasons" says: the seasons ticked, or every open one when none is. */
    val requestCount: Int get() = picked.size.takeIf { it > 0 } ?: openSeasons.size

    val showChecklist: Boolean get() = isTv && showRequest && seasons.isNotEmpty()

    val showPlay: Boolean get() = item.jellyfinId != null

    /** "Ask an admin to allow requests.": there is something to ask for, and this account may not. */
    val showNotAllowed: Boolean get() = !canRequest && !loading && hasSomethingToRequest

    val canSearchAgain: Boolean
        get() =
            canRequest &&
                item.download == null &&
                item.request?.state == dev.jellyboost.core.common.discover.DiscoverRequestState.NOT_FOUND

    /** A search again of a request for several seasons picks them; one season or a movie has nothing to pick. */
    val searchManySeasons: Boolean get() = (item.request?.seasons?.size ?: 0) > 1

    val searchEnabled: Boolean get() = !searchPending && (!searchManySeasons || searchPicked.isNotEmpty())
}

/**
 * One title opened from a card: drawn at once from the card, then from `Details`, with the live status over both.
 * Requests and searches again go through [DiscoverRepository], whose calls run to their end even if the sheet closes;
 * a request sent marks the title requested for up to a minute ([DiscoverLiveFeed.note]) and polls the live status.
 *
 * Checklist rules (the web's): whole missing seasons start ticked, seasons the library partly has are opt-in,
 * available and requested ones cannot be ticked; a search again starts with every season of the request ticked.
 */
internal class TitleSheetController(
    private val repository: DiscoverRepository,
    private val live: DiscoverLiveFeed,
    canRequest: StateFlow<Boolean>,
    private val scope: CoroutineScope,
) {
    private val opened = MutableStateFlow<Opened?>(null)
    private val mutableMessage = MutableStateFlow<SheetMessage?>(null)
    val message: StateFlow<SheetMessage?> = mutableMessage.asStateFlow()
    private var detailsJob: Job? = null

    val ui: StateFlow<TitleSheetUi?> =
        combine(opened, live.state, canRequest) { opened, live, canRequest ->
            opened?.let { sheet(it, live, canRequest) }
        }.distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, null)

    fun open(item: DiscoverItem) {
        detailsJob?.cancel()
        // A message is about the sheet it was posted on; the snackbar host closes with the sheet.
        mutableMessage.value = null
        opened.value = Opened(card = item)
        detailsJob =
            scope.launch {
                launch { trailerOf(item) }
                val result = repository.details(item.mediaType, item.tmdbId)
                opened.update { current ->
                    if (current == null || current.card.key != item.key) return@update current
                    when (result) {
                        // A failure stays with the card's data: there is nothing more to say about the title.
                        is AppResult.Failure -> current.copy(loading = false)
                        is AppResult.Success ->
                            current.copy(
                                loading = false,
                                details = result.value,
                                picked =
                                    result.value.seasons
                                        .filter { it.status == DiscoverStatus.MISSING }
                                        .map { it.seasonNumber }
                                        .toSet(),
                            )
                    }
                }
            }
    }

    /** Fetched alongside the details; a failure or `{}` simply leaves the sheet without a Trailer button. */
    private suspend fun trailerOf(item: DiscoverItem) {
        val id = (repository.trailer(item.mediaType, item.tmdbId) as? AppResult.Success)?.value ?: return
        opened.update { current ->
            if (current?.card?.key ==
                item.key
            ) {
                current.copy(trailerYouTubeId = id)
            } else {
                current
            }
        }
    }

    fun close() {
        detailsJob?.cancel()
        mutableMessage.value = null
        opened.value = null
    }

    fun toggleSeason(number: Int) {
        opened.update { current ->
            val season = current?.details?.seasons?.firstOrNull { it.seasonNumber == number }
            if (current == null || season == null || !season.status.requestable) return@update current
            current.copy(picked = if (number in current.picked) current.picked - number else current.picked + number)
        }
    }

    fun toggleSearchSeason(number: Int) {
        opened.update { current ->
            current ?: return@update null
            val picked =
                current.searchPicked ?: ui.value
                    ?.item
                    ?.request
                    ?.seasons
                    ?.toSet()
                    .orEmpty()
            current.copy(searchPicked = if (number in picked) picked - number else picked + number)
        }
    }

    fun request() {
        val sheet = ui.value?.takeIf { it.showRequest && it.requestEnabled } ?: return
        val key = sheet.item.key
        val seasons = if (sheet.isTv) sheet.picked.sorted() else null
        opened.update { it?.copy(requestPending = true, requestError = null) }
        scope.launch {
            val outcome = repository.request(sheet.item.mediaType, sheet.item.tmdbId, seasons)
            val stillOpen = opened.value?.card?.key == key
            when (outcome) {
                DiscoverRequestOutcome.Sent -> {
                    live.note(key, DiscoverStatus.REQUESTED)
                    if (stillOpen) {
                        opened.update {
                            it?.copy(
                                requestPending = false,
                                requested = true,
                                picked = emptySet(),
                            )
                        }
                    }
                    if (stillOpen) {
                        mutableMessage.value =
                            if (seasons !=
                                null
                            ) {
                                SheetMessage.RequestedSeasons(seasons.size)
                            } else {
                                SheetMessage.RequestSent
                            }
                    }
                    live.refresh()
                }
                is DiscoverRequestOutcome.Refused ->
                    if (stillOpen) {
                        opened.update {
                            it?.copy(
                                requestPending = false,
                                requestError = SheetError(outcome.reason, outcome.serverMessage),
                            )
                        }
                    }
            }
        }
    }

    fun searchAgain() {
        val sheet = ui.value?.takeIf { it.canSearchAgain && it.searchEnabled } ?: return
        val request = sheet.item.request ?: return
        val key = sheet.item.key
        val seasons = if (sheet.searchManySeasons) sheet.searchPicked.sorted() else null
        opened.update { it?.copy(searchPending = true, searchError = null) }
        scope.launch {
            val outcome = repository.searchAgain(sheet.item.mediaType, sheet.item.tmdbId, seasons)
            val stillOpen = opened.value?.card?.key == key
            when (outcome) {
                DiscoverRequestOutcome.Sent -> {
                    if (stillOpen) opened.update { it?.copy(searchPending = false) }
                    if (stillOpen) {
                        mutableMessage.value =
                            if (seasons != null && request.seasons.size > 1) {
                                SheetMessage.SearchingAgainSeasons(seasons.size)
                            } else {
                                SheetMessage.SearchingAgain
                            }
                    }
                    live.refresh()
                }
                is DiscoverRequestOutcome.Refused ->
                    if (stillOpen) {
                        opened.update {
                            it?.copy(
                                searchPending = false,
                                searchError = SheetError(outcome.reason, outcome.serverMessage),
                            )
                        }
                    }
            }
        }
    }

    fun messageShown() {
        mutableMessage.value = null
    }

    private fun sheet(
        opened: Opened,
        live: LiveState,
        canRequest: Boolean,
    ): TitleSheetUi {
        val details = opened.details
        // The live status wins over the details, which were read when the title was opened.
        val item = live.apply((details?.item ?: opened.card).copy(rank = opened.card.rank))
        val requestSeasons =
            item.request
                ?.seasons
                .orEmpty()
                .toSet()
        return TitleSheetUi(
            item = item,
            loading = opened.loading,
            genres = details?.genres.orEmpty().take(MAX_GENRES),
            runtime = details?.runtime,
            providers = details?.providers.orEmpty(),
            seasons = details?.seasons.orEmpty(),
            canRequest = canRequest,
            picked = opened.picked,
            requestPending = opened.requestPending,
            requested = opened.requested,
            requestError = opened.requestError,
            // A request whose seasons changed starts its checklist over, every season ticked.
            searchPicked = opened.searchPicked?.intersect(requestSeasons) ?: requestSeasons,
            searchPending = opened.searchPending,
            searchError = opened.searchError,
            trailerYouTubeId = opened.trailerYouTubeId,
        )
    }

    private data class Opened(
        val card: DiscoverItem,
        val loading: Boolean = true,
        val details: DiscoverDetails? = null,
        val picked: Set<Int> = emptySet(),
        val requestPending: Boolean = false,
        val requested: Boolean = false,
        val requestError: SheetError? = null,
        val searchPicked: Set<Int>? = null,
        val searchPending: Boolean = false,
        val searchError: SheetError? = null,
        val trailerYouTubeId: String? = null,
    )

    private companion object {
        const val MAX_GENRES = 3
    }
}
