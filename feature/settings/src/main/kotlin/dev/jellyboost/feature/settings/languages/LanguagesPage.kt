package dev.jellyboost.feature.settings.languages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.jellyboost.core.ui.component.JellyboostAlertDialog
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.feature.settings.R
import dev.jellyboost.feature.settings.SettingsPanel
import dev.jellyboost.feature.settings.SettingsRowSeparator
import dev.jellyboost.feature.settings.SettingsValueRow
import dev.jellyboost.feature.settings.metadataLanguageRowSummary
import dev.jellyboost.feature.settings.summaryText
import dev.jellyboost.feature.settings.understoodLanguagesRowSummary

/**
 * One panel, so no eyebrow. Offline both rows are disabled and say so; the values read earlier come back with the
 * connection. The question after a new language sits here because the picker that saved it has already closed.
 */
@Composable
internal fun LanguagesPage(
    languages: LanguagesUiState,
    onAcceptOffer: () -> Unit,
    onDeclineOffer: () -> Unit,
) {
    val routes = LocalLanguagesRoutes.current
    val enabled = languages.status == LanguagesStatus.READY
    SettingsPanel {
        SettingsValueRow(
            label = stringResource(R.string.settings_languages_language),
            value = listOf(metadataLanguageRowSummary(languages)).summaryText(),
            caption = stringResource(R.string.settings_languages_language_caption),
            enabled = enabled,
            onClick = routes.onOpenLanguage,
        )
        SettingsRowSeparator()
        SettingsValueRow(
            label = stringResource(R.string.settings_languages_understood),
            value = listOf(understoodLanguagesRowSummary(languages)).summaryText(),
            caption = stringResource(R.string.settings_languages_understood_caption),
            enabled = enabled,
            onClick = routes.onOpenUnderstood,
        )
    }
    Text(
        text = stringResource(R.string.settings_languages_downloads_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Dimens.SpaceExtraSmall),
    )

    languages.offer?.let { offer ->
        TrackOfferDialog(offer = offer, onAccept = onAcceptOffer, onDecline = onDeclineOffer)
    }
}

/**
 * Worded after which preferences are empty: both, audio only, or subtitles only. A failed answer keeps the dialog
 * up with the reason; "Use" stays only when trying again could work.
 */
@Composable
internal fun TrackOfferDialog(
    offer: TrackOfferUiState,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    val name = languageName(offer.language, LocalConfiguration.current.locales[0])
    val (titleRes, bodyRes) =
        when {
            offer.audio && offer.subtitles ->
                R.string.settings_languages_offer_both_title to R.string.settings_languages_offer_both_body

            offer.audio -> R.string.settings_languages_offer_audio_title to R.string.settings_languages_offer_audio_body
            else ->
                R.string.settings_languages_offer_subtitles_title to
                    R.string.settings_languages_offer_subtitles_body
        }
    JellyboostAlertDialog(
        onDismissRequest = { if (!offer.saving) onDecline() },
        confirmButton = {
            if (offer.failure != SaveFailure.PERMANENT) {
                TextButton(onClick = onAccept, enabled = !offer.saving) {
                    Text(text = stringResource(R.string.settings_languages_offer_use, name))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDecline, enabled = !offer.saving) {
                Text(text = stringResource(R.string.settings_languages_offer_not_now))
            }
        },
        title = { Text(text = stringResource(titleRes, name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium)) {
                Text(text = stringResource(bodyRes, name))
                val status =
                    when {
                        offer.saving -> R.string.settings_languages_saving
                        offer.failure == SaveFailure.TRANSIENT -> R.string.settings_languages_save_failed
                        offer.failure == SaveFailure.PERMANENT -> R.string.settings_languages_save_refused
                        else -> null
                    }
                if (status != null) {
                    Text(
                        text = stringResource(status),
                        style = MaterialTheme.typography.bodySmall,
                        color =
                            if (offer.failure != null) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
    )
}
