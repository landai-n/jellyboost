package dev.jellyboost.feature.detail.missing

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.GlassDefaults
import dev.jellyboost.core.ui.theme.POSTER_ASPECT_RATIO
import dev.jellyboost.core.ui.theme.THUMB_ASPECT_RATIO
import dev.jellyboost.feature.detail.DetailEdgePadding
import dev.jellyboost.feature.detail.R
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The words of a badge, also what a screen reader says for it. */
@Composable
internal fun badgeText(badge: MissingBadge): String =
    when (badge) {
        is MissingBadge.Count -> pluralStringResource(R.plurals.detail_missing_count, badge.missing, badge.missing)
        MissingBadge.Missing -> stringResource(R.string.detail_missing_badge)
        MissingBadge.Requested -> stringResource(R.string.detail_missing_requested)
        MissingBadge.Upcoming -> stringResource(R.string.detail_missing_upcoming)
        is MissingBadge.Downloading -> stringResource(R.string.detail_missing_downloading, badge.percent)
    }

/**
 * A season the library does not have, slotted among the real ones: a dashed poster with its badge, the season's
 * name, and either "Tap to request" or its episode count. Not a control unless [SeasonCard.Placeholder.requestable].
 */
@Composable
internal fun SeasonPlaceholderCard(
    card: SeasonCard.Placeholder,
    onRequest: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = card.name ?: stringResource(R.string.detail_missing_season_title, card.seasonNumber)
    val subtitle =
        if (card.requestable) {
            stringResource(R.string.detail_missing_tap_to_request)
        } else {
            pluralStringResource(R.plurals.detail_missing_episodes, card.episodeCount, card.episodeCount)
        }
    val badge = card.badge?.let { badgeText(it) }
    val notInLibrary = stringResource(R.string.detail_missing_not_in_library)
    val sentence = listOfNotNull(title, notInLibrary, badge, subtitle).joinToString(", ")
    val action = stringResource(R.string.detail_missing_request_season_spoken, card.seasonNumber)
    Column(
        modifier =
            modifier
                .width(Dimens.PosterWidth)
                .then(
                    if (card.requestable) {
                        Modifier.clickable(enabled = !card.inFlight, onClickLabel = action, role = Role.Button) {
                            onRequest(card.seasonNumber)
                        }
                    } else {
                        Modifier
                    },
                ).clearAndSetSemantics {
                    contentDescription = sentence
                    if (card.requestable) role = Role.Button
                },
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
    ) {
        GhostArt(aspectRatio = POSTER_ASPECT_RATIO, width = Dimens.PosterWidth, badge = badge, progress = null)
        Text(
            text = title,
            style = CardTitleStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = CardMetaStyle,
            color =
                if (card.requestable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * An episode the library does not have, in the shape of the page's own episode cards, greyed, with a dashed
 * thumbnail. The text is read as one sentence; Request (or the state badge) sits where the real card's play button
 * does — bottom right of a strip card, under the text of a stacked one — so it never takes the text's width.
 */
@Composable
internal fun MissingEpisodeRow(
    entry: EpisodeEntry.Placeholder,
    strip: Boolean,
    onRequest: (season: Int, episode: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val texts = episodeTexts(entry)
    val shape = RoundedCornerShape(Dimens.PanelRadius)
    val card =
        modifier
            .then(
                if (strip) {
                    Modifier.width(
                        StripCardWidth,
                    )
                } else {
                    Modifier.fillMaxWidth().padding(horizontal = DetailEdgePadding)
                },
            ).clip(shape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = GHOST_FILL_ALPHA), shape)
            .padding(CardPadding)
    if (strip) {
        Column(modifier = card, verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium)) {
                GhostArt(
                    aspectRatio = THUMB_ASPECT_RATIO,
                    width = StripArtWidth,
                    badge = null,
                    progress = entry.progress,
                )
                EpisodeTextBlock(texts = texts, progress = entry.progress, modifier = Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                EpisodeTrailing(entry = entry, onRequest = onRequest)
            }
        }
    } else {
        Row(modifier = card, horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium)) {
            GhostArt(aspectRatio = THUMB_ASPECT_RATIO, width = StackedArtWidth, badge = null, progress = entry.progress)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall)) {
                EpisodeTextBlock(texts = texts, progress = entry.progress, modifier = Modifier.fillMaxWidth())
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    EpisodeTrailing(entry = entry, onRequest = onRequest)
                }
            }
        }
    }
}

