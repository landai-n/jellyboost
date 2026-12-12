package dev.jellyboost.feature.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import dev.jellyboost.core.common.formatBytes
import dev.jellyboost.core.common.model.SegmentSkipMode
import dev.jellyboost.core.common.model.ThemeMode
import dev.jellyboost.feature.settings.languages.LanguagesStatus
import dev.jellyboost.feature.settings.languages.LanguagesUiState
import dev.jellyboost.feature.settings.languages.languageName
import java.util.Locale

/**
 * A hub row's summary is the category's **current state**, never a list of what it contains — that
 * sentence is the whole payment for the extra tap.
 *
 * The parts are resource *ids*, not text: a summary derived into a `String` would be resolved in
 * whatever language happened to be current when the state was built, and `MissingTranslation`
 * cannot see a Kotlin literal (see `UiText`'s KDoc, and `docs/features/localization.md`). Each part
 * is resolved by [summaryText] at draw time instead, which is also what makes every function below
 * a pure one a unit test can read.
 */
@Immutable
internal sealed interface SummaryPart {
    /** A preference's own value, drawn as its label says it. */
    @Immutable
    data class Label(
        @StringRes val labelRes: Int,
    ) : SummaryPart

    /**
     * A switch, drawn as its label plus its state. The frame is a format string rather than a
     * concatenation so a language can put the state word first; `%1$s` is [labelRes] resolved in
     * the same locale, in the same frame.
     */
    @Immutable
    data class Toggle(
        @StringRes val labelRes: Int,
        val on: Boolean,
    ) : SummaryPart

    /** How much of the device the downloads have taken. */
    @Immutable
    data class Storage(
        val usedBytes: Long,
    ) : SummaryPart

    /** A language code, named in the UI language at draw time. */
    @Immutable
    data class Language(
        val code: String,
    ) : SummaryPart

    /** Languages named at draw time and comma-joined, in the order given. */
    @Immutable
    data class LanguageList(
        val codes: List<String>,
    ) : SummaryPart

    /** "Library default (French)", or "Library default" when the server named no library language. */
    @Immutable
    data class LibraryDefault(
        val libraryLanguages: List<String>,
    ) : SummaryPart

    /** Text that arrives already worded from outside the string table — a version name. */
    @Immutable
    data class Raw(
        val value: String,
    ) : SummaryPart
}

/**
 * The mocks' separator. Punctuation rather than a resource: it is a speech pause between two
 * independently-translated clauses, and no language reorders a middle dot.
 */
internal const val SUMMARY_SEPARATOR = " · "

/**
 * Intro rather than outro, and the skip choice before picture-in-picture: one row cannot hold the
 * page's six preferences, so it leads with the two a user is most likely to have changed. The
 * subtitle-appearance pair is deliberately not among them — both default to following the device,
 * and a summary that named a setting nobody had touched would crowd out the two that say something.
 */
internal fun playbackSummary(
    introSkipMode: SegmentSkipMode,
    pipOnLeave: Boolean,
): List<SummaryPart> =
    listOf(
        SummaryPart.Label(introSkipMode.labelRes()),
        SummaryPart.Toggle(R.string.settings_pip, pipOnLeave),
    )

/**
 * The two facts the Downloads page draws at its top, in the order it draws them.
 *
 * `Wi-Fi only` carries its state rather than appearing bare: a bare label reads as "this is on"
 * whichever way the switch is set, which is the one thing a state summary must not do.
 */
internal fun downloadsSummary(
    downloadOverWifiOnly: Boolean,
    usedBytes: Long,
): List<SummaryPart> =
    listOf(
        SummaryPart.Toggle(R.string.settings_wifi_only, downloadOverWifiOnly),
        SummaryPart.Storage(usedBytes),
    )

/**
 * @param dynamicColorAvailable false below API 31, where the row itself is **absent, not disabled**
 *   — so the summary must not name a preference the page will not show either.
 */
