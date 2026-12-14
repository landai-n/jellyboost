package dev.jellyboost.feature.detail.releases

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Upgrade
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.GlassDefaults
import dev.jellyboost.core.ui.theme.JellyfinTypeExtras
import dev.jellyboost.feature.detail.R
import java.util.Locale

/**
 * "Audio and subtitles" under the overview: one tag per language the file has, and — on a Jellyboost server, in
 * the open-source build — dashed tags for what a better version may add, with the action as a pill in the heading.
 */
@Composable
internal fun AudioSubtitlesSection(
    ui: TracksSectionUi,
    handlers: TracksHandlers,
    modifier: Modifier = Modifier,
) {
    if (!ui.visible) return
    val nameOf = rememberLanguageName()
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = Dimens.MinTouchTarget),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
        ) {
            val title = stringResource(R.string.detail_tracks_title)
            Text(
                text = title,
                style = JellyfinTypeExtras.SectionTitle,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            HeadingAction(ui = ui, handlers = handlers, nameOf = nameOf)
        }
        TrackRow(
            label = stringResource(R.string.detail_tracks_audio),
            tags = ui.audio,
            none = false,
            count = ui.countText().takeIf { ui.countOnAudio },
            nameOf = nameOf,
        )
        TrackRow(
            label = stringResource(R.string.detail_tracks_subtitles),
            tags = ui.subtitles,
            none = ui.subtitlesNone,
            count = ui.countText().takeIf { ui.countOnSubtitles },
            nameOf = nameOf,
        )
        if (ui.notSearched.isNotEmpty()) {
            Note(stringResource(R.string.detail_tracks_not_searched, listText(ui.notSearched.map(nameOf))))
        }
        if (ui.nothingFound) {
            Note(
                text = stringResource(R.string.detail_tracks_nothing_found),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (ui.failed) {
            Text(
                text = stringResource(R.string.detail_tracks_failed),
                style = NoteStyle,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
    }
}

@Composable
private fun HeadingAction(
    ui: TracksSectionUi,
    handlers: TracksHandlers,
    nameOf: (String) -> String,
) {
    when (val heading = ui.heading) {
        TracksHeading.None -> Unit
        is TracksHeading.Offer -> FindPill(heading, handlers.onFind, nameOf)
        is TracksHeading.Running -> RunningStatus(heading, handlers.onStop)
        TracksHeading.Updated -> {
            val updated = stringResource(R.string.detail_tracks_updated)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraSmall),
                modifier =
                    Modifier.semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    },
            ) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(StatusIconSize),
                )
                Text(text = updated, style = StatusStyle, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun FindPill(
    offer: TracksHeading.Offer,
    onFind: () -> Unit,
    nameOf: (String) -> String,
) {
    val label = pillLabel(offer, nameOf)
    val gains = listText(offer.gains.map { gainText(it, nameOf) })
    val spoken =
        if (offer.episodes != null) {
            pluralStringResource(R.plurals.detail_tracks_find_spoken_episodes, offer.episodes, gains, offer.episodes)
        } else {
            stringResource(R.string.detail_tracks_find_spoken, gains)
        }
    FilledTonalButton(
        onClick = onFind,
        contentPadding = PaddingValues(horizontal = Dimens.SpaceMedium),
        modifier = Modifier.widthIn(max = PillMaxWidth).semantics { contentDescription = spoken },
    ) {
        Icon(imageVector = Icons.Filled.Upgrade, contentDescription = null, modifier = Modifier.size(StatusIconSize))
        Text(text = label, maxLines = 1, modifier = Modifier.padding(start = Dimens.SpaceExtraSmall))
    }
}

@Composable
private fun RunningStatus(
    running: TracksHeading.Running,
    onStop: () -> Unit,
) {
    val text =
        when (running.status) {
            RunStatus.PREPARING -> stringResource(R.string.detail_tracks_status_preparing)
            RunStatus.SEARCHING -> stringResource(R.string.detail_tracks_status_searching)
            RunStatus.DOWNLOADING ->
                running.percent?.let { stringResource(R.string.detail_tracks_status_percent, it) }
                    ?: stringResource(R.string.detail_tracks_status_searching)
            RunStatus.ALMOST -> stringResource(R.string.detail_tracks_status_almost)
        }
    val spokenLabel = stringResource(R.string.detail_tracks_status_spoken)
    val percent = running.percent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraSmall),
        modifier =
            Modifier.clearAndSetSemantics {
                contentDescription = spokenLabel
                stateDescription = text
                liveRegion = LiveRegionMode.Polite
                progressBarRangeInfo =
                    if (percent != null) {
                        ProgressBarRangeInfo(percent / PERCENT, 0f..1f)
                    } else {
                        ProgressBarRangeInfo.Indeterminate
                    }
            },
    ) {
        if (percent != null) {
            CircularProgressIndicator(
                progress = { percent / PERCENT },
                modifier = Modifier.size(RingSize),
                strokeWidth = RingStroke,
            )
        } else {
            CircularProgressIndicator(modifier = Modifier.size(RingSize), strokeWidth = RingStroke)
        }
        Text(text = text, style = StatusStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
    val stopSpoken = stringResource(R.string.detail_tracks_stop_spoken)
    TextButton(
        onClick = onStop,
        enabled = !running.stopping,
        modifier = Modifier.semantics { contentDescription = stopSpoken },
    ) {
        Text(text = stringResource(R.string.detail_tracks_stop))
    }
}

/** One labelled row, read as one sentence: "Audio: English. A better version may add French." */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackRow(
    label: String,
    tags: List<TrackTag>,
    none: Boolean,
    count: String?,
    nameOf: (String) -> String,
) {
    if (tags.isEmpty() && !none) return
    val noneText = stringResource(R.string.detail_tracks_none)
    val original = stringResource(R.string.detail_tracks_original)
    val named = tags.map { it to (it.language?.let(nameOf) ?: original) }
    val sentence = trackRowSentence(label, named, none, noneText, count)
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = sentence },
    ) {
        Text(
            text = label,
            style = NoteStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .widthIn(min = RowLabelWidth)
                    .padding(top = Dimens.SpaceExtraSmall, end = Dimens.SpaceSmall),
        )
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
            verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (none && tags.none { it.style.isHeld() }) LanguageTag(text = noneText, style = TagStyle.HAS)
            named.forEach { (tag, name) ->
                val text =
                    if (tag.style ==
                        TagStyle.OFFER
                    ) {
                        stringResource(R.string.detail_tracks_offer_tag, name)
                    } else {
                        name
                    }
                LanguageTag(text = text, style = tag.style)
            }
            count?.let { Text(text = it, style = NoteStyle, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun trackRowSentence(
    label: String,
    named: List<Pair<TrackTag, String>>,
    none: Boolean,
    noneText: String,
    count: String?,
): String {
    fun namesOf(predicate: (TagStyle) -> Boolean) = named.filter { predicate(it.first.style) }.map { it.second }
    val has = namesOf { it.isHeld() }
    val offered = namesOf { it == TagStyle.OFFER }
    val searching = namesOf { it == TagStyle.SEARCHING }
    val held =
        when {
            has.isNotEmpty() -> listText(has)
            none -> noneText
            else -> null
        }
    val additions =
        listOfNotNull(
            offered.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.detail_tracks_may_add, listText(it)) },
            searching.takeIf { it.isNotEmpty() }?.let {
                stringResource(
                    R.string.detail_tracks_looking_for,
                    listText(it),
                )
            },
            count,
        )
    val labelled = stringResource(R.string.detail_tracks_row_spoken, label, held.orEmpty())
    return rowSentence(label, held?.let { labelled }, additions)
}

/**
 * "Audio: English. A better version may add French." — or, when the file's own tracks are not known (a series, a
 * season none of whose episodes says), the label alone opens the sentence: "Audio. A better version may add French."
 */
internal fun rowSentence(
    label: String,
    labelledHeld: String?,
    additions: List<String>,
): String = (listOf(labelledHeld ?: label) + additions).joinToString(". ")

private fun TagStyle.isHeld(): Boolean = this == TagStyle.HAS || this == TagStyle.GOT

@Composable
private fun LanguageTag(
    text: String,
    style: TagStyle,
) {
    val shape = RoundedCornerShape(TagRadius)
    val primary = MaterialTheme.colorScheme.primary
    val density = LocalDensity.current
    val dashed = style == TagStyle.OFFER || style == TagStyle.SEARCHING
    val base =
        when (style) {
            TagStyle.HAS ->
                Modifier
                    .background(MaterialTheme.colorScheme.surface, shape)
                    .border(GlassDefaults.HairlineWidth, GlassDefaults.PanelHairline, shape)
            TagStyle.GOT -> Modifier.background(primary.copy(alpha = TONAL_ALPHA), shape)
            TagStyle.OFFER, TagStyle.SEARCHING ->
                Modifier.drawBehind {
                    val stroke = with(density) { DashStroke.toPx() }
                    drawRoundRect(
                        color = primary,
                        cornerRadius = CornerRadius(with(density) { TagRadius.toPx() }),
                        style =
                            Stroke(
                                width = stroke,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(stroke * DASH, stroke * GAP)),
                            ),
                    )
                }
        }
    Box(
        modifier = base.heightIn(min = TagHeight).padding(horizontal = Dimens.SpaceSmall + 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = TagStyleText,
            color = if (dashed || style == TagStyle.GOT) primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun Note(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(text = text, style = NoteStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

@Composable
private fun TracksSectionUi.countText(): String? {
    val episodes = episodes ?: return null
    val total = totalEpisodes ?: return null
    return pluralStringResource(R.plurals.detail_tracks_episodes_of, total, episodes, total)
}

@Composable
private fun pillLabel(
    offer: TracksHeading.Offer,
    nameOf: (String) -> String,
): String {
    val languages = offer.gains.mapNotNull { it.languageOrNull() }.distinct()
    val original = Gain.Original in offer.gains
    val count = languages.size + if (original) 1 else 0
    return when {
        offer.generic || count > 2 || (original && count > 1) -> stringResource(R.string.detail_tracks_find_better)
        original -> stringResource(R.string.detail_tracks_find_original)
        count == 1 -> stringResource(R.string.detail_tracks_find_language, nameOf(languages.single()))
        else -> stringResource(R.string.detail_tracks_find_two, nameOf(languages[0]), nameOf(languages[1]))
    }
}

@Composable
private fun gainText(
    gain: Gain,
    nameOf: (String) -> String,
): String =
    when (gain) {
        is Gain.Audio -> stringResource(R.string.detail_tracks_gain_audio, nameOf(gain.language))
        is Gain.Subtitles -> stringResource(R.string.detail_tracks_gain_subtitles, nameOf(gain.language))
        Gain.Original -> stringResource(R.string.detail_tracks_gain_original)
    }

/** "English", "English and French", "English, French and Spanish": the joining word is the language's own. */
@Composable
internal fun listText(parts: List<String>): String =
    when (parts.size) {
        0 -> ""
        1 -> parts.single()
        else -> stringResource(R.string.detail_tracks_list_and, parts.dropLast(1).joinToString(", "), parts.last())
    }

/** "fr" → "French" in the interface language; the code itself when the device cannot name it. */
@Composable
internal fun rememberLanguageName(): (String) -> String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { { code: String -> languageName(code, locale) } }
}

internal fun languageName(
    code: String,
    uiLocale: Locale,
): String {
    val name = Locale.forLanguageTag(code).getDisplayLanguage(uiLocale)
    if (name.isNullOrBlank() || name.equals(code, ignoreCase = true)) return code
    return name.replaceFirstChar { it.titlecase(uiLocale) }
}

private const val PERCENT = 100f
private const val TONAL_ALPHA = 0.16f
private const val DASH = 3f
private const val GAP = 2f
private val RowLabelWidth = 72.dp
private val TagHeight = 28.dp
private val TagRadius = 8.dp
private val DashStroke = 1.5.dp
private val StatusIconSize = 16.dp
private val RingSize = 16.dp
private val RingStroke = 2.dp
private val PillMaxWidth = 240.dp
private val NoteStyle = TextStyle(fontSize = 12.sp, lineHeight = 17.sp)
private val StatusStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.W600)
private val TagStyleText = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.W600)
