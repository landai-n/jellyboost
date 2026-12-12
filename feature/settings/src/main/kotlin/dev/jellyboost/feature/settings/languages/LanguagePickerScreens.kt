package dev.jellyboost.feature.settings.languages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.jellyboost.core.ui.component.JellyboostSnackbarHost
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.feature.settings.LeaveWhenGone
import dev.jellyboost.feature.settings.R
import dev.jellyboost.feature.settings.SettingsCheckboxRow
import dev.jellyboost.feature.settings.SettingsChoiceGroup
import dev.jellyboost.feature.settings.SettingsChoiceRow
import dev.jellyboost.feature.settings.SettingsPageChrome
import dev.jellyboost.feature.settings.SettingsPanel
import dev.jellyboost.feature.settings.SettingsRowSeparator
import dev.jellyboost.feature.settings.SettingsSection
import dev.jellyboost.feature.settings.languageList
import java.util.Locale
import dev.jellyboost.core.ui.R as CoreUiR

/** What both pickers can do; remembered once per view model so the lists skip recomposition. */
@Immutable
internal data class LanguagePickerActions(
    val onFilter: (String) -> Unit = {},
    val onChoose: (String?) -> Unit = {},
    val onToggle: (String) -> Unit = {},
    val onRetryList: () -> Unit = {},
)

/** "Language": choosing a row saves it and returns to the Languages page. */
@Composable
fun SettingsLanguagePickerScreen(
    viewModel: LanguagePickerViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PickerScaffold(
        viewModel = viewModel,
        title = stringResource(R.string.settings_languages_language),
        onBack = onBack,
        modifier = modifier,
    ) { state, actions -> MetadataLanguagePicker(state = state, actions = actions) }
}

/** "Languages I understand": every tick is saved as it is made. */
@Composable
fun SettingsUnderstoodLanguagesScreen(
    viewModel: LanguagePickerViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PickerScaffold(
        viewModel = viewModel,
        title = stringResource(R.string.settings_languages_understood),
        onBack = onBack,
        modifier = modifier,
    ) { state, actions -> UnderstoodLanguagesPicker(state = state, actions = actions) }
}

@Composable
private fun PickerScaffold(
    viewModel: LanguagePickerViewModel,
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (LanguagePickerUiState, LanguagePickerActions) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val actions =
        remember(viewModel) {
            LanguagePickerActions(
                onFilter = viewModel::setFilter,
                onChoose = viewModel::chooseMetadataLanguage,
                onToggle = viewModel::toggleUnderstood,
                onRetryList = viewModel::retryCultures,
            )
        }
    val currentOnBack by rememberUpdatedState(onBack)
    LaunchedEffect(viewModel) { viewModel.done.collect { currentOnBack() } }
    LeaveWhenGone(gone = state.gone, onGone = onBack)

    val snackbar = remember { SnackbarHostState() }
    PickerMessageEffect(
        message = state.message,
        hostState = snackbar,
        onRetry = viewModel::retry,
        onShown = viewModel::messageShown,
    )

    Box(modifier = modifier.fillMaxSize()) {
        SettingsPageChrome(title = title, onBack = onBack) {
            content(state, actions)
        }
        JellyboostSnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
    }
}

/** A transient failure carries Retry, which sends the same change again; a refused one only says so. */
@Composable
private fun PickerMessageEffect(
    message: PickerMessage?,
    hostState: SnackbarHostState,
    onRetry: () -> Unit,
    onShown: () -> Unit,
) {
    val text =
        message?.let {
            stringResource(
                if (it.failure == SaveFailure.TRANSIENT) {
                    R.string.settings_languages_save_failed
                } else {
                    R.string.settings_languages_save_refused
                },
            )
        }
    val retryLabel = stringResource(CoreUiR.string.state_retry)
    val currentOnRetry by rememberUpdatedState(onRetry)
    val currentOnShown by rememberUpdatedState(onShown)
    LaunchedEffect(message) {
        if (message == null || text == null) return@LaunchedEffect
        val result =
            hostState.showSnackbar(
                message = text,
                actionLabel = retryLabel.takeIf { message.failure == SaveFailure.TRANSIENT },
                duration = SnackbarDuration.Long,
            )
        currentOnShown()
        if (result == SnackbarResult.ActionPerformed) currentOnRetry()
    }
}

