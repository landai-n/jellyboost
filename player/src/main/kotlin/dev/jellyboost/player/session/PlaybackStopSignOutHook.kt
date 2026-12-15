package dev.jellyboost.player.session

import dagger.Lazy
import dev.jellyboost.core.common.music.MusicPlaybackState
import dev.jellyboost.core.common.playback.ActivePlayback
import dev.jellyboost.core.common.playback.NowPlaying
import dev.jellyboost.core.common.playback.PlaybackActivity
import dev.jellyboost.core.network.SignOutHook
import dev.jellyboost.player.cast.CastAvailability
import dev.jellyboost.player.cast.CastDeviceState
import dev.jellyboost.player.cast.CastSessionCoordinator
import dev.jellyboost.player.music.MusicPlaybackController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stops whatever is playing while the session it plays under is still valid, so the stop report — and with
 * it the outgoing account's resume position — lands on the server the item came from. Leaving a session
 * any other way would leave a film or a music queue of one account's server playing, and reporting, under
 * the next account's.
 *
 * Runs on sign-out, on an account switch and on a sign-in that replaces an active account. A film left
 * casting with no screen open is one of these too: its reports would otherwise carry on through the
 * re-pointed client ([CastSessionCoordinator.endDetachedForSessionLeave]).
 */
@Singleton
internal class PlaybackStopSignOutHook
    @Inject
    constructor(
        private val handover: PlaybackHandover,
        // Lazy: the controller reaches `SessionRepository`, which holds every sign-out hook.
        private val music: Lazy<MusicPlaybackController>,
        private val cast: Lazy<CastSessionCoordinator>,
    ) : SignOutHook {
        override suspend fun onSignOut() {
            cast.get().endDetachedForSessionLeave()
            handover.stopOwner(PlaybackKind.VIDEO)
            // Clears a parked queue too: it is the outgoing account's queue, from its server.
            music.get().stopAndAwait()
        }
    }

@Singleton
internal class HandoverActivePlayback
    @Inject
    constructor(
        private val handover: PlaybackHandover,
        private val music: MusicPlaybackController,
        private val cast: Lazy<CastSessionCoordinator>,
    ) : ActivePlayback {
        override fun current(): NowPlaying? {
            // A film playing on the television with no screen open is still this session's playback.
            val detached = cast.get().detached.value
            return if (detached != null) {
                NowPlaying(NowPlaying.Kind.VIDEO, title = detached.metadata.title)
            } else if (handover.currentOwner == PlaybackKind.VIDEO) {
                NowPlaying(NowPlaying.Kind.VIDEO, title = null)
            } else {
                (music.state.value as? MusicPlaybackState.Active)
                    ?.takeIf { it.isPlaying && !it.parked }
                    ?.let { NowPlaying(NowPlaying.Kind.MUSIC, title = it.currentItem?.name) }
            }
        }
    }

@Singleton
internal class HandoverPlaybackActivity
    @Inject
    constructor(
        private val handover: PlaybackHandover,
        private val music: MusicPlaybackController,
        private val cast: Lazy<CastSessionCoordinator>,
        private val castAvailability: CastAvailability,
    ) : PlaybackActivity {
        override val busy: Flow<Boolean>
            get() =
                combine(
                    handover.owners,
                    music.state,
                    cast.get().detached,
                    castAvailability.state,
                ) { owner, music, detached, cast ->
                    owner == PlaybackKind.VIDEO ||
                        detached != null ||
                        cast is CastDeviceState.Connected ||
                        (music as? MusicPlaybackState.Active)?.let { it.isPlaying && !it.parked } == true
                }.distinctUntilChanged()
    }
