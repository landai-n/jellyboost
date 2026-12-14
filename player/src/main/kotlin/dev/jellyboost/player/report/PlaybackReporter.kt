package dev.jellyboost.player.report

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.connectivity.ConnectionStateProvider
import dev.jellyboost.data.userdata.UserDataRepository
import dev.jellyboost.player.PlayMethod
import dev.jellyboost.player.api.PlayerApi
import dev.jellyboost.player.di.DetachedPlayerScope
import dev.jellyboost.player.model.LocalPlaybackMediaSource
import dev.jellyboost.player.model.PlaybackMediaSource
import dev.jellyboost.player.model.PlaybackSnapshot
import dev.jellyboost.player.model.RemotePlaybackMediaSource
import dev.jellyboost.player.model.isOf
import dev.jellyboost.player.syncplay.SyncPlayStatusHolder
import dev.jellyboost.player.tracks.NO_SUBTITLES
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.RepeatMode
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps the server's idea of this session in step with the player's: the dashboard, the resume
 * position on every other client, and whether a transcode's ffmpeg process is still running.
 *
 * **The local write does not depend on the network** — every position also goes through
 * [UserDataRepository], which stores the row `toBeSynced = true` whether or not the server call went
 * out, so an airplane-mode session accumulates exactly the pending rows `UserDataSyncWorker` drains on
 * reconnect. Another server's download ([isForeignDownload], [MusicReportTarget.foreign]) writes the same
 * rows for the account that downloaded it ([UserDataRepository.writeForDownloadOwner]) and reports nothing
 * to any server: the one signed in to does not hold the item. A session opened under one account writes
 * nothing once another is current ([ReportSessionGuard]), whoever its rows belong to.
 *
 * The *server* half is skipped when there is nothing to tell ([serverTarget]): a
 * [LocalPlaybackMediaSource] played alone has no `playSessionId` and no encoder, and offline every
 * call would burn a connect timeout per five-second tick. The exception is a local file **in a
 * SyncPlay group**, which reports so the member is visible to the others — but never through
 * [stopTranscoding], since a file on disk started no encoder.
 */
