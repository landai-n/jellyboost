package dev.jellyboost.feature.detail

import dev.jellyboost.core.common.getOrNull
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.syncplay.SyncPlaySession
import dev.jellyboost.data.JellyfinRepository
import javax.inject.Inject

/** What the caller of [VideoPlayLauncher.launch] does next. */
enum class VideoLaunch {
    /** Navigate to `Routes.Player`; nothing was sent anywhere. */
    OPEN_PLAYER,

    /**
     * Do **not** navigate. The group was asked, and the server's answer opens the player
     * (`SyncPlayController.launchRequests`). A player opened here instead would hold an item the
     * group knows nothing about, with its transport routed to the group: a Play button that only
     * ever sends an `Unpause` nobody answers.
     */
    SENT_TO_GROUP,

    /**
     * Do **not** navigate, and say so: the play was meant for the group but never reached the server.
     * Opening a solo player instead would put an item in front of the group it knows nothing about.
     */
    GROUP_REFUSED,
}

/**
 * The one decision between this device and the SyncPlay group for a video play the user starts.
 * Every surface that opens `Routes.Player` for something the user picked asks this first.
 */
class VideoPlayLauncher
    @Inject
    constructor(
        private val repository: JellyfinRepository,
        private val syncPlaySession: SyncPlaySession,
    ) {
        /**
         * Returns without suspending outside a group, so a solo launch (offline included) never
         * waits on the network.
         *
         * @param item the caller's copy when it has one: it saves a fetch, and its kind decides
         *   whether a group queue can hold it. A downloaded item is sent like any other — each
         *   member's player still resolves it, and this device's copy plays from disk.
         */
        suspend fun launch(
            itemId: String,
            startPositionTicks: Long,
            item: JellyfinItem? = null,
        ): VideoLaunch {
            if (syncPlaySession.activeGroup.value == null) return VideoLaunch.OPEN_PLAYER

            val target = item ?: repository.getItem(itemId).getOrNull()
            // A folder resolves Play to itself, which no group queue can hold: sending it would be
            // refused server-side and swallow the tap.
            if (target != null && !target.type.isPlayable) return VideoLaunch.OPEN_PLAYER

            val sent =
                syncPlaySession.playForGroup(
                    itemIds = groupQueue(itemId, target),
                    startPositionTicks = startPositionTicks,
                )
            return if (sent) VideoLaunch.SENT_TO_GROUP else VideoLaunch.GROUP_REFUSED
        }

        /**
         * The series-tail expansion is an **interop** requirement, not a UI choice: jellyfin-web's
         * `translateItemsForPlayback` expands a one-episode group queue locally (with
         * `EnableNextEpisodeAutoPlay`, the default), then `QueueCore` walks the server's playlist by
         * that expanded length, reads past the end of a one-entry playlist, throws, and drops the
         * update — so nobody's playback starts. Web never trips this on itself because it expands
         * before calling `SetNewQueue`. Movies are untouched; a single-item movie queue is verified
         * good.
         */
        private suspend fun groupQueue(
            itemId: String,
            item: JellyfinItem?,
        ): List<String> {
            val seriesId = item?.seriesId
            if (item?.type != ItemType.EPISODE || seriesId == null) return listOf(itemId)

            val episodes = repository.getSeriesEpisodes(seriesId).getOrNull().orEmpty()
            val index = episodes.indexOfFirst { it.id == itemId }
            return if (index >= 0) episodes.drop(index).map { it.id } else listOf(itemId)
        }
    }
