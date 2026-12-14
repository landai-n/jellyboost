package dev.jellyboost.feature.detail.missing

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.distribution.DistributionFeatures
import dev.jellyboost.core.common.missing.MissingInfo
import dev.jellyboost.core.common.missing.MissingRepository
import dev.jellyboost.core.common.missing.MissingRequestOutcome
import dev.jellyboost.core.common.missing.MissingState
import dev.jellyboost.core.common.model.ItemType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The page as the missing seasons and episodes need it. */
internal data class MissingSubject(
    val itemId: String,
    val type: ItemType,
    /** A season page's own number; `null` elsewhere. */
    val seasonNumber: Int?,
    /** Ids and numbers only: a download progressing on a real season or episode changes none of them. */
    val seasons: List<RealRef>,
    val episodes: List<RealRef>,
    val foreign: Boolean = false,
)

/** What the snackbar says after a request. */
internal sealed interface MissingMessage {
    data object EpisodeRequested : MissingMessage

    data class EpisodesRequested(
        val count: Int,
    ) : MissingMessage

    data class SeasonRequested(
        val number: Int,
    ) : MissingMessage

    /** [serverMessage] is the server's own sentence, shown as it is; `null`: "The request could not be sent." */
    data class Failed(
        val serverMessage: String?,
    ) : MissingMessage
}

/** What the library does not have, for the Seasons row and the episode list to slot in among their live items. */
internal data class MissingUi(
    val seasons: SeasonPlan = SeasonPlan(),
    val episodes: EpisodePlan = EpisodePlan(),
)

/**
 * Greyed seasons and episodes the library does not have, on a series or season page of a Jellyboost server. Read
 * when the page opens and on refresh, and every [MOVING_REFRESH_MS] while something is requested or downloading
 * **and** the page is resumed. Requests exist only with acquisition features; without them the placeholders and
 * badges stay and nothing can be asked for.
 *
 * @param onArrived called when a read finds something it had shown as missing now in the library, so the page reads
 *   its seasons and episodes again and the real item takes the placeholder's place.
 */
internal class DetailMissing(
    private val repository: MissingRepository,
    private val distribution: DistributionFeatures,
    subject: Flow<MissingSubject?>,
    private val scope: CoroutineScope,
    private val onMessage: (MissingMessage) -> Unit,
    private val onArrived: () -> Unit = {},
) {
    private val subject = subject.stateIn(scope, SharingStarted.Eagerly, null)
    private val info = MutableStateFlow<Held?>(null)
    private val inFlight = MutableStateFlow<Set<RequestKey>>(emptySet())
    private val resumed = MutableStateFlow(false)
    private val reads = MutableStateFlow(0)

    val ui: StateFlow<MissingUi> =
        combine(this.subject, info, inFlight) { subject, held, inFlight ->
            if (subject == null) {
                MissingUi()
            } else {
                val missing = held?.takeIf { it.itemId == subject.itemId }?.info
                MissingUi(
                    // Only a series page has a Seasons row: a season page's info names its own season, which
                    // must not come back as a placeholder card for the page it is on.
                    seasons =
                        if (subject.type == ItemType.SERIES) {
                            seasonPlan(subject.seasons, missing, distribution.acquisition, inFlight)
                        } else {
                            SeasonPlan()
                        },
                    episodes =
                        episodePlan(
                            subject.episodes,
                            subject.seasonNumber,
                            missing,
                            distribution.acquisition,
                            inFlight,
                        ),
                )
            }
        }.distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, MissingUi())

    fun start() {
        scope.launch {
            combine(
                repository.available,
                subject.map { it?.takeIf(::asksServer)?.itemId }.distinctUntilChanged(),
                reads,
            ) { available, itemId, _ -> itemId?.takeIf { available } }
                .collectLatest { itemId -> if (itemId == null) info.value = null else read(itemId) }
        }
        scope.launch {
            combine(info.map { it?.info?.isMoving() == true }, resumed) { moving, on -> moving && on }
                .distinctUntilChanged()
                .collectLatest { refreshing ->
                    while (refreshing) {
                        delay(MOVING_REFRESH_MS)
                        subject.value?.takeIf(::asksServer)?.let { read(it.itemId) }
                    }
                }
        }
    }

    fun refresh() {
        reads.value++
    }

    fun onResume() {
        resumed.value = true
    }

    fun onPause() {
        resumed.value = false
    }

    /** A placeholder season card on the series page, or the season page's own bar when episodes are not known. */
    fun requestSeason(number: Int) {
        send(RequestKey.Season(number), seasons = listOf(number), episodes = emptyList()) {
            MissingMessage.SeasonRequested(number)
        }
    }

    fun requestEpisode(
        season: Int,
        episode: Int,
    ) {
        send(RequestKey.Episode(season, episode), emptyList(), listOf(MissingInfo.EpisodeRef(season, episode))) {
            MissingMessage.EpisodeRequested
        }
    }

    /** "Request all": every episode the list offers a Request button for. */
    fun requestAll() {
        val refs =
            ui.value.episodes.placed
                .map { it.first }
                .filter { it.requestable }
                .map { MissingInfo.EpisodeRef(it.season, it.episode) }
        if (refs.isEmpty()) return
        send(RequestKey.AllEpisodes, emptyList(), refs) { MissingMessage.EpisodesRequested(refs.size) }
    }

    private fun send(
        key: RequestKey,
        seasons: List<Int>,
        episodes: List<MissingInfo.EpisodeRef>,
        sent: () -> MissingMessage,
    ) {
        val current = subject.value?.takeIf(::asksServer) ?: return
        if (!distribution.acquisition || key in inFlight.value) return
        inFlight.update { it + key }
        scope.launch {
            val outcome = repository.request(current.itemId, seasons, episodes)
            inFlight.update { it - key }
            onMessage(
                when (outcome) {
                    MissingRequestOutcome.Sent -> sent()
                    is MissingRequestOutcome.Refused -> MissingMessage.Failed(outcome.message)
                },
            )
            // Sent or refused for good, the states moved (or the button no longer stands): read them again.
            reads.value++
        }
    }

    private suspend fun read(itemId: String) {
        when (val result = repository.missing(itemId)) {
            is AppResult.Success ->
                if (subject.value?.itemId == itemId) {
                    val before = info.value?.takeIf { it.itemId == itemId }?.info
                    val after = result.value
                    info.value = after?.let { Held(itemId, it) }
                    if (before != null && after != null && after.arrivedSince(before)) onArrived()
                }
            // A transient failure keeps what is shown; the next read retries.
            is AppResult.Failure -> Unit
        }
    }

    /** Something shown as missing before is in the library now: the page has a real item to show for it. */
    private fun MissingInfo.arrivedSince(before: MissingInfo): Boolean {
        val wasMissing = before.entryStates().filterValues { it != MissingState.AVAILABLE }.keys
        val now = entryStates()
        return wasMissing.any { now[it] == MissingState.AVAILABLE }
    }

    private fun MissingInfo.entryStates(): Map<Pair<Int, Int?>, MissingState> =
        seasons
            .flatMap { season ->
                listOf((season.seasonNumber to null) to season.state) +
                    season.episodes.orEmpty().map { (it.season to it.episode) to it.state }
            }.toMap()

    private fun asksServer(subject: MissingSubject): Boolean =
        !subject.foreign &&
            (subject.type == ItemType.SERIES || (subject.type == ItemType.SEASON && subject.seasonNumber != 0))

    private data class Held(
        val itemId: String,
        val info: MissingInfo,
    )

    companion object {
        const val MOVING_REFRESH_MS = 15_000L
    }
}