@Singleton
internal class PlaybackReporter
    @Inject
    constructor(
        private val api: PlayerApi,
        private val userDataRepository: UserDataRepository,
        private val connectionState: ConnectionStateProvider,
        @DetachedPlayerScope private val detachedScope: CoroutineScope,
        /** Defaulted so a reporter built without SyncPlay gets exactly the solo behaviour. */
        private val syncPlay: SyncPlayStatusHolder = SyncPlayStatusHolder(),
        /** Defaulted so a reporter built without a session refuses nothing. */
        private val guard: ReportSessionGuard = ReportSessionGuard.Unguarded,
    ) {
        /**
         * Called where a session commits to playing [itemId], before anything suspends or is launched: every
         * report of that play, its start included, is judged against the session current here
         * ([ReportSessionGuard]). Recorded any later, a stop landing first would be judged against whichever
         * play of the item came before.
         */
        fun sessionOpened(itemId: UUID) {
            guard.opened(itemId.toString())
        }

        /**
         * [repeatMode] and [playbackOrder] default to what a film always is; music passes its own. Refused once
         * the session the play opened under ([sessionOpened]) is no longer current.
         */
        suspend fun reportStart(
            source: PlaybackMediaSource,
            snapshot: PlaybackSnapshot,
            repeatMode: RepeatMode = RepeatMode.REPEAT_NONE,
            playbackOrder: PlaybackOrder = PlaybackOrder.DEFAULT,
        ) {
            introCloses.withLock { }
            if (!guard.stillCurrent(source.itemId.toString())) {
                Timber.w("Refusing a start for %s: it opened under another session", source.itemId)
                return
            }
            val target = source.serverTarget() ?: return

            runReport("start") {
                api.reportPlaybackStart(
                    PlaybackStartInfo(
                        itemId = target.itemId,
                        playMethod = target.playMethod.toSdk(),
                        playSessionId = target.playSessionId,
                        liveStreamId = target.liveStreamId,
                        mediaSourceId = target.mediaSourceId,
                        audioStreamIndex = target.selectedAudioIndex,
                        subtitleStreamIndex = target.selectedSubtitleIndex,
                        isPaused = !snapshot.isPlaying,
                        isMuted = false,
                        canSeek = true,
                        positionTicks = target.startPositionTicks,
                        repeatMode = repeatMode,
                        playbackOrder = playbackOrder,
                    ),
                )
            }
        }

        /**
         * The local write happens even when the server call fails or is skipped. A tick whose
         * snapshot is not [valid][PlaybackSnapshot.isValid] is skipped entirely: the player no
         * longer holds this source, so its position belongs to some other session.
         */
        suspend fun reportProgress(
            source: PlaybackMediaSource,
            snapshot: PlaybackSnapshot,
            repeatMode: RepeatMode = RepeatMode.REPEAT_NONE,
            playbackOrder: PlaybackOrder = PlaybackOrder.DEFAULT,
        ) {
            if (snapshot.hasEnded) return
            if (!guard.stillCurrent(source.itemId.toString())) {
                Timber.w("Refusing a progress tick for %s: it opened under another session", source.itemId)
                return
            }
            // Not valid: the player no longer holds this source. Not of it: the player holds several items (an
            // intro queued ahead of a film) and is on another one.
            if (!snapshot.isValid || !snapshot.isOf(source)) {
                Timber.d("Skipping a progress tick for %s: the reading is not of it", source.itemId)
                return
            }

            source.serverTarget()?.let { target ->
                runReport("progress") {
                    api.reportPlaybackProgress(
                        PlaybackProgressInfo(
                            itemId = target.itemId,
                            playMethod = target.playMethod.toSdk(),
                            playSessionId = target.playSessionId,
                            liveStreamId = target.liveStreamId,
                            mediaSourceId = target.mediaSourceId,
                            audioStreamIndex = target.selectedAudioIndex,
                            subtitleStreamIndex = target.selectedSubtitleIndex,
                            isPaused = !snapshot.isPlaying,
                            isMuted = false,
                            canSeek = true,
                            positionTicks = snapshot.positionTicks,
                            repeatMode = repeatMode,
                            playbackOrder = playbackOrder,
                        ),
                    )
                }
            }

            userDataRepository.record(source, UserDataRepository.Write.Position(snapshot.positionTicks))
        }

        /**
         * A transcode additionally has its encoding process killed; skipping that leaves stray
         * ffmpeg processes on the server.
         *
         * A stop whose snapshot is not [valid][PlaybackSnapshot.isValid] still closes the session
         * and kills the encoder — both are about the *session* — but carries no position and writes
         * nothing locally, since the reading is not this source's. It is sent **flagged `failed`**:
         * the server reads a stop without a position as "played to the end" and resets the item's
         * resume position to zero, while a failed stop leaves the user's data untouched. Callers that
         * hold a position they can vouch for (the last valid reading) pass that instead.
         */
        suspend fun reportStop(
            source: PlaybackMediaSource,
            snapshot: PlaybackSnapshot,
        ) {
            val key = source.itemId.toString()
            if (!guard.stillCurrent(key)) {
                Timber.w("Refusing a stop for %s: it opened under another session", source.itemId)
                return
            }
            // Another item's reading (an intro queued ahead of this one) is no evidence about this item at all,
            // not even that it ended.
            val foreign = !snapshot.isOf(source)
            if (foreign || !snapshot.isValid) {
                // An ended item has no position to lose: the server's "played to the end" is the truth.
                source.serverTarget()?.let {
                    sendStopReport(it, positionTicks = null, keepUserData = foreign || !snapshot.hasEnded)
                }
                stopTranscoding(source)
                return
            }

            val positionTicks = if (snapshot.hasEnded) source.runTimeTicks else snapshot.positionTicks

            val reported = source.serverTarget()?.let { sendStopReport(it, positionTicks) } == true

            stopTranscoding(source)

            when {
                snapshot.hasEnded -> userDataRepository.record(source, UserDataRepository.Write.Played(played = true))
                // The server already applied it, its resume threshold included: pushing it again would undo that.
                reported -> userDataRepository.setReportedPosition(source.itemId.toString(), positionTicks)
                else -> userDataRepository.record(source, UserDataRepository.Write.Position(positionTicks))
            }
        }

        /**
         * `viewModelScope` is already cancelled by the time `onCleared` runs, so a stop report
         * launched there would be dropped — taking the resume position and the ffmpeg kill with it.
         */
        fun reportStopDetached(
            source: PlaybackMediaSource,
            snapshot: PlaybackSnapshot,
        ) {
            detachedScope.launch { reportStop(source, snapshot) }
        }

        /**
         * An intro queued ahead of a feature, reported **as its own item** with its own play session, as
         * jellyfin-web reports one. Server only: an intro writes nothing into the local watch state, which
         * holds resume positions the user cares about, and sends no progress ticks — its stop carries the
         * one position the server needs.
         */
        suspend fun reportIntroStart(intro: PlaybackMediaSource) {
            if (intro.isForeignDownload) return
            introCloses.withLock { }
            if (!guard.stillCurrent(intro.itemId.toString())) return
            val target = intro.serverTarget() ?: return
            runReport("intro start") {
                api.reportPlaybackStart(
                    PlaybackStartInfo(
                        itemId = target.itemId,
                        playMethod = target.playMethod.toSdk(),
                        playSessionId = target.playSessionId,
                        liveStreamId = target.liveStreamId,
                        mediaSourceId = target.mediaSourceId,
                        isPaused = false,
                        isMuted = false,
                        canSeek = true,
                        positionTicks = 0L,
                        repeatMode = RepeatMode.REPEAT_NONE,
                        playbackOrder = PlaybackOrder.DEFAULT,
                    ),
                )
            }
        }

        /**
         * [reportIntroStart]'s close, and its encoder's kill. A reading that is not of [intro] — the player
         * has already moved on, or it is invalid — closes the session without a position and flagged
         * `failed`, so the server writes nothing for the intro either.
         */
        suspend fun reportIntroStop(
            intro: PlaybackMediaSource,
            snapshot: PlaybackSnapshot,
        ) {
            if (intro.isForeignDownload) return
            val key = intro.itemId.toString()
            if (!guard.stillCurrent(key)) {
                Timber.w("Refusing an intro stop for %s: it opened under another session", intro.itemId)
                return
            }
            val vouched = snapshot.isValid && snapshot.mediaId == key
            val positionTicks =
                when {
                    !vouched -> null
                    snapshot.hasEnded -> intro.runTimeTicks
                    else -> snapshot.positionTicks
                }
            intro.serverTarget()?.let { sendStopReport(it, positionTicks, keepUserData = !vouched) }
            stopTranscoding(intro)
        }

        /**
         * Closes an intro phase that is over before its feature started: [playing] — the intro on screen, if
         * any — stopped as itself, then the encoders of [abandoned] killed. A playlist buffers its next entry
         * before that entry's turn, so a later intro or the feature itself can have a transcode running that
         * no stop report would ever reach. Detached for the same reason [reportStopDetached] is.
         */
        fun closeIntrosDetached(
            playing: PlaybackMediaSource?,
            snapshot: PlaybackSnapshot,
            abandoned: List<PlaybackMediaSource>,
        ) {
            // Undispatched: the lane is taken here, synchronously, so a start the caller launches next cannot
            // get ahead of this close ([introCloses]).
            detachedScope.launch(start = CoroutineStart.UNDISPATCHED) {
                introCloses.withLock {
                    playing?.let { reportIntroStop(it, snapshot) }
                    abandoned.forEach { stopTranscoding(it) }
                }
            }
        }

        /**
         * Held by every [closeIntrosDetached] while it sends, and passed through by both start reports, which so
         * go out only after every intro close handed over before them. The stock server's stop clears the
         * session's "now playing" whichever item it names, so a stop landing after the next item's start — the
         * next intro, or the film — would blank it.
         */
        private val introCloses = Mutex()

        /**
         * Membership and [playSessionId] are passed in rather than read from [SyncPlayStatusHolder]:
         * by the time a group ending can be observed, `inGroup` is already `false` and the holder's
         * id has been cleared by the controller's teardown.
         *
         * Server-only: playback carries on solo, so the progress ticker keeps writing the position.
         */
        suspend fun reportGroupExitStop(
            source: PlaybackMediaSource,
            snapshot: PlaybackSnapshot,
            playSessionId: String?,
        ) {
            if (source !is LocalPlaybackMediaSource || source.foreign) return
            val target = source.serverTarget(inGroup = true)?.copy(playSessionId = playSessionId) ?: return
            sendStopReport(target, snapshot.positionTicks)
        }

        /**
         * Remote sources only, group or no group: a [LocalPlaybackMediaSource] is direct play off
         * this device's storage, so there is no ffmpeg process anywhere to kill.
         */
        @Suppress(
            "ReturnCount",
        )
        suspend fun stopTranscoding(source: PlaybackMediaSource) {
            if (source !is RemotePlaybackMediaSource) return
            val target = source.serverTarget() ?: return
            if (target.playMethod != PlayMethod.TRANSCODE) return
            val playSessionId = target.playSessionId ?: return

            val deviceId = api.deviceId
            if (deviceId == null) {
                Timber.w("No device id; cannot stop the encoding process for %s", playSessionId)
                return
            }
            runReport("stopEncoding") {
                api.stopEncodingProcess(deviceId = deviceId, playSessionId = playSessionId)
            }
        }

        /**
         * [currentSource] and [snapshot] are read fresh on every tick rather than captured, so the
         * loop survives a re-resolve without being torn down and restarted.
         */
        fun startReporting(
            scope: CoroutineScope,
            currentSource: () -> PlaybackMediaSource?,
            snapshot: () -> PlaybackSnapshot,
        ): Job =
            scope.launch {
                while (true) {
                    delay(PROGRESS_INTERVAL)
                    val source = currentSource() ?: continue
                    reportProgress(source, snapshot())
                }
            }

        /**
         * A parallel entry point rather than a `PlaybackMediaSource`: a queue entry carries no track
         * selections, no live stream and no resume negotiation, and it *does* carry the queue's
         * repeat and shuffle modes. The plumbing underneath is shared, so the two cannot drift.
         */
        suspend fun reportMusicStart(
            target: MusicReportTarget,
            positionTicks: Long,
            isPaused: Boolean,
            repeatMode: RepeatMode,
            playbackOrder: PlaybackOrder,
        ) {
            if (!guard.stillCurrent(target.itemId.toString())) return
            val server = target.serverTarget(positionTicks) ?: return
            runReport("music start") {
                api.reportPlaybackStart(
                    PlaybackStartInfo(
                        itemId = server.itemId,
                        playMethod = server.playMethod.toSdk(),
                        playSessionId = server.playSessionId,
                        mediaSourceId = server.mediaSourceId,
                        isPaused = isPaused,
                        isMuted = false,
                        canSeek = true,
                        positionTicks = positionTicks,
                        repeatMode = repeatMode,
                        playbackOrder = playbackOrder,
                    ),
                )
            }
        }

        /** The local write-through follows the same rules as video's. */
        suspend fun reportMusicProgress(
            target: MusicReportTarget,
            positionTicks: Long,
            isPaused: Boolean,
            repeatMode: RepeatMode,
            playbackOrder: PlaybackOrder,
        ) {
            if (!guard.stillCurrent(target.itemId.toString())) return
            target.serverTarget(positionTicks)?.let { server ->
                runReport("music progress") {
                    api.reportPlaybackProgress(
                        PlaybackProgressInfo(
                            itemId = server.itemId,
                            playMethod = server.playMethod.toSdk(),
                            playSessionId = server.playSessionId,
                            mediaSourceId = server.mediaSourceId,
                            isPaused = isPaused,
                            isMuted = false,
                            canSeek = true,
                            positionTicks = positionTicks,
                            repeatMode = repeatMode,
                            playbackOrder = playbackOrder,
                        ),
                    )
                }
            }
            userDataRepository.record(
                target.itemId,
                target.ownerServerId,
                UserDataRepository.Write.Position(positionTicks),
            )
        }

        /**
         * Symmetrical with [reportStop]: a track that *finished* is marked played and reported at its
         * full runtime, one left mid-way keeps its position.
         */
        suspend fun reportMusicStop(
            target: MusicReportTarget,
            positionTicks: Long,
            hasEnded: Boolean,
        ) {
            val key = target.itemId.toString()
            if (!guard.stillCurrent(key)) return
            val reportedTicks = if (hasEnded) target.runTimeTicks else positionTicks
            val reported = target.serverTarget(reportedTicks)?.let { sendStopReport(it, reportedTicks) } == true
            stopMusicTranscoding(target)
            when {
                hasEnded ->
                    userDataRepository.record(
                        target.itemId,
                        target.ownerServerId,
                        UserDataRepository.Write.Played(played = true),
                    )

                reported -> userDataRepository.setReportedPosition(target.itemId.toString(), reportedTicks)

                else ->
                    userDataRepository.record(
                        target.itemId,
                        target.ownerServerId,
                        UserDataRepository.Write.Position(reportedTicks),
                    )
            }
        }

        private suspend fun stopMusicTranscoding(target: MusicReportTarget) {
            if (target.foreign || target.playMethod != PlayMethod.TRANSCODE) return
            val playSessionId = target.playSessionId ?: return
            val deviceId = api.deviceId
            if (deviceId == null) {
                Timber.w("No device id; cannot stop the encoding process for %s", playSessionId)
                return
            }
            runReport("music stopEncoding") {
                api.stopEncodingProcess(deviceId = deviceId, playSessionId = playSessionId)
            }
        }

        /**
         * The same two rules the video path applies. A music queue is never in a SyncPlay group —
         * that combination is refused outright — so the group exception has no analogue here.
         */
        private fun MusicReportTarget.serverTarget(positionTicks: Long): ServerReportTarget? {
            if (playSessionId == null || foreign) return null
            if (!connectionState.state.value.isOnline) {
                Timber.d("Offline; skipping the server report for track %s", itemId)
                return null
            }
            return ServerReportTarget(
                itemId = itemId,
                mediaSourceId = mediaSourceId,
                playMethod = playMethod,
                playSessionId = playSessionId,
                liveStreamId = null,
                selectedAudioIndex = null,
                selectedSubtitleIndex = null,
                startPositionTicks = positionTicks,
            )
        }

        /**
         * @return whether the server accepted the report.
         * @param keepUserData sent as `failed`, the only field that stops the server writing the
         *   user's data at all — a stop with no position is otherwise taken as "played to the end,
         *   resume at zero".
         */
        private suspend fun sendStopReport(
            target: ServerReportTarget,
            positionTicks: Long?,
            keepUserData: Boolean = false,
        ) = runReport("stop") {
            api.reportPlaybackStopped(
                PlaybackStopInfo(
                    itemId = target.itemId,
                    positionTicks = positionTicks,
                    playSessionId = target.playSessionId,
                    liveStreamId = target.liveStreamId,
                    mediaSourceId = target.mediaSourceId,
                    failed = keepUserData,
                ),
            )
        }

        /**
         * @param inGroup overridable for exactly one caller, [reportGroupExitStop]; every other path
         *   asks the holder.
         */
        private fun PlaybackMediaSource.serverTarget(inGroup: Boolean = syncPlay.inGroup.value): ServerReportTarget? {
            // In a group or not: the server signed in to does not hold another server's item.
            if (isForeignDownload) return null
            if (!connectionState.state.value.isOnline) {
                Timber.d("Offline; skipping the server report for %s", itemId)
                return null
            }
            return when (this) {
                is RemotePlaybackMediaSource -> toTarget(playSessionId, liveStreamId)

                is LocalPlaybackMediaSource ->
                    if (inGroup) {
                        // Minted by SyncPlayLocalSession; `null` (a failed mint) still reports.
                        toTarget(syncPlay.mintedPlaySessionId.value, liveStreamId = null)
                    } else {
                        Timber.d("Playing %s locally and alone; nothing to report to the server", itemId)
                        null
                    }
            }
        }

        /** Reporting is best effort: a failed report must never surface as a playback failure. */
        @Suppress("TooGenericExceptionCaught")
        /** @return whether [block] went through. */
        private suspend fun runReport(
            what: String,
            block: suspend () -> Unit,
        ): Boolean =
            try {
                block()
                true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.w(error, "Playback %s report failed", what)
                false
            }

        private companion object {
            /** What jellyfin-web sends, and roughly what the server expects. */
            val PROGRESS_INTERVAL = 5.seconds
        }
    }

