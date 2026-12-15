package dev.jellyboost.feature.settings

import dev.jellyboost.core.common.model.DownloadQuality
import dev.jellyboost.core.common.model.SegmentSkipMode
import dev.jellyboost.core.common.model.SubtitleBackground
import dev.jellyboost.core.common.model.SubtitleTextSize
import dev.jellyboost.core.common.model.ThemeMode
import dev.jellyboost.data.downloads.model.StorageLocations
import dev.jellyboost.data.downloads.model.StorageUsage
import dev.jellyboost.feature.settings.languages.LanguagesUiState

/**
 * The screen owns no state of its own, so a preference changed elsewhere is already correct here.
 * The defaults match the preference store's, so the first frame is not a flicker of wrong switches.
 */
data class SettingsUiState(
    val introSkipMode: SegmentSkipMode = SegmentSkipMode.SHOW_BUTTON,
    val outroSkipMode: SegmentSkipMode = SegmentSkipMode.SHOW_BUTTON,
    val pipOnLeave: Boolean = true,
    val trailerPreviews: Boolean = true,
    /** Means nothing while [trailerPreviews] is off, when its switch is drawn disabled. */
    val trailerPreviewsOnMobileData: Boolean = false,
    /** Read when the player is built, so the switch describes the *next* video, not the one playing. */
    val styledAssSubtitles: Boolean = false,
    val subtitleTextSize: SubtitleTextSize = SubtitleTextSize.DEFAULT,
    val subtitleBackground: SubtitleBackground = SubtitleBackground.DEFAULT,
    val downloadOverWifiOnly: Boolean = true,
    /** What future downloads are fetched at; the running queue keeps whatever it was enqueued with. */
    val downloadQuality: DownloadQuality = DownloadQuality.ORIGINAL,
    val forceOffline: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** Ignored below API 31, where the row is not drawn at all. */
    val dynamicColorEnabled: Boolean = false,
    val storage: StorageUsage = StorageUsage(),
    val storageLocations: StorageLocations = StorageLocations(),
    val account: AccountInfo? = null,
    /**
     * Only ever goes up: telling an unreachable server the session ended takes seconds, and the
     * sign-out completing navigates away, so there is nothing to lower it for.
     */
    val signingOut: Boolean = false,
    /** `null` on any server that is not a Jellyboost one: the Languages row and page are absent. */
    val languages: LanguagesUiState? = null,
    val languagesGone: Boolean = false,
)

/**
 * The signed-in account and what the device holds besides it: the Account page's identity row and its
 * Switch account / Manage servers summaries.
 *
 * @property serverAddress the address the session was restored or switched onto; `null` until the saved
 *   servers have been read.
 */
data class AccountInfo(
    val userName: String,
    val serverName: String,
    val serverAddress: String? = null,
    val savedAccountCount: Int = 1,
    val savedServerNames: List<String> = emptyList(),
)
