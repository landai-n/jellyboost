package dev.jellyboost.feature.settings.languages

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.languages.LanguageCulture
import dev.jellyboost.core.network.languages.LanguagesRepository
import dev.jellyboost.core.network.languages.LanguagesState
import dev.jellyboost.core.network.languages.UserLanguageSettings
import dev.jellyboost.core.network.model.identity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import javax.inject.Inject

/** Whether the server's language list has arrived. */
enum class CulturesStatus { LOADING, READY, FAILED }

/** A failed save, told once; [id] keeps two identical failures in a row from reading as one. */
@Immutable
data class PickerMessage(
    val failure: SaveFailure,
    val id: Long,
)

/**
 * Both language pickers. Names and order are worked out at draw time in the device's language; this holds codes.
 *
 * @property understoodLanguages the ticks as drawn: the user's latest ones while they are being saved.
 */
@Immutable
data class LanguagePickerUiState(
    val present: Boolean = false,
    val online: Boolean = true,
    val known: Boolean = false,
    val metadataLanguage: String? = null,
    val libraryLanguages: List<String> = emptyList(),
    val understoodLanguages: List<String> = emptyList(),
    val cultures: List<LanguageCulture> = emptyList(),
    val culturesStatus: CulturesStatus = CulturesStatus.LOADING,
    val filter: String = "",
    val saving: Boolean = false,
    val message: PickerMessage? = null,
) {
    /** Nothing can be changed before the server's values are known, or while it cannot be reached. */
    val canChange: Boolean get() = present && online && known
}

/**
 * The "Language" and "Languages I understand" pickers. Every change is sent at once:
 * - a language choice saves, may leave a track-language offer for the Languages page, and closes the picker
 *   ([done]); while it is in flight further choices are ignored;
 * - each tick sends the whole list in tick order. Ticks are drawn at once and sent one request at a time, each
 *   carrying the latest list, so a quick run of ticks ends with the server holding the last one.
 *
 * A failed save shows the server's value again. A transient failure ([SaveFailure.TRANSIENT]) offers to send the
 * same change again; a refused one reads the server's value afresh. A 404 makes the surface absent: the screen
 * leaves on its own.
 */
