package dev.jellyboost.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jellyboost.core.common.AppResult
import dev.jellyboost.core.common.di.ApplicationScope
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
import dev.jellyboost.core.network.model.SavedServer
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.network.model.identity
import dev.jellyboost.data.downloads.DownloadRepository
import dev.jellyboost.feature.settings.languages.LanguagesUiState
import dev.jellyboost.feature.settings.languages.SaveFailure
import dev.jellyboost.feature.settings.languages.TrackLanguageOfferHolder
import dev.jellyboost.feature.settings.languages.TrackOfferUiState
import dev.jellyboost.feature.settings.languages.saveFailure
import dev.jellyboost.feature.settings.languages.toUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * A projection and nothing more: every switch reads a `Flow` and writes through the same store, so
 * there is no local copy to keep in step. Sign-out is the one action whose ordering matters.
 */
@HiltViewModel
class SettingsViewModel
    @Suppress("LongParameterList")
    @Inject
    constructor(
        private val appPreferences: AppPreferences,
        private val sessionRepository: SessionRepository,
        private val downloads: DownloadRepository,
        private val savedAccounts: SavedAccountsRepository,
        private val languagesRepository: LanguagesRepository,
        private val offerHolder: TrackLanguageOfferHolder,
        @ApplicationScope private val appScope: CoroutineScope,
    ) : ViewModel() {
        /** Never reset once set: the only way out is the session flipping to `LoggedOut`. */
        private val signingOut = MutableStateFlow(false)

        /** The answer to the pending track-language offer, while it is being sent and after it failed. */
        private val offerProgress = MutableStateFlow(OfferProgress())

        private val languages: Flow<Pair<LanguagesUiState?, Boolean>> =
            combine(
                languagesRepository.state,
                offerHolder.offer,
                sessionRepository.sessionState,
                offerProgress,
            ) { state, pending, session, progress ->
                val offer =
                    pending?.takeIf { it.identity == session.identity }?.offer?.let {
                        TrackOfferUiState(
                            language = it.language,
                            audio = it.audio,
                            subtitles = it.subtitles,
                            saving = progress.saving,
                            failure = progress.failure,
                        )
                    }
                state.toUiState(offer) to (state == LanguagesState.Absent)
            }

        val uiState: StateFlow<SettingsUiState> =
            combine(
                preferences(),
                downloads.observeStorage(),
                downloads.observeStorageLocations(),
                combine(sessionRepository.sessionState, savedAccounts.observeSavedServers(), ::accountInfoOf),
                combine(signingOut, languages, ::Pair),
            ) { prefs, storage, locations, account, (signingOut, languagesAndGone) ->
                SettingsUiState(
                    introSkipMode = prefs.introSkipMode,
                    outroSkipMode = prefs.outroSkipMode,
                    pipOnLeave = prefs.pipOnLeave,
                    trailerPreviews = prefs.trailerPreviews,
                    trailerPreviewsOnMobileData = prefs.trailerPreviewsOnMobileData,
                    styledAssSubtitles = prefs.styledAssSubtitles,
                    subtitleTextSize = prefs.subtitleTextSize,
                    subtitleBackground = prefs.subtitleBackground,
                    downloadOverWifiOnly = prefs.downloadOverWifiOnly,
                    downloadQuality = prefs.downloadQuality,
                    forceOffline = prefs.forceOffline,
                    themeMode = prefs.themeMode,
                    dynamicColorEnabled = prefs.dynamicColorEnabled,
                    storage = storage,
                    storageLocations = locations,
                    account = account,
                    signingOut = signingOut,
                    languages = languagesAndGone.first,
                    languagesGone = languagesAndGone.second,
                )
            }.catch { error ->
                // `stateIn` rethrows into `viewModelScope`, which has no handler, so an upstream throw would
                // take the process down rather than degrade this screen. Defaults are honest here — the screen
                // is a projection with no local copy, and every write path below still works.
                Timber.e(error, "The settings projection failed; falling back to the defaults")
                emit(SettingsUiState())
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(SUBSCRIPTION_TIMEOUT_MS),
                initialValue = SettingsUiState(),
            )

        fun setIntroSkipMode(mode: SegmentSkipMode) {
            viewModelScope.launch { appPreferences.setIntroSkipMode(mode) }
        }

        fun setOutroSkipMode(mode: SegmentSkipMode) {
            viewModelScope.launch { appPreferences.setOutroSkipMode(mode) }
        }

        fun setPipOnLeave(enabled: Boolean) {
            viewModelScope.launch { appPreferences.setPipOnLeave(enabled) }
        }

        fun setTrailerPreviews(enabled: Boolean) {
            viewModelScope.launch { appPreferences.setTrailerPreviews(enabled) }
        }

        fun setTrailerPreviewsOnMobileData(enabled: Boolean) {
            viewModelScope.launch { appPreferences.setTrailerPreviewsOnMobileData(enabled) }
        }

        fun setDownloadOverWifiOnly(enabled: Boolean) {
            viewModelScope.launch { appPreferences.setDownloadOverWifiOnly(enabled) }
        }

        /**
         * Deliberately not retroactive: `DownloadEnqueuer` stamps the quality onto each row at tap
         * time and the queue plans from the row, so a running transfer is untouched.
         */
        fun setDownloadQuality(quality: DownloadQuality) {
            viewModelScope.launch { appPreferences.setDownloadQuality(quality) }
        }

        /**
         * `DownloadRepository` refuses the switch outright while downloads exist and the caller has
         * not agreed to lose them; nothing moves files yet. A refusal is logged rather than surfaced
         * because it can only be reached by a race between the dialog and the confirm.
         */
        fun setStorageLocation(
            volumeId: String,
            deleteExistingDownloads: Boolean,
        ) {
            viewModelScope.launch {
                val result = downloads.setStorageLocation(volumeId, deleteExistingDownloads)
                if (result is AppResult.Failure) {
                    Timber.w("Could not switch download storage to %s: %s", volumeId, result.error)
                }
            }
        }

        fun setForceOffline(enabled: Boolean) {
            viewModelScope.launch { appPreferences.setForceOffline(enabled) }
        }

        fun setThemeMode(mode: ThemeMode) {
            viewModelScope.launch { appPreferences.setThemeMode(mode) }
        }

        /** Ignored by the theme below API 31; the row that calls this is not drawn there. */
        fun setDynamicColorEnabled(enabled: Boolean) {
            viewModelScope.launch { appPreferences.setDynamicColorEnabled(enabled) }
        }

        /**
         * Deliberately not retroactive: `ExoPlayerHandle` reads this while it builds the player, so a
         * change reaches the next playback rather than the one on screen. The row's supporting text
         * says so.
         */
        fun setStyledAssSubtitles(enabled: Boolean) {
            viewModelScope.launch { appPreferences.setStyledAssSubtitles(enabled) }
        }

        /** Unlike the switch above, these two reach the playback on screen — see [AppPreferences]. */
        fun setSubtitleTextSize(size: SubtitleTextSize) {
            viewModelScope.launch { appPreferences.setSubtitleTextSize(size) }
        }

        fun setSubtitleBackground(background: SubtitleBackground) {
            viewModelScope.launch { appPreferences.setSubtitleBackground(background) }
        }

        /**
         * Fills only the preferences that are still empty when the server is asked (read fresh, written back
         * whole). Accepted, the offer is gone; failed, it stays up with the reason, and "Use" is offered again only
         * for a failure worth retrying.
         */
        fun acceptTrackOffer() {
            val pending = offerHolder.offer.value ?: return
            if (offerProgress.value.saving) return
            offerProgress.value = OfferProgress(saving = true)
            viewModelScope.launch {
                val offer = pending.offer
                when (
                    val result =
                        languagesRepository.fillEmptyTrackLanguages(
                            offer.code,
                            offer.audio,
                            offer.subtitles,
                        )
                ) {
                    is AppResult.Success -> {
                        offerHolder.clear(pending)
                        offerProgress.value = OfferProgress()
                    }

                    is AppResult.Failure -> {
                        Timber.w("Could not set the track languages: %s", result.error)
                        offerProgress.value =
                            OfferProgress(failure = result.error.saveFailure() ?: SaveFailure.PERMANENT)
                    }
                }
            }
        }

        fun declineTrackOffer() {
            offerHolder.offer.value?.let(offerHolder::clear)
            offerProgress.value = OfferProgress()
        }

        /**
         * The deletes run **before** the sign-out: signing out clears the credentials, and files
         * deleted afterwards would be orphaned rows nobody can re-download without logging back in.
         * Only the outgoing account's downloads go — captured here, before anything can move the
         * session — and every other account's, on this server or another, stays on the device.
         *
         * Nothing here navigates — `SessionRepository.signOut()` flips `sessionState` and `:app`'s
         * `LogoutRedirectEffect` takes it from there, which is also what makes a server-driven logout
         * land in the same place.
         *
         * Runs in the **application** scope: a user backing out of Settings during the network
         * goodbye would otherwise cancel this between the deletes and the credential wipe and stay
         * quietly signed in.
         */
        fun signOut(deleteDownloads: Boolean) {
            // Never lowered again: the sign-out is unstoppable from here, and its completion takes the
            // user off this screen.
            signingOut.value = true
            val outgoing = sessionRepository.sessionState.value.identity
            appScope.launch {
                if (deleteDownloads && outgoing != null) {
                    val result = downloads.deleteOwnedBy(outgoing.serverId.toString(), outgoing.userId.toString())
                    if (result is AppResult.Failure) {
                        Timber.w("Could not delete the account's downloads before signing out: %s", result.error)
                    }
                }
                sessionRepository.signOut()
            }
        }

        /**
         * `combine` tops out at five typed flows and the state needs thirteen sources, so the
         * preferences fold into one intermediate rather than dropping to the `Array<Any?>` overload.
         */
        private fun preferences(): Flow<Preferences> =
            combine(
                combine(
                    appPreferences.introSkipMode,
                    appPreferences.outroSkipMode,
                    appPreferences.pipOnLeave,
                    appPreferences.downloadOverWifiOnly,
                    appPreferences.forceOffline,
                ) { intro, outro, pip, wifiOnly, forceOffline ->
                    Preferences(
                        introSkipMode = intro,
                        outroSkipMode = outro,
                        pipOnLeave = pip,
                        downloadOverWifiOnly = wifiOnly,
                        forceOffline = forceOffline,
                    )
                },
                appPreferences.downloadQuality,
                appPreferences.themeMode,
                appPreferences.dynamicColorEnabled,
                // The subtitle and trailer preferences fold into one arm for the same reason the block
                // above exists: the outer `combine` is at its five-flow limit.
                combine(
                    appPreferences.styledAssSubtitles,
                    appPreferences.subtitleTextSize,
                    appPreferences.subtitleBackground,
                    appPreferences.trailerPreviews,
                    appPreferences.trailerPreviewsOnMobileData,
                    ::SubtitlePreferences,
                ),
            ) { rest, quality, themeMode, dynamicColor, subtitles ->
                rest.copy(
                    downloadQuality = quality,
                    themeMode = themeMode,
                    dynamicColorEnabled = dynamicColor,
                    styledAssSubtitles = subtitles.styledAss,
                    subtitleTextSize = subtitles.textSize,
                    subtitleBackground = subtitles.background,
                    trailerPreviews = subtitles.trailerPreviews,
                    trailerPreviewsOnMobileData = subtitles.trailerPreviewsOnMobileData,
                )
            }

        private data class Preferences(
            val introSkipMode: SegmentSkipMode,
            val outroSkipMode: SegmentSkipMode,
            val pipOnLeave: Boolean,
            val downloadOverWifiOnly: Boolean,
            val forceOffline: Boolean,
            val downloadQuality: DownloadQuality = DownloadQuality.ORIGINAL,
            val themeMode: ThemeMode = ThemeMode.SYSTEM,
            val dynamicColorEnabled: Boolean = false,
            val styledAssSubtitles: Boolean = false,
            val subtitleTextSize: SubtitleTextSize = SubtitleTextSize.DEFAULT,
            val subtitleBackground: SubtitleBackground = SubtitleBackground.DEFAULT,
            val trailerPreviews: Boolean = true,
            val trailerPreviewsOnMobileData: Boolean = false,
        )

        private data class OfferProgress(
            val saving: Boolean = false,
            val failure: SaveFailure? = null,
        )

        /** The five that share the outer `combine`'s last slot. */
        private data class SubtitlePreferences(
            val styledAss: Boolean,
            val textSize: SubtitleTextSize,
            val background: SubtitleBackground,
            val trailerPreviews: Boolean,
            val trailerPreviewsOnMobileData: Boolean,
        )

        private companion object {
            /** Survives a configuration change, so rotating does not re-read DataStore for the same values. */
            const val SUBSCRIPTION_TIMEOUT_MS = 5_000L
        }
    }

internal fun accountInfoOf(
    session: SessionState,
    saved: List<SavedServer>,
): AccountInfo? =
    when (session) {
        is SessionState.LoggedIn ->
            AccountInfo(
                userName = session.userName,
                serverName = session.serverName,
                serverAddress = saved.firstOrNull { it.id == session.serverId }?.address,
                savedAccountCount = saved.sumOf { it.accounts.size }.coerceAtLeast(1),
                savedServerNames = saved.map { it.name },
            )
        SessionState.LoggedOut, SessionState.Unknown -> null
    }
