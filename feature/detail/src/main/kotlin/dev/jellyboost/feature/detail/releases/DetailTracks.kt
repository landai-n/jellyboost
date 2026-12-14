package dev.jellyboost.feature.detail.releases

import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.distribution.DistributionFeatures
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.releases.ReleasesItem
import dev.jellyboost.core.common.releases.ReleasesRepository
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
import java.net.HttpURLConnection

/** The page's item as the section needs it; [solid] is the tracks the page knows, `null` when unknown. */
internal data class TracksSubject(
    val itemId: String,
    val type: ItemType,
    val solid: Tracks?,
    /** Another server's download: its tracks are shown, nothing is asked of a server about it. */
    val foreign: Boolean = false,
)

/** What the section tells the page to say in its snackbar. */
internal enum class TracksMessage { SEARCHING, }

/**
 * The detail page's "Audio and subtitles" section. Its plain tags are the item's own tracks and need nothing
 * else. The better version offer is read only in a distribution with acquisition features, on a Jellyboost
 * server, for a movie, episode, season or series of the signed-in server: when the page opens, when it is
 * refreshed, and every [ACTIVE_POLL_MS] while a search runs **and** the page is resumed — never in the background.
 *
 * @param onUpdated called when a search this page watched running finds a better copy, so the page reads the item
 *   again and the plain tags show the new file.
 */