/**
 * @param playSessionId `null` for a downloaded track, which reports nothing and has no encoder.
 * @param runTimeTicks the position a *completed* track's stop report carries. From the item, not the
 *   player: an HLS transcode's duration is an estimate until its last segment lands.
 * @param ownerServerId the server another server's download belongs to: see [isForeignDownload].
 */
data class MusicReportTarget(
    val itemId: UUID,
    val mediaSourceId: String,
    val playMethod: PlayMethod,
    val playSessionId: String?,
    val runTimeTicks: Long,
    val ownerServerId: UUID? = null,
) {
    val foreign: Boolean get() = ownerServerId != null
}

/**
 * A download of a server other than the signed-in one, played off the device. Nothing about it is
 * reported to the server signed in to, which does not hold the item; its local watch state is written
 * for the account that downloaded it, never the signed-in one, which would file it under the wrong account.
 */
internal val PlaybackMediaSource.isForeignDownload: Boolean
    get() = (this as? LocalPlaybackMediaSource)?.foreign == true

private val PlaybackMediaSource.downloadOwnerServerId: UUID?
    get() = (this as? LocalPlaybackMediaSource)?.takeIf { it.foreign }?.ownerServerId

private suspend fun UserDataRepository.record(
    source: PlaybackMediaSource,
    write: UserDataRepository.Write,
) {
    if (source.isForeignDownload && source.downloadOwnerServerId == null) {
        Timber.w("Refusing a user-data write for %s: another server's download with no owner", source.itemId)
        return
    }
    record(source.itemId, source.downloadOwnerServerId, write)
}

