package dev.jellyboost.feature.settings.languages

import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.ApplicationScope
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.languages.LanguageCulture
import dev.jellyboost.core.network.languages.LanguagesRepository
import dev.jellyboost.core.network.languages.UserLanguageSettings
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.identity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A metadata-language choice and what follows it, run on the application's scope: the picker that asked may close
 * before the save answers, and the save, its bookkeeping and the track-language question still happen.
 */
@Singleton
class LanguageChoices
    @Inject
    internal constructor(
        private val repository: LanguagesRepository,
        private val offerHolder: TrackLanguageOfferHolder,
        private val sessionRepository: SessionRepository,
        @ApplicationScope private val scope: CoroutineScope,
    ) {
        /**
         * Saves [code] (`null`: the library default) with [current]'s ticks, then leaves the track-language question
         * when it applies. [cultures] spares a fetch when the picker already has the list. Completes once both are
         * done.
         */
        internal fun chooseMetadataLanguage(
            code: String?,
            current: UserLanguageSettings,
            cultures: List<LanguageCulture>?,
        ): Deferred<AppResult<UserLanguageSettings>> {
            val identity = sessionRepository.sessionState.value.identity
            val saved = repository.saveAsync(code, current.understoodLanguages)
            return scope.async {
                val result = saved.await()
                if (result is AppResult.Success && identity != null) {
                    offerTrackLanguages(identity, result.value.metadataLanguage, current.metadataLanguage, cultures)
                }
                result
            }
        }

        /** Without the server's list or the current preferences there is no question; the choice stands anyway. */
        private suspend fun offerTrackLanguages(
            identity: SessionIdentity,
            saved: String?,
            previous: String?,
            cultures: List<LanguageCulture>?,
        ) {
            if (saved == null || saved == previous) return
            val known = cultures ?: (repository.cultures() as? AppResult.Success)?.value
            val preferences =
                when (val result = repository.trackLanguagePreferences()) {
                    is AppResult.Success -> result.value
                    is AppResult.Failure -> {
                        Timber.w("No track-language offer: the preferences could not be read (%s)", result.error)
                        null
                    }
                }
            if (known == null || preferences == null) return
            trackLanguageOffer(saved, previous, preferences, known)?.let {
                offerHolder.post(PendingTrackLanguageOffer(identity, it))
            }
        }
    }