/** "3. Name" and "Jun 13, 2024 · Missing", greyed, read as the card's one sentence (with a download's progress). */
@Composable
private fun EpisodeTextBlock(
    texts: EpisodeTexts,
    progress: Float?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier.clearAndSetSemantics {
                contentDescription = texts.sentence
                progress?.let { progressBarRangeInfo = ProgressBarRangeInfo(it.coerceIn(0f, 1f), 0f..1f) }
            },
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraSmall),
    ) {
        Text(
            text = texts.title,
            style = CardTitleStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        texts.secondary?.let {
            Text(text = it, style = CardMetaStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
}

private data class EpisodeTexts(
    val title: String,
    val secondary: String?,
    val sentence: String,
)

@Composable
private fun episodeTexts(entry: EpisodeEntry.Placeholder): EpisodeTexts {
    val title =
        entry.name?.let { stringResource(R.string.detail_missing_episode_title, entry.episode, it) }
            ?: stringResource(R.string.detail_missing_episode_unnamed, entry.episode)
    val date = entry.airDate?.let { rememberShortDate(it) }
    val dateLine = if (date != null && entry.upcoming) stringResource(R.string.detail_missing_airs, date) else date
    val secondary =
        if (entry.requestable) {
            dateLine?.let { stringResource(R.string.detail_missing_suffix, it) }
                ?: stringResource(R.string.detail_missing_badge)
        } else {
            dateLine
        }
    val badge = entry.badge?.let { badgeText(it) }
    val notInLibrary = stringResource(R.string.detail_missing_not_in_library)
    return EpisodeTexts(
        title,
        secondary,
        listOfNotNull(title, notInLibrary, secondary, badge).distinct().joinToString(", "),
    )
}

/** Request, as an action of its own naming the episode; otherwise the state badge, already in the row's sentence. */
@Composable
private fun EpisodeTrailing(
    entry: EpisodeEntry.Placeholder,
    onRequest: (season: Int, episode: Int) -> Unit,
) {
    if (entry.requestable) {
        val spoken =
            entry.name?.let { stringResource(R.string.detail_missing_request_spoken, entry.episode, it) }
                ?: stringResource(R.string.detail_missing_request_unnamed_spoken, entry.episode)
        OutlinedButton(
            onClick = { onRequest(entry.season, entry.episode) },
            enabled = !entry.inFlight,
            modifier = Modifier.semantics { contentDescription = spoken },
        ) {
            Text(text = stringResource(R.string.detail_missing_request), maxLines = 1)
        }
    } else {
        entry.badge?.let { BadgePill(text = badgeText(it), modifier = Modifier.clearAndSetSemantics {}) }
    }
}

/** "3 episodes missing" and the button asking for all of them, or for the season when episodes are not known. */
@Composable
internal fun MissingHeaderBar(
    header: MissingHeader,
    onRequestAll: () -> Unit,
    onRequestSeason: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(Dimens.PanelRadius)
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = DetailEdgePadding)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surface, shape)
                .padding(horizontal = Dimens.SpaceMedium, vertical = Dimens.SpaceSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
    ) {
        Text(
            text = pluralStringResource(R.plurals.detail_missing_header, header.count, header.count),
            style = CardTitleStyle,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(
            onClick = if (header.wholeSeason) onRequestSeason else onRequestAll,
            enabled = !header.inFlight,
        ) {
            Text(
                text =
                    if (header.wholeSeason) {
                        stringResource(R.string.detail_missing_request_season_episodes)
                    } else {
                        stringResource(R.string.detail_missing_request_all, header.count)
                    },
            )
        }
    }
}

@Composable
private fun GhostArt(
    aspectRatio: Float,
    width: Dp,
    badge: String?,
    progress: Float?,
) {
    val outline = MaterialTheme.colorScheme.outline
    val density = LocalDensity.current
    Box(
        modifier =
            Modifier
                .width(width)
                .aspectRatio(aspectRatio)
                .clip(RoundedCornerShape(Dimens.CardCornerRadius))
                .background(MaterialTheme.colorScheme.surface)
                .drawBehind {
                    val stroke = with(density) { DashStroke.toPx() }
                    drawRoundRect(
                        color = outline,
                        cornerRadius = CornerRadius(with(density) { Dimens.CardCornerRadius.toPx() }),
                        style =
                            Stroke(
                                width = stroke,
                                pathEffect =
                                    PathEffect.dashPathEffect(
                                        floatArrayOf(
                                            stroke * 3,
                                            stroke * 2,
                                        ),
                                    ),
                            ),
                    )
                },
    ) {
        badge?.let { BadgePill(text = it, modifier = Modifier.align(Alignment.TopStart).padding(Dimens.SpaceSmall)) }
        progress?.let { fraction ->
            Box(
                modifier =
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(Dimens.InsetProgressHeight)
                        .background(GlassDefaults.PanelHairline),
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fraction.coerceIn(0f, 1f))
                            .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

@Composable
private fun BadgePill(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = BadgeStyle,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier =
            modifier
                .clip(RoundedCornerShape(percent = 50))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = Dimens.SpaceSmall, vertical = 2.dp),
    )
}

/** The air date in the interface locale's short form. */
@Composable
private fun rememberShortDate(date: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date)
}

private const val GHOST_FILL_ALPHA = 0.5f
private val CardPadding = 12.dp
private val StackedArtWidth = 120.dp
private val StripArtWidth = 150.dp
private val StripCardWidth = 300.dp
private val DashStroke = 1.5.dp
private val CardTitleStyle = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.W500, lineHeight = 18.sp)
private val CardMetaStyle = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
private val BadgeStyle = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.W600)