internal fun appearanceSummary(
    themeMode: ThemeMode,
    dynamicColorEnabled: Boolean,
    dynamicColorAvailable: Boolean,
): List<SummaryPart> =
    listOfNotNull(
        SummaryPart.Label(themeMode.labelRes()),
        SummaryPart
            .Toggle(R.string.settings_dynamic_color, dynamicColorEnabled)
            .takeIf { dynamicColorAvailable },
    )

/**
 * How full the volume is, for the meter under the storage row. The denominator is the whole volume
 * — used plus free — not the downloads, so the bar answers "how much room is left on this device"
 * rather than "how much of my downloads have I downloaded".
 *
 * A volume that reports nothing draws an empty track rather than a full one: an unknown size is not
 * a size of zero, and a bar pinned to 100% would read as a device out of room.
 *
 * Duplicated arithmetic with `:feature:downloads`' `usageFraction`, and it has to be: features never
 * depend on each other, and a shared home in `:core:common` for one division is not worth the seam.
 */
internal fun storageUsedFraction(
    usedBytes: Long,
    availableBytes: Long,
): Float {
    val total = usedBytes + availableBytes
    return if (total <= 0L) 0f else (usedBytes.toFloat() / total).coerceIn(0f, 1f)
}

internal fun networkSummary(forceOffline: Boolean): List<SummaryPart> =
    listOf(SummaryPart.Toggle(R.string.settings_offline_mode, forceOffline))

/** The metadata language as the Language row and the hub name it: a language, or the library default. */
internal fun metadataLanguagePart(languages: LanguagesUiState): SummaryPart =
    languages.metadataLanguage?.let { SummaryPart.Language(it) }
        ?: SummaryPart.LibraryDefault(languages.libraryLanguages)

/** The hub keeps naming a value read earlier while offline; it is the page's rows that cannot change it. */
internal fun languagesHubSummary(languages: LanguagesUiState): List<SummaryPart> =
    if (languages.known) {
        listOf(metadataLanguagePart(languages))
    } else {
        listOf(SummaryPart.Label(languages.status.unknownValueLabelRes()))
    }

internal fun metadataLanguageRowSummary(languages: LanguagesUiState): SummaryPart =
    when {
        languages.status != LanguagesStatus.READY -> SummaryPart.Label(languages.status.unknownValueLabelRes())
        else -> metadataLanguagePart(languages)
    }

internal fun understoodLanguagesRowSummary(languages: LanguagesUiState): SummaryPart =
    when {
        languages.status != LanguagesStatus.READY -> SummaryPart.Label(languages.status.unknownValueLabelRes())
        languages.understoodLanguages.isEmpty() -> SummaryPart.Label(R.string.settings_languages_none_yet)
        else -> SummaryPart.LanguageList(languages.understoodLanguages)
    }

@StringRes
private fun LanguagesStatus.unknownValueLabelRes(): Int =
    when (this) {
        LanguagesStatus.OFFLINE -> R.string.settings_languages_offline
        LanguagesStatus.LOAD_FAILED -> R.string.settings_languages_load_failed
        LanguagesStatus.READY, LanguagesStatus.LOADING -> R.string.settings_languages_loading
    }

/** What the binary is and what may be done with it — the two facts GPL-3.0 §4 makes load-bearing. */
internal fun aboutSummary(appVersion: String): List<SummaryPart> =
    listOf(
        SummaryPart.Raw(appVersion),
        SummaryPart.Label(R.string.settings_licence_short),
    )

/**
 * Every hub summary, derived once. The hub takes this rather than the whole [SettingsUiState]: a
 * state parameter would redraw all six rows on a storage tick that only one of them draws, which is
 * exactly the whole-UiState parameter strong skipping cannot help with.
 */
