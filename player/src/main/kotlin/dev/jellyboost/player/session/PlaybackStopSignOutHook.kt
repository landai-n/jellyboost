package dev.jellyboost.player.session

import dagger.Lazy
import dev.jellyboost.core.common.music.MusicPlaybackState
import dev.jellyboost.core.common.playback.ActivePlayback
import dev.jellyboost.core.common.playback.NowPlaying
import dev.jellyboost.core.network.SignOutHook
import dev.jellyboost.player.music.MusicPlaybackController
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stops whatever is playing while the session it plays under is still valid, so the stop report — and with
 * it the outgoing account's resume position — lands on the server the item came from. Leaving a session
 * any other way would leave a film or a music queue of one account's server playing, and reporting, under
 * the next account's.
 *
 * Runs on sign-out, on an account switch and on a sign-in that replaces an active account.
 */
@Singleton
internal class PlaybackStopSignOutHook
    @Inject
    constructor(
        private val handover: PlaybackHandover,
        // Lazy: the controller reaches `SessionRepository`, which holds every sign-out hook.
        private val music: Lazy<MusicPlaybackController>,
    ) : SignOutHook {
        override suspend fun onSignOut() {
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
    ) : ActivePlayback {
        override fun current(): NowPlaying? =
            if (handover.currentOwner == PlaybackKind.VIDEO) {
                NowPlaying(NowPlaying.Kind.VIDEO, title = null)
            } else {
                (music.state.value as? MusicPlaybackState.Active)
                    ?.takeIf { it.isPlaying && !it.parked }
                    ?.let { NowPlaying(NowPlaying.Kind.MUSIC, title = it.currentItem?.name) }
            }
    }
