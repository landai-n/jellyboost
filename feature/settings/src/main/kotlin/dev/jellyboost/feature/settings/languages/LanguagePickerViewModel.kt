package dev.jellyboost.feature.settings.languages

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.languages.LanguageCulture
import dev.jellyboost.core.network.languages.LanguagesRepository
import dev.jellyboost.core.network.languages.LanguagesState
import dev.jellyboost.core.network.languages.UserLanguageSettings
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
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
 * @property present the server's languages can be drawn.
 * @property gone the server answered that it has no languages after all: the picker leaves.
 * @property understoodLanguages the ticks as drawn: the user's latest ones while they are being saved.
 * @property openedTicks the ticks when the picker opened. The "Ticked" section keeps this order and membership
 *   while the picker is open, so a tick never moves a row from under the finger or the screen reader's focus.
 */
@Immutable
data class LanguagePickerUiState(
    val present: Boolean = false,
    val gone: Boolean = false,
    val online: Boolean = true,
    val known: Boolean = false,
    val metadataLanguage: String? = null,
    val libraryLanguages: List<String> = emptyList(),
    val understoodLanguages: List<String> = emptyList(),
    val openedTicks: List<String> = emptyList(),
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
 * The "Language" and "Languages I understand" pickers. Every change is sent at once through
 * [LanguagesRepository.saveAsync], which runs saves in order on the application's scope: leaving the picker never
 * drops one.
 * - a language choice saves, may leave a track-language question for the Languages page ([LanguageChoices]), and
 *   closes the picker ([done]); while it is in flight further choices are ignored. Choosing the language already
 *   saved (a regional one included: "French" for `fr-CA`) closes without a request.
 * - each tick sends the whole list in tick order, drawn at once; the server ends with the last list drawn.
 *
 * A failed save shows the server's value again. A transient failure ([SaveFailure.TRANSIENT]) offers Retry, which
 * re-applies the changes that failed to the list as it is then, so a tick made since is kept; a refused one reads
 * the server's value afresh. A 404 makes the surface absent: the screen leaves on its own.
 */
@HiltViewModel
class LanguagePickerViewModel
    @Inject
    constructor(
        private val repository: LanguagesRepository,
        private val choices: LanguageChoices,
        private val savedStateHandle: SavedStateHandle,
    ) : ViewModel() {
        private val cultures = MutableStateFlow<List<LanguageCulture>?>(null)
        private val culturesFailed = MutableStateFlow(false)
        private val openedTicks = MutableStateFlow<List<String>?>(null)

        /** The ticks not yet confirmed by the server; `null` follows the server. */
        private val pendingTicks = MutableStateFlow<List<String>?>(null)
        private var tickVersion = 0L

        /** The changes in the ticks being drawn, oldest first: what a failure of the latest save leaves unsaved. */
        private var unconfirmedTicks: List<Tick> = emptyList()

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
                combine(pendingTicks, openedTicks, ::Pair),
                combine(saving, message, ::Pair),
                savedStateHandle.getStateFlow(FILTER_KEY, ""),
            ) { state, (cultureList, failed), (ticks, opened), (isSaving, shown), filter ->
                val available = state as? LanguagesState.Available
                val settings = available?.settings
                LanguagePickerUiState(
                    present = available != null,
                    gone = state == LanguagesState.Absent,
                    online = available?.online ?: false,
                    known = settings != null,
                    metadataLanguage = settings?.metadataLanguage,
                    libraryLanguages = settings?.libraryLanguages.orEmpty(),
                    understoodLanguages = ticks ?: settings?.understoodLanguages.orEmpty(),
                    openedTicks = opened ?: settings?.understoodLanguages.orEmpty(),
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
            viewModelScope.launch {
                val first = repository.state.first { (it as? LanguagesState.Available)?.settings != null }
                openedTicks.value = (first as? LanguagesState.Available)?.settings?.understoodLanguages
            }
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
            if (sameLanguage(code, current.metadataLanguage)) {
                doneEvents.trySend(Unit)
                return
            }
            saving.value = true
            val chosen = choices.chooseMetadataLanguage(code, current, cultures.value)
            viewModelScope.launch {
                val result = chosen.await()
                saving.value = false
                when (result) {
                    is AppResult.Success -> doneEvents.send(Unit)
                    is AppResult.Failure -> failed(result.error) { chooseMetadataLanguage(code) }
                }
            }
        }

        fun toggleUnderstood(code: String) {
            val current = currentSettings() ?: return
            val ticks = pendingTicks.value ?: current.understoodLanguages
            sendTicks(listOf(Tick(code, ticked = ticks.none { sameBase(it, code) })))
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

        private fun sendTicks(changes: List<Tick>) {
            val current = currentSettings() ?: return
            val drawn = pendingTicks.value ?: current.understoodLanguages
            val ticks = changes.fold(drawn) { list, tick -> list.with(tick) }
            if (ticks == drawn) return
            pendingTicks.value = ticks
            unconfirmedTicks = unconfirmedTicks + changes
            val version = ++tickVersion
            val saved = repository.saveAsync(current.metadataLanguage, ticks)
            viewModelScope.launch {
                val result = saved.await()
                if (version != tickVersion) return@launch
                pendingTicks.value = null
                val unsaved = unconfirmedTicks
                unconfirmedTicks = emptyList()
                if (result is AppResult.Failure) failed(result.error) { sendTicks(unsaved) }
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

/** One tick or untick, re-appliable to whatever list is current. */
private data class Tick(
    val code: String,
    val ticked: Boolean,
)

private fun sameBase(
    a: String,
    b: String,
) = baseLanguage(a) == baseLanguage(b)

private fun List<String>.with(tick: Tick): List<String> {
    val without = filterNot { sameBase(it, tick.code) }
    return when {
        !tick.ticked -> without
        without.size != size -> this
        else -> this + tick.code
    }
}

/** `null` is the library default; a regional tag is its language, as the picker draws it. */
internal fun sameLanguage(
    a: String?,
    b: String?,
): Boolean = if (a == null || b == null) a == b else sameBase(a, b)
