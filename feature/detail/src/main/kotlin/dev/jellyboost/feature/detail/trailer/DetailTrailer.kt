package dev.jellyboost.feature.detail.trailer

import android.view.Surface
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.playback.PlaybackActivity
import dev.jellyboost.core.common.trailers.PreviewEnvironment
import dev.jellyboost.core.common.trailers.TrailerLookup
import dev.jellyboost.core.common.trailers.TrailerPreferences
import dev.jellyboost.core.common.trailers.TrailerRepository
import dev.jellyboost.core.common.trailers.TrailerSource
import dev.jellyboost.core.ui.trailer.TrailerPreviewPlayer
import dev.jellyboost.core.ui.trailer.TrailerPreviewPlayerFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The page's title as the trailer needs it; [foreign] is another server's download, which never has one. */
internal data class TrailerSubject(
    val itemId: String,
    val type: ItemType,
    val foreign: Boolean,
) {
    val eligible: Boolean get() = !foreign && (type == ItemType.MOVIE || type == ItemType.SERIES)
}

/** The page's lifecycle and the hero's place on screen, as the screen reports them. */
internal data class TrailerPage(
    val started: Boolean = false,
    val resumed: Boolean = false,
    val heroVisible: Boolean = true,
)

/**
 * The detail page's trailer preview. Owned by the page's ViewModel, so it outlives the hero's lazy item and its
 * composition; the player itself lives only while the page is started ([onStarted]) and is released on stop, when
 * another playback starts, when the trailer ends, and in [close].
 *
 * The trailer is asked for with one `HEAD` per page (the answer, a failure included, is kept for the page's life).
 * It plays on its own at most once per page: muted, once the page has been open [AUTOPLAY_DELAY_MS] and its first
 * frame is ready, while the page is resumed and the hero on screen. A trailer with no first frame within [STALL_MS]
 * leaves the backdrop as it is; one the user asked for goes back to the button it was asked from and says it failed.
 * Coming back to a page whose trailer was shown offers "Replay trailer"; one that was stopped before it showed offers
 * "Trailer".
 */
