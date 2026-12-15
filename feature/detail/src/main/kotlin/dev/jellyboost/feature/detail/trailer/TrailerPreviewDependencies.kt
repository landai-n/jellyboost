package dev.jellyboost.feature.detail.trailer

import dev.jellyboost.core.common.playback.PlaybackActivity
import dev.jellyboost.core.common.trailers.PreviewEnvironment
import dev.jellyboost.core.common.trailers.TrailerPreferences
import dev.jellyboost.core.common.trailers.TrailerRepository
import dev.jellyboost.core.ui.trailer.TrailerPreviewPlayerFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

/** What a page's [DetailTrailer] is built from, injected as one so the page's ViewModel grows by one parameter. */
class TrailerPreviewDependencies
    @Inject
    constructor(
        private val trailers: TrailerRepository,
        private val preferences: TrailerPreferences,
        private val environment: PreviewEnvironment,
        private val playback: PlaybackActivity,
        private val playerFactory: TrailerPreviewPlayerFactory,
    ) {
        internal fun trailer(
            subject: Flow<TrailerSubject?>,
            scope: CoroutineScope,
        ): DetailTrailer = DetailTrailer(trailers, preferences, environment, playback, playerFactory, subject, scope)
    }
