package dev.jellyboost.player.session

import androidx.media3.common.Player
import dev.jellyboost.player.model.PlaybackMediaItemSpec
import dev.jellyboost.player.model.PlaybackMediaSource
import dev.jellyboost.player.model.PlaybackSnapshot
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

/**
 * A [PlayerHandle] that records what it was asked to do — lets tests exercise resolving,
 * reporting, falling back, and re-resolve sequencing without an ExoPlayer, which cannot exist
 * off a device.
 */
internal class FakePlayerHandle : PlayerHandle {
    private val _events =
        MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override val events: Flow<PlayerEvent> = _events

    override val player: Player? = null

    /** Every [prepare] call, oldest first. */
    val prepared = mutableListOf<PreparedItem>()

    var stopped = false
        private set

    /** How many times [release] was called — the count is what pins its idempotent call sites. */
    var releaseCount = 0
        private set

    var snapshot = PlaybackSnapshot()

    /** SyncPlay's in-group rule claims *no* local playback call was ever made — a count, not a flag. */
    var playCount = 0
        private set

    var pauseCount = 0
        private set

    /** Every position [seekTo] was asked for, oldest first. */
    val seekedToMs = mutableListOf<Long>()

    /** `true` when nothing has touched the transport since the handle was created or [resetCalls]. */
    val hadNoTransportCalls: Boolean
        get() = playCount == 0 && pauseCount == 0 && seekedToMs.isEmpty() && prepared.isEmpty() && !stopped

    /** Forgets recorded calls, so a test can assert about one phase of a longer scenario. */
    fun resetCalls() {
        playCount = 0
        pauseCount = 0
        seekedToMs.clear()
        prepared.clear()
        stopped = false
    }

    /** What [selectAudioTrack] / [selectSubtitleTrack] should answer — `false` forces a re-resolve. */
    var trackSelectionSucceeds = true

    val selectedAudioIndices = mutableListOf<Int>()
    val selectedSubtitleIndices = mutableListOf<Int?>()

    suspend fun emit(event: PlayerEvent) {
        _events.emit(event)
    }

    /** For a test with no coroutine of its own to suspend in; the buffer takes it synchronously. */
    fun tryEmit(event: PlayerEvent) {
        check(_events.tryEmit(event)) { "The fake's event buffer is full" }
    }

    /**
     * Moved by [prepare], [play] and [pause] as a real player's is, and writable so a test can be a
     * receiver whose intent and snapshot disagree — playing, while its reading is invalid.
     */
    override var playWhenReady: Boolean = false

    override fun prepare(
        spec: PlaybackMediaItemSpec,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        prepared += PreparedItem(spec, startPositionMs, playWhenReady)
        this.playWhenReady = playWhenReady
    }

    /** Recorded as the real cast handle records it; writable so a coordinator test can load "another film". */
    override var preparedSource: PlaybackMediaSource? = null

    override fun prepare(
        source: PlaybackMediaSource,
        spec: PlaybackMediaItemSpec,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ) {
        preparedSource = source
        prepare(spec, startPositionMs, playWhenReady)
    }

    /** `false` makes this a handle that cannot queue intros — a receiver's answer. */
    var queuesIntros = true

    /** The intros of every [prepareWithIntros] that queued them, oldest first. */
    val preparedIntros = mutableListOf<List<PlaybackMediaItemSpec>>()

    /** How many times [skipToFeature] moved the player. */
    var skipsToFeature = 0
        private set

    override fun prepareWithIntros(
        intros: List<PlaybackMediaItemSpec>,
        source: PlaybackMediaSource,
        spec: PlaybackMediaItemSpec,
        playWhenReady: Boolean,
    ): Boolean {
        if (!queuesIntros) return super.prepareWithIntros(intros, source, spec, playWhenReady)
        preparedIntros += intros
        preparedSource = source
        prepare(spec, startPositionMs = 0L, playWhenReady = playWhenReady)
        // As the real player does: the reading is of the first intro until the playlist moves on.
        snapshot = snapshot.copy(mediaId = intros.firstOrNull()?.mediaId)
        return true
    }

    /**
     * Runs inside [skipToFeature], after the move: ExoPlayer delivers the seek's item transition from inside
     * `seekTo`, before the call returns, and a test sets this to be that delivery.
     */
    var duringSkip: () -> Unit = {}

    override fun skipToFeature(): Boolean {
        if (preparedIntros.isEmpty()) return false
        skipsToFeature++
        snapshot = PlaybackSnapshot(mediaId = preparedSource?.itemId?.toString(), isPlaying = snapshot.isPlaying)
        duringSkip()
        return true
    }

    /** How many times [dropIntros] was called. */
    var droppedIntros = 0
        private set

    override fun dropIntros() {
        droppedIntros++
    }

    /**
     * Writable so a test can be a receiver left paused under a masked `playWhenReady = true`;
     * cleared by [play], as a receiver that received the play no longer is.
     */
    override var isSettledPaused: Boolean = false

    override fun play() {
        playCount++
        playWhenReady = true
        isSettledPaused = false
        snapshot = snapshot.copy(isPlaying = true)
    }

    override fun pause() {
        pauseCount++
        playWhenReady = false
        snapshot = snapshot.copy(isPlaying = false)
    }

    override fun seekTo(positionMs: Long) {
        seekedToMs += positionMs
        snapshot = snapshot.copy(positionMs = positionMs)
    }

    override fun snapshot(): PlaybackSnapshot = snapshot

    override fun selectAudioTrack(
        source: PlaybackMediaSource,
        jellyfinIndex: Int,
    ): Boolean {
        selectedAudioIndices += jellyfinIndex
        return trackSelectionSucceeds
    }

    override fun selectSubtitleTrack(
        source: PlaybackMediaSource,
        jellyfinIndex: Int?,
    ): Boolean {
        selectedSubtitleIndices += jellyfinIndex
        return trackSelectionSucceeds
    }

    /** Every rate [setPlaybackSpeed] was asked for, oldest first. */
    val playbackSpeeds = mutableListOf<Float>()

    override fun setPlaybackSpeed(speed: Float) {
        playbackSpeeds += speed
    }

    /** Writable so a test can be a receiver with no playback rate; `true` matches every local player. */
    override var supportsPlaybackSpeed: Boolean = true

    override fun stop() {
        stopped = true
        // As the cast handle does: a stopped player describes nothing.
        preparedSource = null
    }

    override fun release() {
        releaseCount++
    }

    data class PreparedItem(
        val spec: PlaybackMediaItemSpec,
        val startPositionMs: Long,
        val playWhenReady: Boolean,
    )
}
