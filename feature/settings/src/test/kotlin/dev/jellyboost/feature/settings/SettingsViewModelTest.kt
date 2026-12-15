package dev.jellyboost.feature.settings

import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import dev.jellyboost.core.common.AppError
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.model.DownloadQuality
import dev.jellyboost.core.common.model.SegmentSkipMode
import dev.jellyboost.core.common.model.SubtitleBackground
import dev.jellyboost.core.common.model.SubtitleTextSize
import dev.jellyboost.core.common.model.ThemeMode
import dev.jellyboost.core.datastore.AppPreferences
import dev.jellyboost.core.network.SavedAccountsRepository
import dev.jellyboost.core.network.SessionRepository
import dev.jellyboost.core.network.languages.LanguagesRepository
import dev.jellyboost.core.network.languages.LanguagesState
import dev.jellyboost.core.network.languages.UserLanguageSettings
import dev.jellyboost.core.network.model.SavedAccount
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.core.network.model.SessionIdentity
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.data.downloads.DownloadRepository
import dev.jellyboost.data.downloads.model.DownloadItem
import dev.jellyboost.data.downloads.model.StorageLocations
import dev.jellyboost.data.downloads.model.StorageUsage
import dev.jellyboost.data.downloads.model.StorageVolumeOption
import dev.jellyboost.feature.settings.languages.LanguagesStatus
import dev.jellyboost.feature.settings.languages.LanguagesUiState
import dev.jellyboost.feature.settings.languages.PendingTrackLanguageOffer
import dev.jellyboost.feature.settings.languages.SaveFailure
import dev.jellyboost.feature.settings.languages.TrackLanguageOffer
import dev.jellyboost.feature.settings.languages.TrackLanguageOfferHolder
import dev.jellyboost.feature.settings.languages.TrackOfferUiState
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass") // One screen's projection of every preference, tested against one fixture.
class SettingsViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    private val introSkipMode = MutableStateFlow(SegmentSkipMode.SHOW_BUTTON)
    private val outroSkipMode = MutableStateFlow(SegmentSkipMode.SHOW_BUTTON)
    private val pipOnLeave = MutableStateFlow(true)
    private val trailerPreviews = MutableStateFlow(true)
    private val trailerPreviewsOnMobileData = MutableStateFlow(false)
    private val downloadOverWifiOnly = MutableStateFlow(true)
    private val downloadQuality = MutableStateFlow(DownloadQuality.ORIGINAL)
    private val forceOffline = MutableStateFlow(false)
    private val themeMode = MutableStateFlow(ThemeMode.SYSTEM)
    private val dynamicColorEnabled = MutableStateFlow(false)
    private val styledAssSubtitles = MutableStateFlow(false)
    private val subtitleTextSize = MutableStateFlow(SubtitleTextSize.SYSTEM)
    private val subtitleBackground = MutableStateFlow(SubtitleBackground.SYSTEM)
    private val storage = MutableStateFlow(StorageUsage())
    private val storageLocations = MutableStateFlow(StorageLocations())
    private val sessionState = MutableStateFlow<SessionState>(SessionState.Unknown)
    private val items = MutableStateFlow<List<DownloadItem>>(emptyList())

    private val appPreferences = mockk<AppPreferences>(relaxUnitFun = true)
    private val sessionRepository = mockk<SessionRepository>(relaxUnitFun = true)
    private val downloads = mockk<DownloadRepository>(relaxUnitFun = true)
    private val savedServers = MutableStateFlow<List<SavedServer>>(emptyList())
    private val savedAccounts = mockk<SavedAccountsRepository> { every { observeSavedServers() } returns savedServers }
    private val languagesState = MutableStateFlow<LanguagesState>(LanguagesState.Absent)
    private val languagesRepository = mockk<LanguagesRepository> { every { state } returns languagesState }
    private val offerHolder = TrackLanguageOfferHolder()

    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension(dispatcher)

    @BeforeEach
    fun setUp() {
        every { appPreferences.introSkipMode } returns introSkipMode
        every { appPreferences.outroSkipMode } returns outroSkipMode
        every { appPreferences.pipOnLeave } returns pipOnLeave
        every { appPreferences.trailerPreviews } returns trailerPreviews
        every { appPreferences.trailerPreviewsOnMobileData } returns trailerPreviewsOnMobileData
        every { appPreferences.downloadOverWifiOnly } returns downloadOverWifiOnly
        every { appPreferences.downloadQuality } returns downloadQuality
        every { appPreferences.forceOffline } returns forceOffline
        every { appPreferences.themeMode } returns themeMode
        every { appPreferences.dynamicColorEnabled } returns dynamicColorEnabled
        every { appPreferences.styledAssSubtitles } returns styledAssSubtitles
        every { appPreferences.subtitleTextSize } returns subtitleTextSize
        every { appPreferences.subtitleBackground } returns subtitleBackground
        every { sessionRepository.sessionState } returns sessionState
        every { downloads.observeStorage() } returns storage
        every { downloads.observeStorageLocations() } returns storageLocations
        every { downloads.observeDownloads() } returns items
        coEvery { downloads.delete(any()) } returns AppResult.Success(0L)
        coEvery { downloads.deleteOwnedBy(any(), any()) } returns AppResult.Success(0L)
        coEvery { downloads.setStorageLocation(any(), any()) } returns AppResult.Success(Unit)
    }

    @Test
    fun `every preference reaches the state`() =
        runTest(dispatcher) {
            introSkipMode.value = SegmentSkipMode.AUTO_SKIP
            outroSkipMode.value = SegmentSkipMode.OFF
            pipOnLeave.value = false
            downloadOverWifiOnly.value = false
            downloadQuality.value = DownloadQuality.LOW
            forceOffline.value = true
            themeMode.value = ThemeMode.LIGHT
            dynamicColorEnabled.value = true
            styledAssSubtitles.value = true
            subtitleTextSize.value = SubtitleTextSize.LARGER
            subtitleBackground.value = SubtitleBackground.NONE
            storage.value = StorageUsage(usedBytes = 100L, availableBytes = 900L, rootPath = "/sdcard")

            viewModel().uiState.test {
                skipItems(1)
                val state = awaitItem()

                state.introSkipMode shouldBe SegmentSkipMode.AUTO_SKIP
                state.outroSkipMode shouldBe SegmentSkipMode.OFF
                state.pipOnLeave shouldBe false
                state.downloadOverWifiOnly shouldBe false
                state.downloadQuality shouldBe DownloadQuality.LOW
                state.forceOffline shouldBe true
                state.themeMode shouldBe ThemeMode.LIGHT
                state.dynamicColorEnabled shouldBe true
                state.styledAssSubtitles shouldBe true
                state.subtitleTextSize shouldBe SubtitleTextSize.LARGER
                state.subtitleBackground shouldBe SubtitleBackground.NONE
                state.storage.usedBytes shouldBe 100L
                state.storage.rootPath shouldBe "/sdcard"
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `the account row carries the active server's address and the device's saved counts`() {
        val active = UUID.fromString("00000000-0000-0000-0000-00000000000a")
        val other = UUID.fromString("00000000-0000-0000-0000-00000000000b")
        val session =
            SessionState.LoggedIn(
                serverId = active,
                userId = UUID.fromString("00000000-0000-0000-0000-000000000001"),
                userName = "Sam",
                serverName = "test-server",
                serverVersion = null,
                generation = 1,
            )
        val saved =
            listOf(
                savedServer(active, "test-server", accounts = 3),
                savedServer(other, "test-server-2", accounts = 1),
            )

        val info = accountInfoOf(session, saved)

        info shouldBe
            AccountInfo(
                userName = "Sam",
                serverName = "test-server",
                serverAddress = "http://192.168.1.10:8096",
                savedAccountCount = 4,
                savedServerNames = listOf("test-server", "test-server-2"),
            )
        accountInfoOf(SessionState.LoggedOut, saved) shouldBe null
    }

    private fun savedServer(
        id: UUID,
        name: String,
        accounts: Int,
    ) = SavedServer(
        id = id,
        name = name,
        version = null,
        address = "http://192.168.1.10:8096",
        accounts =
            List(accounts) { index ->
                SavedAccount(
                    serverId = id,
                    userId = UUID(0L, index.toLong()),
                    name = "Account $index",
                    primaryImageTag = null,
                    lastUsedAt = null,
                    canSwitchDirectly = true,
                    isActive = false,
                )
            },
        isActive = false,
    )

    @Test
    fun `a preference changed upstream is picked up while the screen is open`() =
        runTest(dispatcher) {
            viewModel().uiState.test {
                awaitItem().pipOnLeave shouldBe true

                pipOnLeave.value = false

                awaitItem().pipOnLeave shouldBe false
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `the trailer switches read the store, on and not on mobile data by default`() =
        runTest(dispatcher) {
            viewModel().uiState.test {
                val first = awaitItem()
                first.trailerPreviews shouldBe true
                first.trailerPreviewsOnMobileData shouldBe false

                trailerPreviewsOnMobileData.value = true
                awaitItem().trailerPreviewsOnMobileData shouldBe true
                trailerPreviews.value = false
                awaitItem().trailerPreviews shouldBe false
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `the trailer switches write through to the preference store`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setTrailerPreviews(false)
            model.setTrailerPreviewsOnMobileData(true)
            advanceUntilIdle()

            coVerify(exactly = 1) { appPreferences.setTrailerPreviews(false) }
            coVerify(exactly = 1) { appPreferences.setTrailerPreviewsOnMobileData(true) }
        }

    @Test
    fun `the intro skip picker writes through to the preference store`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setIntroSkipMode(SegmentSkipMode.AUTO_SKIP)
            advanceUntilIdle()

            coVerify(exactly = 1) { appPreferences.setIntroSkipMode(SegmentSkipMode.AUTO_SKIP) }
        }

    @Test
    fun `the download quality picker writes through to the preference store`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setDownloadQuality(DownloadQuality.MEDIUM)
            advanceUntilIdle()

            coVerify(exactly = 1) { appPreferences.setDownloadQuality(DownloadQuality.MEDIUM) }
        }

    @Test
    fun `the theme picker writes through to the preference store`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setThemeMode(ThemeMode.DARK)
            advanceUntilIdle()

            coVerify(exactly = 1) { appPreferences.setThemeMode(ThemeMode.DARK) }
        }

    @Test
    fun `the dynamic colour switch writes through to the preference store`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setDynamicColorEnabled(true)
            advanceUntilIdle()

            coVerify(exactly = 1) { appPreferences.setDynamicColorEnabled(true) }
        }

    @Test
    fun `the styled ASS switch writes through to the preference store`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setStyledAssSubtitles(true)
            advanceUntilIdle()

            coVerify(exactly = 1) { appPreferences.setStyledAssSubtitles(true) }
        }

    @Test
    fun `styled ASS subtitles start off`() =
        runTest(dispatcher) {
            viewModel().uiState.test {
                awaitItem().styledAssSubtitles shouldBe false
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a theme mode changed upstream is picked up while the screen is open`() =
        runTest(dispatcher) {
            viewModel().uiState.test {
                awaitItem().themeMode shouldBe ThemeMode.SYSTEM

                themeMode.value = ThemeMode.LIGHT

                awaitItem().themeMode shouldBe ThemeMode.LIGHT
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a download quality changed upstream is picked up while the screen is open`() =
        runTest(dispatcher) {
            viewModel().uiState.test {
                awaitItem().downloadQuality shouldBe DownloadQuality.ORIGINAL

                downloadQuality.value = DownloadQuality.HIGH

                awaitItem().downloadQuality shouldBe DownloadQuality.HIGH
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `the outro skip picker writes through to the preference store`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setOutroSkipMode(SegmentSkipMode.OFF)
            advanceUntilIdle()

            coVerify(exactly = 1) { appPreferences.setOutroSkipMode(SegmentSkipMode.OFF) }
        }

    @Test
    fun `the picture-in-picture switch writes through to the preference store`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setPipOnLeave(false)
            advanceUntilIdle()

            coVerify(exactly = 1) { appPreferences.setPipOnLeave(false) }
        }

    @Test
    fun `the Wi-Fi-only switch writes through to the preference store`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setDownloadOverWifiOnly(false)
            advanceUntilIdle()

            coVerify(exactly = 1) { appPreferences.setDownloadOverWifiOnly(false) }
        }

    @Test
    fun `the offline-mode switch writes through to the preference store`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setForceOffline(true)
            advanceUntilIdle()

            coVerify(exactly = 1) { appPreferences.setForceOffline(true) }
        }

    @Test
    fun `the volumes downloads can live on reach the state`() =
        runTest(dispatcher) {
            storageLocations.value =
                StorageLocations(
                    volumes = listOf(volumeOption("primary"), volumeOption("1A2B-3C4D")),
                    activeVolumeId = "1A2B-3C4D",
                    selectedVolumeMissing = false,
                    downloadCount = 2,
                )

            viewModel().uiState.test {
                skipItems(1)
                val locations = awaitItem().storageLocations

                locations.volumes.map { it.id } shouldBe listOf("primary", "1A2B-3C4D")
                locations.activeVolumeId shouldBe "1A2B-3C4D"
                locations.downloadCount shouldBe 2
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a card removed while the screen is open is reflected without reopening it`() =
        runTest(dispatcher) {
            viewModel().uiState.test {
                awaitItem().storageLocations.selectedVolumeMissing shouldBe false

                storageLocations.value = StorageLocations(selectedVolumeMissing = true)

                awaitItem().storageLocations.selectedVolumeMissing shouldBe true
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `picking a volume with nothing downloaded switches without deleting anything`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setStorageLocation("1A2B-3C4D", deleteExistingDownloads = false)
            advanceUntilIdle()

            coVerify(exactly = 1) { downloads.setStorageLocation("1A2B-3C4D", false) }
        }

    @Test
    fun `a confirmed switch passes the user's agreement to lose the downloads through`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setStorageLocation("1A2B-3C4D", deleteExistingDownloads = true)
            advanceUntilIdle()

            coVerify(exactly = 1) { downloads.setStorageLocation("1A2B-3C4D", true) }
        }

    @Test
    fun `a refused switch is survived rather than crashed on`() =
        runTest(dispatcher) {
            coEvery { downloads.setStorageLocation(any(), any()) } returns AppResult.Failure(AppError.Storage())
            val model = viewModel()

            model.setStorageLocation("1A2B-3C4D", deleteExistingDownloads = false)
            advanceUntilIdle()

            model.uiState.value.storageLocations shouldBe StorageLocations()
        }

    @Test
    fun `a live session becomes the account section's user and server`() =
        runTest(dispatcher) {
            sessionState.value = LOGGED_IN

            viewModel().uiState.test {
                skipItems(1)
                val account = awaitItem().account

                account?.userName shouldBe "casey"
                account?.serverName shouldBe "Living Room"
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `no session leaves the account section empty rather than crashing`() =
        runTest(dispatcher) {
            sessionState.value = SessionState.LoggedOut

            viewModel().uiState.test {
                awaitItem().account shouldBe null
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `signing out with delete removes the account's downloads before clearing the session`() =
        runTest(dispatcher) {
            sessionState.value = LOGGED_IN
            items.value = listOf(item("1"), item("2"))
            val model = viewModel()

            model.signOut(deleteDownloads = true)
            advanceUntilIdle()

            coVerifyOrder {
                downloads.deleteOwnedBy(SERVER_ID, USER_ID)
                sessionRepository.signOut()
            }
            // One batch for the account, never a per-row walk of the device-wide list.
            coVerify(exactly = 0) { downloads.delete(any()) }
        }

    @Test
    fun `signing out without delete leaves the files alone`() =
        runTest(dispatcher) {
            sessionState.value = LOGGED_IN
            items.value = listOf(item("1"), item("2"))
            val model = viewModel()

            model.signOut(deleteDownloads = false)
            advanceUntilIdle()

            coVerify(exactly = 0) { downloads.delete(any()) }
            coVerify(exactly = 0) { downloads.deleteOwnedBy(any(), any()) }
            coVerify(exactly = 1) { sessionRepository.signOut() }
        }

    @Test
    fun `a delete that fails does not keep the user signed in`() =
        runTest(dispatcher) {
            sessionState.value = LOGGED_IN
            items.value = listOf(item("1"), item("2"))
            coEvery { downloads.deleteOwnedBy(any(), any()) } returns AppResult.Failure(AppError.Storage())
            val model = viewModel()

            model.signOut(deleteDownloads = true)
            advanceUntilIdle()

            coVerifyOrder {
                downloads.deleteOwnedBy(SERVER_ID, USER_ID)
                sessionRepository.signOut()
            }
        }

    @Test
    fun `the downloads deleted are those of the account the user signed out of`() =
        runTest(dispatcher) {
            // Other servers' and other accounts' downloads share the device list; only the identity
            // read at the tap is the one leaving, whatever the session does before the delete runs.
            sessionState.value = LOGGED_IN
            items.value = listOf(item("1"), item("2", serverId = OTHER_SERVER_ID))
            val model = viewModel()

            model.signOut(deleteDownloads = true)
            sessionState.value = LOGGED_IN.copy(serverId = UUID.fromString(OTHER_SERVER_ID))
            advanceUntilIdle()

            coVerify(exactly = 1) { downloads.deleteOwnedBy(SERVER_ID, USER_ID) }
            coVerify(exactly = 0) { downloads.deleteOwnedBy(OTHER_SERVER_ID, any()) }
        }

    @Test
    fun `signing out with no session to name deletes nothing and still signs out`() =
        runTest(dispatcher) {
            items.value = listOf(item("1"))
            val model = viewModel()

            model.signOut(deleteDownloads = true)
            advanceUntilIdle()

            coVerify(exactly = 0) { downloads.deleteOwnedBy(any(), any()) }
            coVerify(exactly = 1) { sessionRepository.signOut() }
        }

    /**
     * Sign-out in `viewModelScope` would expose the network goodbye to cancellation: leaving Settings
     * during that wait would cancel between the deletes and the credential wipe and leave the user
     * signed in. Cancelling `viewModelScope` is what "the screen was popped" looks like from here.
     */
    @Test
    fun `a screen popped mid sign-out does not take the sign-out with it`() =
        runTest(dispatcher) {
            sessionState.value = LOGGED_IN
            items.value = listOf(item("1"))
            val model = viewModel()

            model.signOut(deleteDownloads = true)
            model.viewModelScope.cancel()
            advanceUntilIdle()

            coVerifyOrder {
                downloads.deleteOwnedBy(SERVER_ID, USER_ID)
                sessionRepository.signOut()
            }
        }

    @Test
    fun `the sign-out button reports itself busy as soon as it is asked, and stays that way`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.uiState.test {
                awaitItem().signingOut shouldBe false

                model.signOut(deleteDownloads = false)

                awaitItem().signingOut shouldBe true
                advanceUntilIdle()
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }
        }

    /**
     * `stateIn` runs the projection in `viewModelScope`, whose `SupervisorJob` isolates siblings but
     * *handles* nothing, so an upstream throw escapes the scope — on a device, the process dies.
     *
     * The clock is advanced **inside** the Turbine block: `WhileSubscribed` only runs the projection
     * while someone collects, so advancing afterwards passes for the wrong reason.
     */
    @Test
    fun `an upstream failure never escapes the ViewModel scope`() =
        runTest(dispatcher) {
            every { downloads.observeStorage() } returns flow { error("storage gone") }

            val model = viewModel()
            model.uiState.test {
                awaitItem() shouldBe SettingsUiState()
                advanceUntilIdle()
                cancelAndIgnoreRemainingEvents()
            }

            model.uiState.value shouldBe SettingsUiState()
        }

    @Test
    fun `a screen whose projection failed can still write preferences`() =
        runTest(dispatcher) {
            every { downloads.observeStorageLocations() } returns flow { error("volumes gone") }

            val model = viewModel()
            model.uiState.test {
                awaitItem() shouldBe SettingsUiState()
                advanceUntilIdle()
                cancelAndIgnoreRemainingEvents()
            }

            model.setPipOnLeave(false)
            advanceUntilIdle()

            coVerify(exactly = 1) { appPreferences.setPipOnLeave(false) }
        }

    private val french = UserLanguageSettings("fr", listOf("fr", "en"), listOf("en"))

    private fun signedIn(): SessionIdentity {
        val identity = SessionIdentity(UUID.randomUUID(), UUID.randomUUID(), generation = 7)
        sessionState.value =
            SessionState.LoggedIn(
                serverId = identity.serverId,
                userId = identity.userId,
                userName = "casey",
                serverName = "test-server",
                serverVersion = "10.11.0",
                generation = identity.generation,
            )
        return identity
    }

    private fun TestScope.languagesOf(viewModel: SettingsViewModel): LanguagesUiState? {
        backgroundScope.launch { viewModel.uiState.collect {} }
        runCurrent()
        return viewModel.uiState.value.languages
    }

    @Test
    fun `the languages state follows the repository, absent included`() =
        runTest(dispatcher) {
            val viewModel = viewModel()
            languagesOf(viewModel) shouldBe null

            languagesState.value = LanguagesState.Available(french, online = true)
            runCurrent()

            viewModel.uiState.value.languages shouldBe
                LanguagesUiState("fr", listOf("fr", "en"), listOf("en"), known = true, status = LanguagesStatus.READY)
        }

    @Test
    fun `the Languages page leaves only once the server answered there are none - not while unknown`() =
        runTest(dispatcher) {
            languagesState.value = LanguagesState.Available(french, online = true)
            val viewModel = viewModel()
            languagesOf(viewModel)
            viewModel.uiState.value.languagesGone shouldBe false

            languagesState.value = LanguagesState.Unknown
            runCurrent()
            viewModel.uiState.value.languagesGone shouldBe false

            languagesState.value = LanguagesState.Absent
            runCurrent()
            viewModel.uiState.value.languagesGone shouldBe true
        }

    @Test
    fun `a pending offer for this session is asked, one for another session is not`() =
        runTest(dispatcher) {
            val identity = signedIn()
            languagesState.value = LanguagesState.Available(french, online = true)
            val offer = TrackLanguageOffer("de", "ger", audio = true, subtitles = false)
            offerHolder.post(PendingTrackLanguageOffer(identity, offer))
            val viewModel = viewModel()

            languagesOf(viewModel)?.offer shouldBe TrackOfferUiState("de", audio = true, subtitles = false)

            offerHolder.post(PendingTrackLanguageOffer(identity.copy(generation = 8), offer))
            runCurrent()
            viewModel.uiState.value.languages
                ?.offer shouldBe null
        }

    @Test
    fun `accepting fills only what the offer covers and closes the question`() =
        runTest(dispatcher) {
            val identity = signedIn()
            languagesState.value = LanguagesState.Available(french, online = true)
            offerHolder.post(
                PendingTrackLanguageOffer(identity, TrackLanguageOffer("de", "ger", audio = false, subtitles = true)),
            )
            coEvery { languagesRepository.fillEmptyTrackLanguages(any(), any(), any()) } returns AppResult.Success(Unit)
            val viewModel = viewModel()
            languagesOf(viewModel)

            viewModel.acceptTrackOffer()
            runCurrent()

            coVerify(
                exactly = 1,
            ) { languagesRepository.fillEmptyTrackLanguages("ger", audio = false, subtitles = true) }
            offerHolder.offer.value shouldBe null
            viewModel.uiState.value.languages
                ?.offer shouldBe null
        }

    @Test
    fun `a failed answer keeps the question up with its reason - transient or refused`() =
        runTest(dispatcher) {
            val identity = signedIn()
            languagesState.value = LanguagesState.Available(french, online = true)
            offerHolder.post(
                PendingTrackLanguageOffer(identity, TrackLanguageOffer("de", "ger", audio = true, subtitles = true)),
            )
            coEvery { languagesRepository.fillEmptyTrackLanguages(any(), any(), any()) } returns
                AppResult.Failure(AppError.Network())
            val viewModel = viewModel()
            languagesOf(viewModel)

            viewModel.acceptTrackOffer()
            runCurrent()
            viewModel.uiState.value.languages
                ?.offer
                ?.failure shouldBe SaveFailure.TRANSIENT

            coEvery { languagesRepository.fillEmptyTrackLanguages(any(), any(), any()) } returns
                AppResult.Failure(AppError.Unauthorized())
            viewModel.acceptTrackOffer()
            runCurrent()
            viewModel.uiState.value.languages
                ?.offer
                ?.failure shouldBe SaveFailure.PERMANENT
        }

    @Test
    fun `not now drops the offer without writing anything`() =
        runTest(dispatcher) {
            val identity = signedIn()
            languagesState.value = LanguagesState.Available(french, online = true)
            offerHolder.post(
                PendingTrackLanguageOffer(identity, TrackLanguageOffer("de", "ger", audio = true, subtitles = true)),
            )
            val viewModel = viewModel()
            languagesOf(viewModel)

            viewModel.declineTrackOffer()
            runCurrent()

            offerHolder.offer.value shouldBe null
            coVerify(exactly = 0) { languagesRepository.fillEmptyTrackLanguages(any(), any(), any()) }
        }

    /**
     * The `@ApplicationScope` stand-in belongs to no coroutine, so nothing cancels it — the entire
     * point of sign-out running outside `viewModelScope`. Not `backgroundScope`, whose work
     * `advanceUntilIdle` skips.
     */
    private fun TestScope.viewModel() =
        SettingsViewModel(
            appPreferences = appPreferences,
            sessionRepository = sessionRepository,
            downloads = downloads,
            savedAccounts = savedAccounts,
            languagesRepository = languagesRepository,
            offerHolder = offerHolder,
            appScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob()),
        )

    private fun volumeOption(id: String) =
        StorageVolumeOption(
            id = id,
            description = null,
            isRemovable = id != "primary",
            path = "/storage/$id/Android/data/app/files",
            availableBytes = 1_000L,
        )

    private fun item(
        id: String,
        serverId: String = SERVER_ID,
    ) = downloadItem(id, serverId)

    private companion object {
        const val SERVER_ID = "11111111-1111-1111-1111-111111111111"
        const val USER_ID = "22222222-2222-2222-2222-222222222222"
        const val OTHER_SERVER_ID = "33333333-3333-3333-3333-333333333333"

        val LOGGED_IN =
            SessionState.LoggedIn(
                serverId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
                userId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
                userName = "casey",
                serverName = "Living Room",
                serverVersion = "10.11.0",
            )
    }

    @Test
    fun `choosing a subtitle size and background writes both through`() =
        runTest(dispatcher) {
            val model = viewModel()

            model.setSubtitleTextSize(SubtitleTextSize.LARGE)
            model.setSubtitleBackground(SubtitleBackground.TRANSLUCENT)
            advanceUntilIdle()

            coVerify { appPreferences.setSubtitleTextSize(SubtitleTextSize.LARGE) }
            coVerify { appPreferences.setSubtitleBackground(SubtitleBackground.TRANSLUCENT) }
        }

    @Test
    fun `subtitle appearance starts out following the device`() =
        runTest(dispatcher) {
            // The projection, not just the store: a state that opened on NORMAL would show a
            // selection the user never made and would not match what the player draws.
            viewModel().uiState.test {
                val state = awaitItem()

                state.subtitleTextSize shouldBe SubtitleTextSize.SYSTEM
                state.subtitleBackground shouldBe SubtitleBackground.SYSTEM

                cancelAndIgnoreRemainingEvents()
            }
        }
}
