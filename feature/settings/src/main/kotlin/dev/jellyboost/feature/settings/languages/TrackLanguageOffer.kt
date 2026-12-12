package dev.jellyboost.feature.settings.languages

import androidx.compose.runtime.Immutable
import dev.jellyboost.core.network.languages.LanguageCulture
import dev.jellyboost.core.network.languages.TrackLanguagePreferences
import dev.jellyboost.core.network.model.SessionIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * After a new metadata language is saved: use it for the stock audio and/or subtitle preference too, each only
 * where the account has none.
 *
 * @property language the two-letter code, to name it.
 * @property code the ISO 639-2 code the preferences take.
 */
@Immutable
internal data class TrackLanguageOffer(
    val language: String,
    val code: String,
    val audio: Boolean,
    val subtitles: Boolean,
)

/**
 * The offer to make after [metadataLanguage] was saved over [previous], or `null`: only when the metadata language
 * changed to a language (not the library default), the server knows its three-letter code, and at least one of
 * the two preferences is empty. A preference that is set is never part of the offer.
 */
internal fun trackLanguageOffer(
    metadataLanguage: String?,
    previous: String?,
    preferences: TrackLanguagePreferences,
    cultures: List<LanguageCulture>,
): TrackLanguageOffer? {
    if (metadataLanguage.isNullOrBlank() || metadataLanguage == previous) return null
    val language = baseLanguage(metadataLanguage)
    val code =
        cultures
            .firstOrNull { it.twoLetterCode.equals(language, ignoreCase = true) && it.threeLetterCode != null }
            ?.threeLetterCode ?: return null
    val audio = preferences.audio.isNullOrBlank()
    val subtitles = preferences.subtitles.isNullOrBlank()
    return if (audio || subtitles) TrackLanguageOffer(language, code, audio, subtitles) else null
}

/**
 * The offer waiting to be answered, between the picker that saved the language and the Languages page that asks.
 * The picker is gone by the time the question is drawn, so the offer cannot live in its view model.
 */
@Singleton
class TrackLanguageOfferHolder
    @Inject
    constructor() {
        private val pending = MutableStateFlow<PendingTrackLanguageOffer?>(null)

        internal val offer: StateFlow<PendingTrackLanguageOffer?> = pending.asStateFlow()

        internal fun post(offer: PendingTrackLanguageOffer) {
            pending.value = offer
        }

        /** Only clears [offer] if it is still the one pending, so a newer offer is never dropped by an older answer. */
        internal fun clear(offer: PendingTrackLanguageOffer) {
            pending.compareAndSet(offer, null)
        }
    }

/** An offer, and the session it was made for: a switch makes it nobody's. */
internal data class PendingTrackLanguageOffer(
    val identity: SessionIdentity,
    val offer: TrackLanguageOffer,
)
