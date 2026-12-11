package dev.jellyboost.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.Routes
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.feature.detail.VideoLaunch
import dev.jellyboost.feature.detail.VideoPlayLauncher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * [JellyfinNavHost]'s video plays, put through [VideoPlayLauncher]: a surface without a ViewModel of
 * its own (the home hero, a Downloads row) hands its tap here instead of navigating, so it plays for
 * the group exactly as the detail page does. Activity-scoped, resolved outside every destination,
 * like [SyncPlayLaunchViewModel]; each flow has exactly one collector.
 */
@HiltViewModel
class VideoLaunchViewModel
    @Inject
    constructor(
        private val launcher: VideoPlayLauncher,
    ) : ViewModel() {
        private val playerRoutes = Channel<Routes.Player>(Channel.BUFFERED)

        /** Solo plays only: a group play is opened by the server's answer, through `SyncPlayLaunchEffect`. */
        val openPlayer: Flow<Routes.Player> = playerRoutes.receiveAsFlow()

        private val groupPlays = Channel<Unit>(Channel.CONFLATED)

        /** One per play sent to the group, for the snackbar that says the ask went out. */
        val groupPlayRequested: Flow<Unit> = groupPlays.receiveAsFlow()

        private val refusedGroupPlays = Channel<Unit>(Channel.CONFLATED)

        /** One per group play that never reached the server: the tap opened nothing, and must say so. */
        val groupPlayRefused: Flow<Unit> = refusedGroupPlays.receiveAsFlow()

        fun play(
            itemId: String,
            startPositionTicks: Long,
            item: JellyfinItem?,
        ) {
            viewModelScope.launch {
                when (launcher.launch(itemId, startPositionTicks, item)) {
                    VideoLaunch.OPEN_PLAYER ->
                        playerRoutes.send(Routes.Player(itemId = itemId, startPositionTicks = startPositionTicks))

                    VideoLaunch.SENT_TO_GROUP -> groupPlays.send(Unit)

                    VideoLaunch.GROUP_REFUSED -> refusedGroupPlays.send(Unit)
                }
            }
        }
    }
