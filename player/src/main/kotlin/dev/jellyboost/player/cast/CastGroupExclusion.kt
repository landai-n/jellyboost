package dev.jellyboost.player.cast

import dagger.Lazy
import dev.jellyboost.player.syncplay.SyncPlayController
import dev.jellyboost.player.syncplay.SyncPlayState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** The SyncPlay half of "Cast and SyncPlay are mutually exclusive", as `CastSessionCoordinator` enforces it. */
internal interface CastGroupExclusion {
    /**
     * In a group, or on the way into or back into one. A pending join counts: one that lands after a
     * session started would otherwise put a casting device in a group.
     */
    val isInGroup: Boolean

    /** [isInGroup] as it changes; a rising edge is a membership that began. */
    val membership: Flow<Boolean>

    /**
     * Leaves the group, a pending join or rejoin included, and with no group current forgets a lost
     * one: a remembered group taken back on the next foreground would put a casting device in it.
     */
    fun leaveForCast()
}

@Singleton
internal class SyncPlayCastExclusion
    @Inject
    constructor(
        // Lazy: the coordinator's graph must not depend on the SyncPlay one being constructible first.
        private val controller: Lazy<SyncPlayController>,
    ) : CastGroupExclusion {
        override val isInGroup: Boolean get() = controller.get().state.value !is SyncPlayState.Idle

        override val membership: Flow<Boolean>
            get() =
                controller
                    .get()
                    .state
                    .map { it !is SyncPlayState.Idle }
                    .distinctUntilChanged()

        override fun leaveForCast() {
            if (isInGroup) controller.get().leaveGroup() else controller.get().forgetLostMembership()
        }
    }

internal object NoCastGroupExclusion : CastGroupExclusion {
    override val isInGroup: Boolean = false

    override val membership: Flow<Boolean> = emptyFlow()

    override fun leaveForCast() = Unit
}