@Immutable
internal data class HubSummaries(
    val playback: List<SummaryPart>,
    /** `null` while the Languages row is absent. */
    val languages: List<SummaryPart>?,
    val downloads: List<SummaryPart>,
    val appearance: List<SummaryPart>,
    val network: List<SummaryPart>,
    val about: List<SummaryPart>,
) {
    fun of(category: SettingsCategory): List<SummaryPart> =
        when (category) {
            SettingsCategory.PLAYBACK -> playback
            SettingsCategory.LANGUAGES -> languages.orEmpty()
            SettingsCategory.DOWNLOADS -> downloads
            SettingsCategory.APPEARANCE -> appearance
            SettingsCategory.NETWORK -> network
            SettingsCategory.ABOUT -> about
        }
}

/**
 * @param dynamicColorAvailable the *same* fact the Appearance page tests before drawing the
 *   wallpaper-colour row. Threaded through rather than read here so the row and the summary cannot
 *   drift into one naming a preference the other refuses to show.
 */
internal fun hubSummaries(
    state: SettingsUiState,
    appVersion: String,
    dynamicColorAvailable: Boolean,
): HubSummaries =
    HubSummaries(
        playback = playbackSummary(state.introSkipMode, state.pipOnLeave),
        languages = state.languages?.let(::languagesHubSummary),
        downloads = downloadsSummary(state.downloadOverWifiOnly, state.storage.usedBytes),
        appearance =
            appearanceSummary(state.themeMode, state.dynamicColorEnabled, dynamicColorAvailable),
        network = networkSummary(state.forceOffline),
        about = aboutSummary(appVersion),
    )

/**
 * Built with a loop rather than `joinToString`: its transform is not a `@Composable` lambda, and
 * every part below is resolved from a resource.
 */
@Composable
@ReadOnlyComposable
internal fun List<SummaryPart>.summaryText(): String {
    val joined = StringBuilder()
    forEachIndexed { index, part ->
        if (index > 0) joined.append(SUMMARY_SEPARATOR)
        joined.append(part.text())
    }
    return joined.toString()
}

@Composable
@ReadOnlyComposable
private fun SummaryPart.text(): String =
    when (this) {
        is SummaryPart.Label -> stringResource(labelRes)
        is SummaryPart.Toggle ->
            stringResource(
                if (on) R.string.settings_hub_state_on else R.string.settings_hub_state_off,
                stringResource(labelRes),
            )

        is SummaryPart.Storage ->
            stringResource(R.string.settings_hub_storage_used, formatBytes(usedBytes))

        is SummaryPart.Raw -> stringResource(R.string.settings_hub_version, value)

        is SummaryPart.Language -> languageName(code, LocalConfiguration.current.locales[0])

        is SummaryPart.LanguageList -> languageList(codes, LocalConfiguration.current.locales[0])

        is SummaryPart.LibraryDefault ->
            if (libraryLanguages.isEmpty()) {
                stringResource(R.string.settings_languages_library_default)
            } else {
                stringResource(
                    R.string.settings_languages_library_default_named,
                    languageList(libraryLanguages, LocalConfiguration.current.locales[0]),
                )
            }
    }

/** The design's "French, English": names in a list rather than a sentence. */
internal fun languageList(
    codes: List<String>,
    locale: Locale,
): String = codes.joinToString(", ") { languageName(it, locale) }

internal fun ThemeMode.labelRes(): Int =
    when (this) {
        ThemeMode.SYSTEM -> R.string.settings_theme_system
        ThemeMode.LIGHT -> R.string.settings_theme_light
        ThemeMode.DARK -> R.string.settings_theme_dark
    }

internal fun SegmentSkipMode.labelRes(): Int =
    when (this) {
        SegmentSkipMode.OFF -> R.string.settings_skip_mode_off
        SegmentSkipMode.SHOW_BUTTON -> R.string.settings_skip_mode_show_button
        SegmentSkipMode.AUTO_SKIP -> R.string.settings_skip_mode_auto
    }