private fun PlaybackMediaSource.toTarget(
    playSessionId: String?,
    liveStreamId: String?,
): ServerReportTarget =
    ServerReportTarget(
        itemId = itemId,
        mediaSourceId = mediaSourceId,
        playMethod = playMethod,
        playSessionId = playSessionId,
        liveStreamId = liveStreamId,
        selectedAudioIndex = selectedAudioIndex,
        // Off is -1 on the wire, as jellyfin-web sends it: a server remembering subtitle choices stores
        // what a progress report says, and a stored `null` means "no choice" — its default comes back.
        selectedSubtitleIndex = selectedSubtitleIndex ?: NO_SUBTITLES,
        startPositionTicks = startPositionTicks,
    )

/** [ownerServerId] set: another server's download, written for the account its download row names. */
private suspend fun UserDataRepository.record(
    itemId: UUID,
    ownerServerId: UUID?,
    write: UserDataRepository.Write,
) {
    val id = itemId.toString()
    if (ownerServerId != null) {
        val written = writeForDownloadOwner(ownerServerId.toString(), id, write)
        if (written is AppResult.Failure) {
            Timber.w("Not recording %s for another server's download %s: %s", write, id, written.error)
        }
        return
    }
    when (write) {
        is UserDataRepository.Write.Played -> setPlayed(id, write.played)
        is UserDataRepository.Write.Position -> setPosition(id, write.positionTicks)
        is UserDataRepository.Write.Favorite -> setFavorite(id, write.favorite)
    }
}

/**
 * @param playSessionId `null` when a local file's mint failed; the server keys the session on the
 *   authenticated device, so a report without an id still lands.
 */
private data class ServerReportTarget(
    val itemId: UUID,
    val mediaSourceId: String,
    val playMethod: PlayMethod,
    val playSessionId: String?,
    val liveStreamId: String?,
    val selectedAudioIndex: Int?,
    val selectedSubtitleIndex: Int?,
    val startPositionTicks: Long,
)

private fun PlayMethod.toSdk(): org.jellyfin.sdk.model.api.PlayMethod =
    when (this) {
        PlayMethod.DIRECT_PLAY -> org.jellyfin.sdk.model.api.PlayMethod.DIRECT_PLAY
        PlayMethod.DIRECT_STREAM -> org.jellyfin.sdk.model.api.PlayMethod.DIRECT_STREAM
        PlayMethod.TRANSCODE -> org.jellyfin.sdk.model.api.PlayMethod.TRANSCODE
    }
