package dev.jellyboost.feature.settings.languages

import androidx.lifecycle.SavedStateHandle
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
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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

    /** Every save, as sent. */
    private val saves = mutableListOf<Pair<String?, List<String>>>()

    @BeforeEach
    fun setUp() {
        every { repository.state } returns state
        coEvery { repository.cultures() } returns AppResult.Success(cultures)
        coEvery { repository.trackLanguagePreferences() } returns
            AppResult.Success(TrackLanguagePreferences(null, null))
        coEvery { repository.save(any(), any()) } answers {
            val saved = french.copy(metadataLanguage = firstArg(), understoodLanguages = secondArg())
            saves += firstArg<String?>() to secondArg<List<String>>()
            state.value = LanguagesState.Available(saved, online = true)
            AppResult.Success(saved)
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

    private fun viewModel() = LanguagePickerViewModel(repository, offers, sessionRepository, SavedStateHandle())

    private fun failSaves(error: AppError) {
        coEvery { repository.save(any(), any()) } returns AppResult.Failure(error)
    }

    @Test
    fun `the state carries the server's values, the list and the filter`() =
        runTest(dispatcher) {
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.setFilter("ger")
            runCurrent()

            val ui = viewModel.uiState.value
            ui.metadataLanguage shouldBe "fr"
            ui.libraryLanguages shouldBe listOf("en")
            ui.understoodLanguages shouldBe listOf("fr", "en")
            ui.cultures shouldBe cultures
            ui.culturesStatus shouldBe CulturesStatus.READY
            ui.filter shouldBe "ger"
            ui.canChange shouldBe true
        }

    @Test
    fun `a list that could not be read says so and can be read again`() =
        runTest(dispatcher) {
            coEvery { repository.cultures() } returns AppResult.Failure(AppError.Network())
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }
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
    fun `quick ticks are drawn at once and the server ends with the last list`() =
        runTest(dispatcher) {
            val gate = CompletableDeferred<Unit>()
            coEvery { repository.save(any(), any()) } coAnswers {
                gate.await()
                val saved = french.copy(understoodLanguages = secondArg())
                saves += firstArg<String?>() to secondArg<List<String>>()
                state.value = LanguagesState.Available(saved, online = true)
                AppResult.Success(saved)
            }
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }

            viewModel.toggleUnderstood("de")
            runCurrent()
            viewModel.toggleUnderstood("en")
            runCurrent()
            viewModel.uiState.value.understoodLanguages shouldBe listOf("fr", "de")

            gate.complete(Unit)
            runCurrent()

            saves.last() shouldBe ("fr" to listOf("fr", "de"))
            viewModel.uiState.value.understoodLanguages shouldBe listOf("fr", "de")
        }

    @Test
    fun `a transient failure shows the server's value again and Retry sends the same change`() =
        runTest(dispatcher) {
            failSaves(AppError.Server(statusCode = 503))
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.toggleUnderstood("de")
            runCurrent()

            val ui = viewModel.uiState.value
            ui.understoodLanguages shouldBe listOf("fr", "en")
            ui.message.shouldNotBeNull().failure shouldBe SaveFailure.TRANSIENT
            verify(exactly = 0) { repository.refresh() }

            coEvery { repository.save(any(), any()) } answers {
                saves += firstArg<String?>() to secondArg<List<String>>()
                AppResult.Success(french.copy(understoodLanguages = secondArg()))
            }
            viewModel.messageShown()
            viewModel.retry()
            runCurrent()

            saves shouldContainExactly listOf("fr" to listOf("fr", "en", "de"))
        }

    @Test
    fun `a refused change says so, offers no retry and reads the server's value again`() =
        runTest(dispatcher) {
            failSaves(AppError.Server(statusCode = 400))
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.chooseMetadataLanguage("de")
            runCurrent()

            viewModel.uiState.value.message
                .shouldNotBeNull()
                .failure shouldBe SaveFailure.PERMANENT
            verify(exactly = 1) { repository.refresh() }
            viewModel.retry()
            runCurrent()
            coVerify(exactly = 1) { repository.save(any(), any()) }
        }

    @Test
    fun `two identical failures in a row are two messages`() =
        runTest(dispatcher) {
            failSaves(AppError.Network())
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }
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
            coEvery { repository.save(any(), any()) } answers {
                state.value = LanguagesState.Absent
                AppResult.Failure(AppError.NotFound(id = ""))
            }
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.chooseMetadataLanguage("de")
            runCurrent()

            viewModel.uiState.value.message shouldBe null
            viewModel.uiState.value.present shouldBe false
        }

    @Test
    fun `offline nothing can be changed and nothing is sent`() =
        runTest(dispatcher) {
            state.value = LanguagesState.Available(french, online = false)
            val viewModel = viewModel()
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.chooseMetadataLanguage("de")
            viewModel.toggleUnderstood("de")
            runCurrent()

            viewModel.uiState.value.canChange shouldBe false
            viewModel.uiState.value.metadataLanguage shouldBe "fr"
            coVerify(exactly = 0) { repository.save(any(), any()) }
        }
}