@Composable
internal fun MetadataLanguagePicker(
    state: LanguagePickerUiState,
    actions: LanguagePickerActions,
) {
    val locale = LocalConfiguration.current.locales[0]
    val options = remember(state.cultures, locale) { languageOptions(state.cultures, locale) }
    val shown = remember(options, state.filter, locale) { options.filter { it.matches(state.filter, locale) } }

    Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceLarge)) {
        FindLanguageField(filter = state.filter, onFilter = actions.onFilter)
        PickerBody(state = state, matchCount = shown.size, onRetryList = actions.onRetryList) {
            SettingsPanel {
                val group = stringResource(R.string.settings_languages_picker_group)
                SettingsChoiceGroup(label = group) {
                    if (state.filter.isBlank()) {
                        SettingsChoiceRow(
                            groupLabel = group,
                            label = stringResource(R.string.settings_languages_library_default),
                            supportingText = libraryDefaultSupporting(state.libraryLanguages, locale),
                            selected = state.known && state.metadataLanguage == null,
                            enabled = state.canChange && !state.saving,
                            onSelect = { actions.onChoose(null) },
                        )
                    }
                    shown.forEach { option ->
                        SettingsChoiceRow(
                            groupLabel = group,
                            label = option.name,
                            selected = state.metadataLanguage?.let(::baseLanguage) == option.code.lowercase(),
                            enabled = state.canChange && !state.saving,
                            onSelect = { actions.onChoose(option.code) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun UnderstoodLanguagesPicker(
    state: LanguagePickerUiState,
    actions: LanguagePickerActions,
) {
    val locale = LocalConfiguration.current.locales[0]
    val options = remember(state.cultures, locale) { languageOptions(state.cultures, locale) }
    val sections =
        remember(options, state.openedTicks, state.filter, locale) {
            understoodSections(options, state.openedTicks, locale).filtered(state.filter, locale)
        }
    val ticked = remember(state.understoodLanguages) { state.understoodLanguages.map(::baseLanguage).toSet() }

    Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceLarge)) {
        FindLanguageField(filter = state.filter, onFilter = actions.onFilter)
        Text(
            text = stringResource(R.string.settings_languages_understood_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Dimens.SpaceExtraSmall),
        )
        PickerBody(
            state = state,
            matchCount = sections.ticked.size + sections.rest.size,
            onRetryList = actions.onRetryList,
        ) {
            if (sections.ticked.isNotEmpty()) {
                SettingsSection(title = stringResource(R.string.settings_languages_ticked)) {
                    CheckboxRows(options = sections.ticked, ticked = ticked, state = state, onToggle = actions.onToggle)
                }
            }
            if (sections.rest.isNotEmpty()) {
                SettingsSection(title = stringResource(R.string.settings_languages_all)) {
                    CheckboxRows(options = sections.rest, ticked = ticked, state = state, onToggle = actions.onToggle)
                }
            }
        }
    }
}

@Composable
private fun CheckboxRows(
    options: List<LanguageOption>,
    ticked: Set<String>,
    state: LanguagePickerUiState,
    onToggle: (String) -> Unit,
) {
    options.forEachIndexed { index, option ->
        key(option.code) {
            if (index > 0) SettingsRowSeparator()
            SettingsCheckboxRow(
                label = option.name,
                checked = baseLanguage(option.code) in ticked,
                enabled = state.canChange,
                onCheckedChange = { onToggle(option.code) },
            )
        }
    }
}

/**
 * The list once the server's languages are in; the loading and failed states otherwise, both announced. While
 * filtering, how many languages match is announced as the filter changes.
 */
@Composable
private fun PickerBody(
    state: LanguagePickerUiState,
    matchCount: Int,
    onRetryList: () -> Unit,
    content: @Composable () -> Unit,
) {
    when (state.culturesStatus) {
        CulturesStatus.LOADING ->
            Box(modifier = Modifier.fillMaxWidth().padding(Dimens.SpaceLarge), contentAlignment = Alignment.Center) {
                val loading = stringResource(CoreUiR.string.state_loading)
                CircularProgressIndicator(
                    modifier =
                        Modifier.semantics {
                            contentDescription = loading
                            liveRegion = LiveRegionMode.Polite
                        },
                )
            }

        CulturesStatus.FAILED ->
            Column(
                modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.settings_languages_list_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onRetryList) { Text(text = stringResource(CoreUiR.string.state_retry)) }
            }

        CulturesStatus.READY -> {
            if (!state.online) {
                StatusLine(text = stringResource(R.string.settings_languages_offline))
            }
            StatusLine(text = matchLine(filter = state.filter, matchCount = matchCount))
            if (matchCount > 0) content()
        }
    }
}

@Composable
private fun matchLine(
    filter: String,
    matchCount: Int,
): String =
    when {
        filter.isBlank() -> ""
        matchCount == 0 -> stringResource(R.string.settings_languages_no_match, filter.trim())
        else -> pluralStringResource(R.plurals.settings_languages_match_count, matchCount, matchCount)
    }

@Composable
private fun StatusLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
            Modifier
                .padding(horizontal = Dimens.SpaceExtraSmall)
                .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** Narrows the list below; it searches language names, not the library. */
@Composable
private fun FindLanguageField(
    filter: String,
    onFilter: (String) -> Unit,
) {
    OutlinedTextField(
        value = filter,
        onValueChange = onFilter,
        label = { Text(text = stringResource(R.string.settings_languages_find)) },
        leadingIcon = { Icon(imageVector = Icons.Filled.Search, contentDescription = null) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun libraryDefaultSupporting(
    libraryLanguages: List<String>,
    locale: Locale,
): String? {
    if (libraryLanguages.isEmpty()) return null
    return pluralStringResource(
        R.plurals.settings_languages_library_default_supporting,
        libraryLanguages.size,
        languageList(libraryLanguages, locale),
    )
}

/**
 * The understood picker's two sections, from the ticks as they were when the picker opened: those languages in
 * tick order (a code the server's list lacks is still shown, named by the device), then every other language in
 * list order. A tick made since only changes its row's checkbox.
 */
@Immutable
internal data class UnderstoodSections(
    val ticked: List<LanguageOption>,
    val rest: List<LanguageOption>,
) {
    fun filtered(
        filter: String,
        locale: Locale,
    ) = UnderstoodSections(
        ticked = ticked.filter { it.matches(filter, locale) },
        rest = rest.filter { it.matches(filter, locale) },
    )
}

internal fun understoodSections(
    options: List<LanguageOption>,
    understood: List<String>,
    locale: Locale,
): UnderstoodSections {
    val tickedCodes = understood.map(::baseLanguage).distinct()
    val ticked =
        tickedCodes.map { code ->
            options.firstOrNull { it.code.lowercase() == code }
                ?: LanguageOption(code, null, languageName(code, locale))
        }
    return UnderstoodSections(ticked = ticked, rest = options.filterNot { it.code.lowercase() in tickedCodes })
}