@Suppress(
    // One entry point per thing the screen reports or the user taps.
    "TooManyFunctions",
    // Five ports, the page's subject and its scope; built by TrailerPreviewDependencies.
    "LongParameterList",
)
internal class DetailTrailer(
    private val trailers: TrailerRepository,
    private val preferences: TrailerPreferences,
    private val environment: PreviewEnvironment,
    private val playback: PlaybackActivity,
    private val playerFactory: TrailerPreviewPlayerFactory,
    subject: Flow<TrailerSubject?>,
    private val scope: CoroutineScope,
) {
    private val subject = subject.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)
    private val stage = MutableStateFlow(TrailerUi())
    private val busy = MutableStateFlow(false)
    private val page = MutableStateFlow(TrailerPage())
    private val mutableProgress = MutableStateFlow(TrailerProgress())

    /** Nothing is drawn while another playback runs, whatever the trailer was. */
    val ui: StateFlow<TrailerUi> =
        combine(stage, busy) { ui, busy -> if (busy) TrailerUi() else ui }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, TrailerUi())

    /** Apart from [ui]: it ticks every [PROGRESS_TICK_MS] while the trailer plays. */
    val progress: StateFlow<TrailerProgress> = mutableProgress.asStateFlow()

    private var lookup: TrailerLookup? = null
    private var autoplayed = false
    private var opened: Job? = null
    private var visit: Job? = null
    private var player: TrailerPreviewPlayer? = null
    private var surface: Surface? = null

    fun start() {
        scope.launch {
            playback.busy.distinctUntilChanged().collect { now ->
                busy.value = now
                if (now) interrupt()
            }
        }
    }

    fun onStarted() {
        page.update { it.copy(started = true) }
        if (opened == null) opened = scope.launch { delay(AUTOPLAY_DELAY_MS) }
        val current = stage.value.stage
        if (visit?.isActive != true && current == TrailerStage.NONE) {
            visit = scope.launch { decide() }
        }
    }

    /** The app went to the background or another screen covers the page: the player goes. */
    fun onStopped() {
        page.update { it.copy(started = false, resumed = false) }
        interrupt()
    }

    fun onResumed(resumed: Boolean) {
        page.update { it.copy(resumed = resumed) }
        if (!resumed) pause()
    }

    /** Scrolled out of view pauses; scrolled back it stays paused. */
    fun onHeroVisible(visible: Boolean) {
        page.update { it.copy(heroVisible = visible) }
        if (!visible) pause()
    }

    /** A tap on the picture. */
    fun pause() {
        if (stage.value.stage != TrailerStage.PLAYING) return
        player?.pause()
        stage.update { it.copy(stage = TrailerStage.PAUSED, notice = null) }
    }

    /** The round button: sound on and off while playing, resume while paused. */
    fun onSoundButton() {
        val player = player ?: return
        when (stage.value.stage) {
            TrailerStage.PLAYING -> {
                player.setMuted(!stage.value.muted)
                stage.update { it.copy(muted = player.state.value.muted, notice = null) }
            }
            TrailerStage.PAUSED -> {
                player.play()
                stage.update {
                    it.copy(stage = TrailerStage.PLAYING, muted = player.state.value.muted, notice = null)
                }
            }
            else -> Unit
        }
    }

    /** "Trailer" or "Replay trailer": plays it from the start, muted. */
    fun onPlayPill() {
        val current = stage.value.stage
        if (current != TrailerStage.PILL && current != TrailerStage.REPLAY) return
        if (busy.value || !page.value.started) return
        val source = (lookup as? TrailerLookup.Available)?.source ?: return
        visit?.cancel()
        visit = scope.launch { play(source, autoplay = false) }
    }

    fun onSurface(surface: Surface?) {
        this.surface = surface
        player?.setSurface(surface)
    }

    /** A surface going away clears the player's only if it is still the one the player draws on. */
    fun onSurfaceGone(surface: Surface) {
        if (this.surface === surface) onSurface(null)
    }

    /** The page is gone for good. */
    fun close() {
        visit?.cancel()
        releasePlayer()
    }

    private suspend fun decide() {
        val subject = subject.filterNotNull().first()
        if (!subject.eligible) return
        val settings = preferences.settings.first()
        val online = environment.online.first()
        if (!settings.enabled || !online) return
        val lookup = lookup ?: trailers.lookup(subject.itemId).also { lookup = it }
        val source = (lookup as? TrailerLookup.Available)?.source
        val mode =
            trailerMode(
                TrailerConditions(
                    available = source != null,
                    enabled = settings.enabled,
                    metered = environment.metered.first(),
                    onMobileData = settings.onMobileData,
                    reducedMotion = environment.reducedMotion(),
                    batterySaver = environment.batterySaver(),
                    otherPlayback = busy.value,
                    online = online,
                ),
            )
        when {
            source == null || mode == TrailerMode.NONE -> Unit
            mode == TrailerMode.PILL || autoplayed -> stage.value = TrailerUi(stage = TrailerStage.PILL)
            else -> {
                autoplayed = true
                play(source, autoplay = true)
            }
        }
    }

    private suspend fun play(
        source: TrailerSource,
        autoplay: Boolean,
    ) {
        val tappedFrom = stage.value.stage.takeIf { !autoplay }
        releasePlayer()
        val player = playerFactory.create().also { player = it }
        player.setSurface(surface)
        mutableProgress.value = TrailerProgress()
        stage.value = TrailerUi(stage = TrailerStage.PREPARING, tappedFrom = tappedFrom)
        player.prepare(source)
        val ready = withTimeoutOrNull(STALL_MS) { player.state.first { it.firstFrame || it.failed } }
        if (ready == null || ready.failed) {
            releasePlayer()
            stage.value =
                if (tappedFrom != null) TrailerUi(stage = tappedFrom, notice = TrailerNotice.FAILED) else TrailerUi()
            return
        }
        if (autoplay) {
            opened?.join()
            page.first { it.resumed && it.heroVisible }
        }
        player.play()
        stage.value =
            TrailerUi(stage = TrailerStage.PLAYING, videoAspect = ready.videoAspect, notice = TrailerNotice.PLAYING)
        follow(player)
    }

    private suspend fun follow(player: TrailerPreviewPlayer) {
        while (true) {
            val state = player.state.value
            when {
                state.ended -> {
                    releasePlayer()
                    stage.value = TrailerUi(stage = TrailerStage.REPLAY, notice = TrailerNotice.FINISHED)
                    return
                }
                state.failed -> {
                    releasePlayer()
                    stage.value = TrailerUi()
                    return
                }
            }
            mutableProgress.value = TrailerProgress(player.positionMs(), player.durationMs())
            stage.update { it.copy(muted = state.muted, videoAspect = state.videoAspect ?: it.videoAspect) }
            delay(PROGRESS_TICK_MS)
        }
    }

    /**
     * Stops whatever runs; a trailer that was on screen leaves "Replay trailer" behind, one still loading the button it
     * was asked from, or nothing after an autoplay.
     */
    private fun interrupt() {
        visit?.cancel()
        visit = null
        releasePlayer()
        stage.update { current ->
            when (current.stage) {
                TrailerStage.PLAYING, TrailerStage.PAUSED -> TrailerUi(stage = TrailerStage.REPLAY)
                TrailerStage.PREPARING -> current.tappedFrom?.let { TrailerUi(stage = it) } ?: TrailerUi()
                else -> current.copy(notice = null)
            }
        }
    }

    private fun releasePlayer() {
        val player = player ?: return
        this.player = null
        player.release()
    }

    companion object {
        const val AUTOPLAY_DELAY_MS = 1_000L
        const val STALL_MS = 3_000L
        const val PROGRESS_TICK_MS = 250L
    }
}