internal class DetailTracks(
    private val releases: ReleasesRepository,
    private val distribution: DistributionFeatures,
    subject: Flow<TracksSubject?>,
    private val scope: CoroutineScope,
    private val onMessage: (TracksMessage) -> Unit,
    private val onUpdated: () -> Unit,
) {
    private val subject = subject.stateIn(scope, SharingStarted.Eagerly, null)
    private val item = MutableStateFlow<ReleasesItem?>(null)
    private val personal = MutableStateFlow<List<String>>(emptyList())
    private val requests = MutableStateFlow(Requests())
    private val resumed = MutableStateFlow(false)
    private val reads = MutableStateFlow(0)

    /** Each walk's last seen outcome: only one seen before it upgraded is news, not one already done on arrival. */
    private var walkOutcomes = emptyMap<Long, WalkOutcome>()

    val ui: StateFlow<TracksSectionUi> =
        combine(this.subject, item, personal, requests) { subject, item, personal, requests ->
            if (subject == null) {
                TracksSectionUi()
            } else {
                tracksSection(
                    TracksInput(
                        aggregate = subject.type == ItemType.SEASON || subject.type == ItemType.SERIES,
                        solid = subject.solid,
                        releases = item?.takeIf { it.matches(subject.itemId) },
                        personal = personal,
                        searchInFlight = requests.searching,
                        stopInFlight = requests.stopping,
                        failed = requests.failed,
                        nothingFound = requests.nothingFound,
                        offered = requests.offered,
                    ),
                )
            }
        }.distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, TracksSectionUi())

    fun start() {
        if (!distribution.acquisition) return
        scope.launch {
            combine(
                releases.available,
                subject.map { it?.takeIf(::asksServer)?.itemId }.distinctUntilChanged(),
                reads,
            ) { available, itemId, _ -> itemId?.takeIf { available } }
                .collectLatest { itemId ->
                    if (itemId == null) {
                        item.value = null
                    } else {
                        if (personal.value.isEmpty()) personal.value = releases.personLanguages()
                        read(itemId)
                    }
                }
        }
        scope.launch {
            combine(
                item.map { it?.isRunning == true },
                requests.map { it.searching },
                resumed,
            ) { running, searching, on ->
                (running || searching) && on
            }.distinctUntilChanged()
                .collectLatest { polling ->
                    while (polling) {
                        delay(ACTIVE_POLL_MS)
                        subject.value?.takeIf(::asksServer)?.let { read(it.itemId) }
                    }
                }
        }
        scope.launch {
            item.collect { current ->
                val walks = current?.files?.mapNotNull { it.walk }.orEmpty()
                val arrived =
                    walks.any { walk ->
                        val before = walkOutcomes[walk.id]
                        before != null && before != WalkOutcome.UPGRADED && walkOutcome(walk) == WalkOutcome.UPGRADED
                    }
                walkOutcomes = walkOutcomes + walks.associate { it.id to walkOutcome(it) }
                if (arrived) onUpdated()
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

    /** "Find …": starts the search; the snackbar says so once the server took it. */
    fun find() {
        val current = subject.value?.takeIf(::asksServer) ?: return
        if (!distribution.acquisition || requests.value.searching) return
        val offered = (ui.value.heading as? TracksHeading.Offer)?.gains.orEmpty()
        requests.update { it.copy(searching = true, failed = false, nothingFound = false, offered = offered) }
        scope.launch {
            when (val result = releases.search(current.itemId)) {
                is AppResult.Success -> {
                    item.value = result.value.item
                    val search = result.value
                    val nothing = search.started == 0 && search.alreadyRunning == 0 && search.nothingBetter > 0
                    requests.update { it.copy(searching = false, nothingFound = nothing) }
                    if (!nothing) onMessage(TracksMessage.SEARCHING)
                }

                is AppResult.Failure -> {
                    when (classify(result.error)) {
                        Failure.NOTHING_BETTER -> requests.update { it.copy(searching = false, nothingFound = true) }
                        Failure.PERMANENT -> requests.update { it.copy(searching = false) }
                        Failure.TRANSIENT -> requests.update { it.copy(searching = false, failed = true) }
                    }
                }
            }
            reads.value++
        }
    }

    /** "Stop": the search ends; the copy stays as it is. */
    fun stop() {
        val current = subject.value?.takeIf(::asksServer) ?: return
        if (!distribution.acquisition || requests.value.stopping) return
        requests.update { it.copy(stopping = true, failed = false) }
        scope.launch {
            val result = releases.stopSearch(current.itemId)
            val transient = result is AppResult.Failure && classify(result.error) == Failure.TRANSIENT
            requests.update { it.copy(stopping = false, failed = transient) }
            reads.value++
        }
    }

    private suspend fun read(itemId: String) {
        when (val result = releases.releases(itemId)) {
            is AppResult.Success -> if (subject.value?.itemId == itemId) item.value = result.value
            // A transient failure keeps what is shown; the next read (a poll, a refresh, the page coming back) retries.
            is AppResult.Failure -> Unit
        }
    }

    private fun ReleasesItem.matches(itemId: String): Boolean =
        this.itemId.replace("-", "").equals(itemId.replace("-", ""), ignoreCase = true)

    private fun asksServer(subject: TracksSubject): Boolean = !subject.foreign && subject.type in SUPPORTED_TYPES

    private data class Requests(
        val searching: Boolean = false,
        val stopping: Boolean = false,
        val failed: Boolean = false,
        val nothingFound: Boolean = false,
        val offered: List<Gain> = emptyList(),
    )

    private enum class Failure { NOTHING_BETTER, PERMANENT, TRANSIENT }

    /**
     * 409 `already-best`/`no-files`: nothing better to look for, said as such. 401/403/404 and any other 4xx: the
     * offer no longer stands, and the read that follows takes it away. No answer, 5xx (503: the grab service down):
     * the copy is unchanged, try again later.
     */
    private fun classify(error: AppError): Failure =
        when (error) {
            is AppError.Server -> {
                val status = error.statusCode ?: HttpURLConnection.HTTP_INTERNAL_ERROR
                when {
                    status == HttpURLConnection.HTTP_CONFLICT -> Failure.NOTHING_BETTER
                    status >= HttpURLConnection.HTTP_INTERNAL_ERROR -> Failure.TRANSIENT
                    else -> Failure.PERMANENT
                }
            }

            is AppError.Unauthorized, is AppError.NotFound -> Failure.PERMANENT
            else -> Failure.TRANSIENT
        }

    private companion object {
        val SUPPORTED_TYPES = setOf(ItemType.MOVIE, ItemType.EPISODE, ItemType.SEASON, ItemType.SERIES)
    }
}
