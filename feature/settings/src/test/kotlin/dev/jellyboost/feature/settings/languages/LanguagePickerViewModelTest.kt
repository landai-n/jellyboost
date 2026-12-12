package dev.jellyboost.feature.settings.languages

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.languages.LanguageCulture
import dev.jellyboost.core.network.languages.LanguagesRepository
import dev.jellyboost.core.network.languages.LanguagesState
import dev.jellyboost.core.network.languages.TrackLanguagePreferences
import dev.jellyboost.core.network.languages.UserLanguageSettings
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.feature.settings.MainDispatcherExtension
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class LanguagePickerViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension(dispatcher)

    private val french = UserLanguageSettings("fr", listOf("fr", "en"), listOf("en"))
    private val state = MutableStateFlow<LanguagesState>(LanguagesState.Available(french, online = true))
    private val identity = SessionIdentity(UUID.randomUUID(), UUID.randomUUID(), generation = 3)
    private val cultures =
        listOf(
            LanguageCulture("fr", "fre", "French"),
            LanguageCulture("en", "eng", "English"),
            LanguageCulture("de", "ger", "German"),
        )
    private val repository = mockk<LanguagesRepository>(relaxUnitFun = true)
    private val sessionRepository = mockk<SessionRepository>()
    private val offers = TrackLanguageOfferHolder()

    /** Every save asked of the repository, in order. */
    private val saves = mutableListOf<Pair<String?, List<String>>>()

    /** When set, saves wait in [held] for the test to answer them, as a slow server would. */
    private var holdSaves = false
    private val held = mutableListOf<CompletableDeferred<AppResult<UserLanguageSettings>>>()

    /** The answer the next saves get; `null` is success. */
    private var failWith: AppError? = null

    @BeforeEach
    fun setUp() {
        every { repository.state } returns state
        coEvery { repository.cultures() } returns AppResult.Success(cultures)
        coEvery { repository.trackLanguagePreferences() } returns
            AppResult.Success(TrackLanguagePreferences(null, null))
        every { repository.saveAsync(any(), any()) } answers {
            val metadata = firstArg<String?>()
            val ticks = secondArg<List<String>>()
            saves += metadata to ticks
            val answer = CompletableDeferred<AppResult<UserLanguageSettings>>()
            if (holdSaves) {
                held += answer
            } else {
                answer.complete(serverAnswer(metadata, ticks))
            }
            answer
        }
        every { sessionRepository.sessionState } returns
            MutableStateFlow(
                SessionState.LoggedIn(
                    serverId = identity.serverId,
                    userId = identity.userId,
                    userName = "casey",
                    serverName = "test-server",
                    serverVersion = "10.11.0",
                    generation = identity.generation,
                ),
            )
    }

    /** What the repository does with an answer: a success is recorded before the caller hears of it. */
    private fun serverAnswer(
        metadata: String?,
        ticks: List<String>,
    ): AppResult<UserLanguageSettings> {
        failWith?.let { return AppResult.Failure(it) }
        val saved = french.copy(metadataLanguage = metadata, understoodLanguages = ticks)
        state.value = LanguagesState.Available(saved, online = true)
        return AppResult.Success(saved)
    }

    private fun answerHeld(index: Int) {
        val (metadata, ticks) = saves[index]
        held[index].complete(serverAnswer(metadata, ticks))
    }

    /** [LanguageChoices] lives on the application's scope: here one the view model's clearing cannot reach. */
    private fun TestScope.viewModel() =
        LanguagePickerViewModel(
            repository = repository,
            choices = LanguageChoices(repository, offers, sessionRepository, backgroundScope),
            savedStateHandle = SavedStateHandle(),
        )

    private fun TestScope.observed(viewModel: LanguagePickerViewModel) =
        viewModel.also { backgroundScope.launch { it.uiState.collect {} } }

    @Test
    fun `the state carries the server's values, the list and the filter`() =
        runTest(dispatcher) {
            val viewModel = observed(viewModel())
            viewModel.setFilter("ger")
            runCurrent()

            val ui = viewModel.uiState.value
            ui.metadataLanguage shouldBe "fr"
            ui.libraryLanguages shouldBe listOf("en")
            ui.understoodLanguages shouldBe listOf("fr", "en")
            ui.openedTicks shouldBe listOf("fr", "en")
            ui.cultures shouldBe cultures
            ui.culturesStatus shouldBe CulturesStatus.READY
            ui.filter shouldBe "ger"
            ui.canChange shouldBe true
        }

    @Test
    fun `a list that could not be read says so and can be read again`() =
        runTest(dispatcher) {
            coEvery { repository.cultures() } returns AppResult.Failure(AppError.Network())
            val viewModel = observed(viewModel())
            runCurrent()
            viewModel.uiState.value.culturesStatus shouldBe CulturesStatus.FAILED

            coEvery { repository.cultures() } returns AppResult.Success(cultures)
            viewModel.retryCultures()
            runCurrent()

            viewModel.uiState.value.culturesStatus shouldBe CulturesStatus.READY
        }

    @Test
    fun `choosing a language saves it with the ticks unchanged and returns`() =
        runTest(dispatcher) {
            val viewModel = viewModel()
            viewModel.done.test {
                viewModel.chooseMetadataLanguage("de")
                runCurrent()

                awaitItem()
            }
            saves shouldContainExactly listOf("de" to listOf("fr", "en"))
        }

    @Test
    fun `choosing the library default sends null`() =
        runTest(dispatcher) {
            val viewModel = viewModel()
            viewModel.chooseMetadataLanguage(null)
            runCurrent()

            saves shouldContainExactly listOf(null to listOf("fr", "en"))
        }

    @Test
    fun `choosing the language already saved returns without a request`() =
        runTest(dispatcher) {
            val viewModel = viewModel()
            viewModel.done.test {
                viewModel.chooseMetadataLanguage("fr")
                runCurrent()
                awaitItem()
            }
            saves shouldBe emptyList()
        }

    @Test
    fun `choosing the selected row over a regional language keeps the region - no request`() =
        runTest(dispatcher) {
            state.value = LanguagesState.Available(french.copy(metadataLanguage = "fr-CA"), online = true)
            val viewModel = viewModel()
            viewModel.done.test {
                viewModel.chooseMetadataLanguage("fr")
                runCurrent()
                awaitItem()
            }
            saves shouldBe emptyList()
            offers.offer.value shouldBe null
        }

    @Test
    fun `a second choice while the first is being saved is ignored`() =
        runTest(dispatcher) {
            holdSaves = true
            val viewModel = observed(viewModel())
            viewModel.chooseMetadataLanguage("de")
            runCurrent()
            viewModel.uiState.value.saving shouldBe true

            viewModel.chooseMetadataLanguage("en")
            runCurrent()

            saves shouldContainExactly listOf("de" to listOf("fr", "en"))
        }

    @Test
    fun `a new language with both preferences empty leaves an offer for both`() =
        runTest(dispatcher) {
            val viewModel = viewModel()
            viewModel.chooseMetadataLanguage("de")
            runCurrent()

            offers.offer.value shouldBe
                PendingTrackLanguageOffer(identity, TrackLanguageOffer("de", "ger", audio = true, subtitles = true))
        }

    @Test
    fun `no offer when both preferences are set, or for the library default`() =
        runTest(dispatcher) {
            coEvery { repository.trackLanguagePreferences() } returns
                AppResult.Success(TrackLanguagePreferences("eng", "eng"))
            val viewModel = viewModel()
            viewModel.chooseMetadataLanguage("de")
            runCurrent()
            offers.offer.value shouldBe null

            viewModel.chooseMetadataLanguage(null)
            runCurrent()
            offers.offer.value shouldBe null
        }

    @Test
    fun `preferences that cannot be read make no offer and do not keep the picker open`() =
        runTest(dispatcher) {
            coEvery { repository.trackLanguagePreferences() } returns AppResult.Failure(AppError.Network())
            val viewModel = viewModel()
            viewModel.done.test {
                viewModel.chooseMetadataLanguage("de")
                runCurrent()
                awaitItem()
            }
            offers.offer.value shouldBe null
        }

    @Test
    fun `a choice still saves and still asks the track question when the picker is closed before the answer`() =
        runTest(dispatcher) {
            holdSaves = true
            val viewModel = viewModel()
            viewModel.chooseMetadataLanguage("de")
            runCurrent()

            viewModel.viewModelScope.cancel()
            answerHeld(0)
            runCurrent()

            (state.value as LanguagesState.Available).settings?.metadataLanguage shouldBe "de"
            offers.offer.value shouldBe
                PendingTrackLanguageOffer(identity, TrackLanguageOffer("de", "ger", audio = true, subtitles = true))
        }

    @Test
    fun `a tick is added at the end and an untick removes it, the order kept`() =
        runTest(dispatcher) {
            val viewModel = viewModel()
            viewModel.toggleUnderstood("de")
            runCurrent()
            viewModel.toggleUnderstood("fr")
            runCurrent()

            saves shouldContainExactly listOf("fr" to listOf("fr", "en", "de"), "fr" to listOf("en", "de"))
        }

    @Test
    fun `quick ticks are drawn at once and each is sent at once, the last list last`() =
        runTest(dispatcher) {
            holdSaves = true
            val viewModel = observed(viewModel())

            viewModel.toggleUnderstood("de")
            runCurrent()
            viewModel.toggleUnderstood("en")
            runCurrent()
            viewModel.uiState.value.understoodLanguages shouldBe listOf("fr", "de")
            saves shouldContainExactly listOf("fr" to listOf("fr", "en", "de"), "fr" to listOf("fr", "de"))

            answerHeld(0)
            answerHeld(1)
            runCurrent()

            viewModel.uiState.value.understoodLanguages shouldBe listOf("fr", "de")
        }

    @Test
    fun `ticks made just before the picker closes are all sent`() =
        runTest(dispatcher) {
            holdSaves = true
            val viewModel = viewModel()
            viewModel.toggleUnderstood("de")
            runCurrent()
            viewModel.toggleUnderstood("en")
            runCurrent()

            viewModel.viewModelScope.cancel()
            runCurrent()

            saves.last() shouldBe ("fr" to listOf("fr", "de"))
        }

    @Test
    fun `a tick keeps its row where it was while the picker is open`() =
        runTest(dispatcher) {
            val viewModel = observed(viewModel())
            runCurrent()

            viewModel.toggleUnderstood("de")
            runCurrent()

            viewModel.uiState.value.understoodLanguages shouldBe listOf("fr", "en", "de")
            viewModel.uiState.value.openedTicks shouldBe listOf("fr", "en")
        }

    @Test
    fun `a transient failure shows the server's value again and Retry sends the same change`() =
        runTest(dispatcher) {
            failWith = AppError.Server(statusCode = 503)
            val viewModel = observed(viewModel())
            viewModel.toggleUnderstood("de")
            runCurrent()

            val ui = viewModel.uiState.value
            ui.understoodLanguages shouldBe listOf("fr", "en")
            ui.message.shouldNotBeNull().failure shouldBe SaveFailure.TRANSIENT
            verify(exactly = 0) { repository.refresh() }

            failWith = null
            viewModel.messageShown()
            viewModel.retry()
            runCurrent()

            saves.last() shouldBe ("fr" to listOf("fr", "en", "de"))
        }

    @Test
    fun `Retry after a failed tick keeps a tick saved since`() =
        runTest(dispatcher) {
            failWith = AppError.Network()
            val viewModel = observed(viewModel())
            viewModel.toggleUnderstood("de")
            runCurrent()

            failWith = null
            viewModel.toggleUnderstood("ja")
            runCurrent()
            saves.last() shouldBe ("fr" to listOf("fr", "en", "ja"))

            viewModel.retry()
            runCurrent()

            saves.last() shouldBe ("fr" to listOf("fr", "en", "ja", "de"))
        }

    @Test
    fun `a refused change says so, offers no retry and reads the server's value again`() =
        runTest(dispatcher) {
            failWith = AppError.Server(statusCode = 400)
            val viewModel = observed(viewModel())
            viewModel.chooseMetadataLanguage("de")
            runCurrent()

            viewModel.uiState.value.message
                .shouldNotBeNull()
                .failure shouldBe SaveFailure.PERMANENT
            verify(exactly = 1) { repository.refresh() }
            viewModel.retry()
            runCurrent()
            saves.size shouldBe 1
        }

    @Test
    fun `two identical failures in a row are two messages`() =
        runTest(dispatcher) {
            failWith = AppError.Network()
            val viewModel = observed(viewModel())
            viewModel.chooseMetadataLanguage("de")
            runCurrent()
            val first = viewModel.uiState.value.message

            viewModel.chooseMetadataLanguage("de")
            runCurrent()

            (viewModel.uiState.value.message == first) shouldBe false
        }

    @Test
    fun `a 404 shows no message - the surface goes and the screen leaves on its own`() =
        runTest(dispatcher) {
            every { repository.saveAsync(any(), any()) } answers {
                state.value = LanguagesState.Absent
                CompletableDeferred(AppResult.Failure(AppError.NotFound(id = "")))
            }
            val viewModel = observed(viewModel())
            viewModel.chooseMetadataLanguage("de")
            runCurrent()

            viewModel.uiState.value.message shouldBe null
            viewModel.uiState.value.present shouldBe false
            viewModel.uiState.value.gone shouldBe true
        }

    @Test
    fun `not knowing yet is not gone - the picker stays`() =
        runTest(dispatcher) {
            state.value = LanguagesState.Unknown
            val viewModel = observed(viewModel())
            runCurrent()

            viewModel.uiState.value.present shouldBe false
            viewModel.uiState.value.gone shouldBe false
        }

    @Test
    fun `offline nothing can be changed and nothing is sent`() =
        runTest(dispatcher) {
            state.value = LanguagesState.Available(french, online = false)
            val viewModel = observed(viewModel())
            viewModel.chooseMetadataLanguage("de")
            viewModel.toggleUnderstood("de")
            runCurrent()

            viewModel.uiState.value.canChange shouldBe false
            viewModel.uiState.value.metadataLanguage shouldBe "fr"
            saves shouldBe emptyList()
        }
}
