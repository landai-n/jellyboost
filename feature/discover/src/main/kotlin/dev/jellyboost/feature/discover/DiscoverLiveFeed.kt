package dev.jellyboost.feature.discover

import androidx.compose.runtime.Immutable
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverRepository
import dev.jellyboost.core.common.discover.DiscoverStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/** The live snapshot and the statuses the user just caused, read together. */
@Immutable
internal data class LiveState(
    val snapshot: LiveSnapshot? = null,
    val local: Map<String, LocalStatus> = emptyMap(),
) {
    fun apply(item: DiscoverItem): DiscoverItem = item.withLive(snapshot, local)
}

/**
 * Discover's live status: `GET Discover/Live` now and every [intervalMillis] while the screen holding it is resumed
 * **and** [start]'s `enabled` holds — the web's polling fallback; the socket push is a deferred follow-up. A failed
 * poll keeps the last snapshot (the next one retries); a poll never overlaps another.
 */
internal class DiscoverLiveFeed(
    private val repository: DiscoverRepository,
    private val scope: CoroutineScope,
    private val clock: ElapsedClock,
    private val intervalMillis: Long = LIVE_INTERVAL_MS,
) {
    private val mutableState = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = mutableState.asStateFlow()

    private val resumed = MutableStateFlow(false)
    private val polling = Mutex()

    fun start(enabled: Flow<Boolean>) {
        scope.launch {
            combine(enabled, resumed) { on, front -> on && front }
                .distinctUntilChanged()
                .collectLatest { on ->
                    while (on) {
                        refresh()
                        delay(intervalMillis)
                    }
                }
        }
    }

    fun onResume() {
        resumed.value = true
    }

    fun onPause() {
        resumed.value = false
    }

    /** Polls now, e.g. after a request; waits for a poll already running rather than sending a second one. */
    suspend fun refresh() {
        if (polling.isLocked) {
            polling.withLock {}
            return
        }
        polling.withLock {
            when (val result = repository.live()) {
                is AppResult.Success -> {
                    val snapshot = LiveSnapshot.of(result.value)
                    mutableState.update { LiveState(snapshot, it.local.pruned(snapshot, clock.millis())) }
                }
                is AppResult.Failure -> Timber.w("Discover live poll failed: %s", result.error::class.simpleName)
            }
        }
    }

    /** Records a status the user just caused, until the server reports the title or a minute has passed. */
    fun note(
        key: String,
        status: DiscoverStatus,
    ) {
        mutableState.update { it.copy(local = it.local + (key to LocalStatus(status, clock.millis()))) }
    }

    companion object {
        const val LIVE_INTERVAL_MS = 30_000L
    }
}

/** Milliseconds on a clock that never jumps; the feed ages its local statuses on it. */
internal fun interface ElapsedClock {
    fun millis(): Long
}