@HiltViewModel
class LanguagePickerViewModel
    @Inject
    constructor(
        private val repository: LanguagesRepository,
        private val offerHolder: TrackLanguageOfferHolder,
        private val sessionRepository: SessionRepository,
        private val savedStateHandle: SavedStateHandle,
    ) : ViewModel() {
        private val cultures = MutableStateFlow<List<LanguageCulture>?>(null)
        private val culturesFailed = MutableStateFlow(false)

        /** The ticks not yet confirmed by the server; `null` follows the server. */
        private val pendingTicks = MutableStateFlow<List<String>?>(null)
        private var tickVersion = 0L
        private val tickSaves = Mutex()

        private val saving = MutableStateFlow(false)
        private val message = MutableStateFlow<PickerMessage?>(null)
        private var messageCount = 0L
        private var retryFailed: (() -> Unit)? = null

        private val doneEvents = Channel<Unit>(Channel.BUFFERED)

        /** Fires when a language was chosen and saved: the picker closes. */
        val done: Flow<Unit> = doneEvents.receiveAsFlow()

        val uiState: StateFlow<LanguagePickerUiState> =
            combine(
                repository.state,
                combine(cultures, culturesFailed, ::Pair),
                pendingTicks,
                combine(saving, message, ::Pair),
                savedStateHandle.getStateFlow(FILTER_KEY, ""),
            ) { state, (cultureList, failed), ticks, (isSaving, shown), filter ->
                val available = state as? LanguagesState.Available
                val settings = available?.settings
                LanguagePickerUiState(
                    present = available != null,
                    online = available?.online ?: false,
                    known = settings != null,
                    metadataLanguage = settings?.metadataLanguage,
                    libraryLanguages = settings?.libraryLanguages.orEmpty(),
                    understoodLanguages = ticks ?: settings?.understoodLanguages.orEmpty(),
                    cultures = cultureList.orEmpty(),
                    culturesStatus =
                        when {
                            cultureList != null -> CulturesStatus.READY
                            failed -> CulturesStatus.FAILED
                            else -> CulturesStatus.LOADING
                        },
                    filter = filter,
                    saving = isSaving,
                    message = shown,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MS), LanguagePickerUiState())

        init {
            loadCultures()
        }

        fun setFilter(text: String) {
            savedStateHandle[FILTER_KEY] = text
        }

        fun retryCultures() {
            if (culturesFailed.value) loadCultures()
        }

        /** [code] `null` is the library default. */
        fun chooseMetadataLanguage(code: String?) {
            val current = currentSettings() ?: return
            if (saving.value) return
            if (code == current.metadataLanguage) {
                doneEvents.trySend(Unit)
                return
            }
            saving.value = true
            viewModelScope.launch {
                val result = repository.save(code, current.understoodLanguages)
                when (result) {
                    is AppResult.Success -> {
                        offerTrackLanguages(saved = result.value.metadataLanguage, previous = current.metadataLanguage)
                        saving.value = false
                        doneEvents.send(Unit)
                    }

                    is AppResult.Failure -> {
                        saving.value = false
                        failed(result.error) { chooseMetadataLanguage(code) }
                    }
                }
            }
        }

        fun toggleUnderstood(code: String) {
            val current = currentSettings() ?: return
            val ticks = pendingTicks.value ?: current.understoodLanguages
            val ticked = ticks.any { baseLanguage(it) == baseLanguage(code) }
            setTicks(if (ticked) ticks.filterNot { baseLanguage(it) == baseLanguage(code) } else ticks + code)
        }

        /** Sends the change that last failed again. */
        fun retry() {
            val again = retryFailed ?: return
            retryFailed = null
            again()
        }

        fun messageShown() {
            message.value = null
        }

        private fun setTicks(ticks: List<String>) {
            pendingTicks.value = ticks
            val version = ++tickVersion
            viewModelScope.launch {
                tickSaves.withLock {
                    if (version != tickVersion) return@withLock
                    val current = currentSettings() ?: return@withLock
                    when (val result = repository.save(current.metadataLanguage, ticks)) {
                        is AppResult.Success -> if (version == tickVersion) pendingTicks.value = null
                        is AppResult.Failure ->
                            if (version == tickVersion) {
                                pendingTicks.value = null
                                failed(result.error) { setTicks(ticks) }
                            }
                    }
                }
            }
        }

        private fun failed(
            error: AppError,
            again: () -> Unit,
        ) {
            Timber.w("Could not save the languages: %s", error::class.simpleName)
            val failure = error.saveFailure() ?: return
            retryFailed = again.takeIf { failure == SaveFailure.TRANSIENT }
            if (failure == SaveFailure.PERMANENT) repository.refresh()
            message.value = PickerMessage(failure, ++messageCount)
        }

        /** Never blocks the close: without the server's list or the current preferences, there is no offer. */
        private suspend fun offerTrackLanguages(
            saved: String?,
            previous: String?,
        ) {
            if (saved == null || saved == previous) return
            val identity = sessionRepository.sessionState.value.identity ?: return
            val known = cultures.value ?: (repository.cultures() as? AppResult.Success)?.value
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

        private fun loadCultures() {
            culturesFailed.value = false
            viewModelScope.launch {
                when (val result = repository.cultures()) {
                    is AppResult.Success -> cultures.value = result.value
                    is AppResult.Failure -> {
                        Timber.w("Could not read the server's languages: %s", result.error)
                        culturesFailed.value = true
                    }
                }
            }
        }

        private fun currentSettings(): UserLanguageSettings? {
            val state = repository.state.value as? LanguagesState.Available ?: return null
            return state.settings?.takeIf { state.online }
        }

        private companion object {
            const val FILTER_KEY = "languageFilter"
            const val SUBSCRIPTION_TIMEOUT_MS = 5_000L
        }
    }
