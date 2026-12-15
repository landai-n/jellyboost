package dev.jellyboost.feature.discover

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.discover.DiscoverMeta
import dev.jellyboost.core.common.discover.DiscoverRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Whether the Discover destination exists for this session (its tab), and the services the home tiles show. */
@HiltViewModel
internal class DiscoverAvailabilityViewModel
    @Inject
    constructor(
        repository: DiscoverRepository,
        val launch: DiscoverLaunch,
    ) : ViewModel() {
        val meta: StateFlow<DiscoverMeta?> = repository.meta
    }
