package dev.jellyboost.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jellyboost.core.common.model.DownloadState
import dev.jellyboost.core.common.prune.PruneRules
import dev.jellyboost.core.ui.R
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.GlassDefaults
import dev.jellyboost.core.ui.theme.JellyfinTheme
import dev.jellyboost.core.ui.theme.POSTER_ASPECT_RATIO
import kotlinx.coroutines.delay

/**
 * One card of the "Leaving soon" row.
 *
 * @property seasonNumber set for a season notice only; 0 reads "Specials".
 * @property year a movie's production year, when known.
 * @property online offline the buttons stay drawn but dimmed, say why as their state, and a tap only explains it.
 * @property busy a keep or keep-forever of this title is in flight: both buttons wait.
 */
@Immutable
data class LeavingCardModel(
    val noticeId: String,
    val itemId: String,
    val title: String,
    val isSeason: Boolean,
    val seasonNumber: Int?,
    val year: Int?,
    val imageUrl: String?,
    val pruneAtEpochMillis: Long,
    val showKeep: Boolean,
    val showKeepForever: Boolean,
    val keeping: Boolean = false,
    val keepingForever: Boolean = false,
    val busy: Boolean = keeping || keepingForever,
    val online: Boolean = true,
)

/**
 * One line of the detail page's leaving panel.
 *
 * @property seasonLabel the season's name on a series page; `null` on a movie, season or episode page, whose
 *   line names no title.
 * @property target what the buttons name to assistive technology ("Keep Season 2 forever"): the season, or the
 *   page's title.
 */
@Immutable
data class LeavingPanelLine(
    val noticeId: String,
    val seasonLabel: String?,
    val target: String,
    val pruneAtEpochMillis: Long,
    val showKeep: Boolean,
    val showKeepForever: Boolean,
    val keeping: Boolean = false,
    val keepingForever: Boolean = false,
    val busy: Boolean = keeping || keepingForever,
)

/** The wall clock, read again every minute while composed: countdowns cross midnight on screen. */
@Composable
fun rememberWallClockMillis(): State<Long> =
    produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            delay(CLOCK_TICK_MILLIS)
            value = System.currentTimeMillis()
        }
    }

private const val CLOCK_TICK_MILLIS = 60_000L

@Composable
fun leavingCountdownText(
    pruneAtEpochMillis: Long,
    nowEpochMillis: Long,
): String =
    when (val days = PruneRules.daysLeft(pruneAtEpochMillis, nowEpochMillis)) {
        0 -> stringResource(R.string.prune_leaves_today)
        1 -> stringResource(R.string.prune_leaves_tomorrow)
        else -> pluralStringResource(R.plurals.prune_leaves_in_days, days, days)
    }

/** "Season 2", or "Specials" for season 0; `null` when the server named no number. */
@Composable
fun seasonLabel(seasonNumber: Int?): String? =
    when (seasonNumber) {
        null -> null
        0 -> stringResource(R.string.prune_specials)
        else -> stringResource(R.string.prune_season, seasonNumber)
    }

/**
 * The card reads as one sentence — title, season or year, countdown — and opens the title; "Keep it" and the
 * ∞ button are their own stops. Every card draws a second line, empty when there is nothing to say, so the
 * buttons of a row line up.
 */
@Composable
fun LeavingCard(
    model: LeavingCardModel,
    nowEpochMillis: Long,
    onOpen: () -> Unit,
    onKeep: () -> Unit,
    onKeepForever: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = Dimens.PosterWidth,
) {
    val countdown = leavingCountdownText(model.pruneAtEpochMillis, nowEpochMillis)
    val secondLine = (if (model.isSeason) seasonLabel(model.seasonNumber) else model.year?.toString()).orEmpty()
    val sentence = describeParts(model.title, secondLine, countdown)
    Column(
        modifier = modifier.width(width),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {
                        contentDescription = sentence
                        role = Role.Button
                    }.clickable(role = Role.Button, onClick = onOpen),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box {
                MediaCardArtwork(
                    imageUrl = model.imageUrl,
                    contentDescription = null,
                    aspectRatio = POSTER_ASPECT_RATIO,
                    downloadState = DownloadState.NotDownloaded,
                    played = false,
                    progress = null,
                    placeholderIcon = Icons.Outlined.Movie,
                )
                LeavingCountdownPill(
                    text = countdown,
                    modifier = Modifier.align(Alignment.BottomStart).padding(Dimens.SpaceSmall),
                )
            }
            CardLines(title = model.title, secondLine = secondLine)
        }
        CardButtons(model = model, onKeep = onKeep, onKeepForever = onKeepForever)
    }
}

/**
 * The ∞ is measured first (the pill is weighted), so it keeps its 48dp at any text size and in any language; the
 * pill ellipsizes in what is left.
 */
@Composable
private fun CardButtons(
    model: LeavingCardModel,
    onKeep: () -> Unit,
    onKeepForever: () -> Unit,
) {
    if (!model.showKeep && !model.showKeepForever) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraSmall, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (model.showKeep) {
            KeepItButton(
                target = model.title,
                keeping = model.keeping,
                enabled = !model.busy,
                online = model.online,
                onClick = onKeep,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        if (model.showKeepForever) {
            KeepForeverIconButton(
                target = model.title,
                busy = model.keepingForever,
                enabled = !model.busy,
                online = model.online,
                onClick = onKeepForever,
            )
        }
    }
}

/** Silent: the card's sentence says both lines. The second is drawn even empty, so every card's buttons align. */
@Composable
private fun CardLines(
    title: String,
    secondLine: String,
) {
    Spacer(modifier = Modifier.height(CardTitleGap))
    Text(
        text = title,
        style = CardTitleStyle,
        color = MaterialTheme.colorScheme.onBackground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = Modifier.clearAndSetSemantics {},
    )
    Spacer(modifier = Modifier.height(CardSubtitleGap))
    Text(
        text = secondLine,
        style = CardSubtitleStyle,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = Modifier.clearAndSetSemantics {},
    )
}

/** Drawn over artwork: a dark pill whatever the scheme. Silent: the card's sentence carries the countdown. */
@Composable
fun LeavingCountdownPill(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = CountdownPillStyle,
        color = Color.White,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
            modifier
                .background(CountdownPillScrim, CircleShape)
                .padding(horizontal = Dimens.SpaceSmall, vertical = CountdownPillVerticalPadding)
                .clearAndSetSemantics {},
    )
}

/** Offline it stays tappable, dimmed: the tap says why nothing can happen. */
@Composable
fun KeepItButton(
    target: String,
    keeping: Boolean,
    online: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = !keeping,
) {
    val label = stringResource(R.string.prune_keep_named, target)
    GhostPillButton(
        text = stringResource(if (keeping) R.string.prune_keeping else R.string.prune_keep_it),
        onClick = onClick,
        modifier = modifier.alpha(if (online) 1f else OFFLINE_ALPHA).semantics { contentDescription = label },
        enabled = enabled,
        small = true,
        loading = keeping,
        stateDescription = if (online) null else stringResource(R.string.prune_offline_keep),
    )
}

/** The bare ∞ of a card or a panel line: keeps that one title forever. */
@Composable
fun KeepForeverIconButton(
    target: String,
    busy: Boolean,
    online: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = !busy,
) {
    val label = stringResource(R.string.prune_keep_forever_named, target)
    val state =
        when {
            busy -> stringResource(R.string.state_busy)
            !online -> stringResource(R.string.prune_offline_keep_forever)
            else -> null
        }
    Box(
        modifier =
            modifier
                .size(Dimens.MinTouchTarget)
                .clip(CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics {
                    contentDescription = label
                    if (state != null) stateDescription = state
                },
        contentAlignment = Alignment.Center,
    ) {
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(GlassIconSize), strokeWidth = SpinnerStroke)
        } else {
            Icon(
                imageVector = Icons.Filled.AllInclusive,
                contentDescription = null,
                tint = GlassIconTint,
                modifier = Modifier.size(KeepForeverGlyphSize).alpha(if (online) 1f else OFFLINE_ALPHA),
            )
        }
    }
}

/**
 * The detail page's ∞, beside the heart and Watched: lit like the heart when kept. A toggle to assistive
 * technology, with "Kept forever" or "Not kept forever" as its state.
 */
@Composable
fun KeepForeverToggle(
    target: String,
    kept: Boolean,
    busy: Boolean,
    online: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = Dimens.PillHeight,
) {
    val label = stringResource(R.string.prune_keep_forever_named, target)
    val current =
        stringResource(
            when {
                busy -> R.string.state_busy
                kept -> R.string.prune_kept_forever
                else -> R.string.prune_not_kept_forever
            },
        )
    val state = if (online) current else describeParts(current, stringResource(R.string.prune_offline_keep_forever))
    Box(modifier = modifier.size(Dimens.MinTouchTarget), contentAlignment = Alignment.Center) {
        Box(
            modifier =
                Modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(GlassDefaults.Fill, CircleShape)
                    .border(GlassDefaults.HairlineWidth, GlassDefaults.Hairline, CircleShape)
                    .toggleable(value = kept, enabled = !busy, role = Role.Switch, onValueChange = { onToggle() })
                    .semantics {
                        contentDescription = label
                        stateDescription = state
                        liveRegion = LiveRegionMode.Polite
                    },
            contentAlignment = Alignment.Center,
        ) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(GlassIconSize), strokeWidth = SpinnerStroke)
            } else {
                Icon(
                    imageVector = Icons.Filled.AllInclusive,
                    contentDescription = null,
                    tint = if (kept) MaterialTheme.colorScheme.primary else GlassIconTint,
                    modifier = Modifier.size(KeepForeverGlyphSize).alpha(if (online) 1f else OFFLINE_ALPHA),
                )
            }
        }
    }
}

/** For people who may not change it: "Kept forever", or "Kept forever with its series". */
@Composable
fun KeepForeverMark(
    inherited: Boolean,
    modifier: Modifier = Modifier,
) {
    val text = stringResource(if (inherited) R.string.prune_kept_forever_with_series else R.string.prune_kept_forever)
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraSmall),
    ) {
        Icon(
            imageVector = Icons.Filled.AllInclusive,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MarkGlyphSize),
        )
        Text(text = text, style = HelpStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The detail page's panel, right under its action row: one line per leaving notice, then the help text. Each
 * line is clock | name and countdown | Keep it | ∞, the text taking what the buttons leave and ellipsizing rather
 * than wrapping into them.
 */
@Composable
fun LeavingPanel(
    lines: List<LeavingPanelLine>,
    online: Boolean,
    nowEpochMillis: Long,
    onKeep: (noticeId: String) -> Unit,
    onKeepForever: (noticeId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (lines.isEmpty()) return
    val shape = RoundedCornerShape(Dimens.PanelRadius)
    val keepable = lines.any { it.showKeep || it.showKeepForever }
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .widthIn(max = PanelMaxWidth)
                .background(GlassDefaults.Fill, shape)
                .border(GlassDefaults.HairlineWidth, GlassDefaults.Hairline, shape)
                .padding(horizontal = Dimens.SpaceLarge, vertical = Dimens.SpaceMedium),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
    ) {
        lines.forEach { line ->
            LeavingPanelRow(
                line = line,
                online = online,
                nowEpochMillis = nowEpochMillis,
                onKeep = { onKeep(line.noticeId) },
                onKeepForever = { onKeepForever(line.noticeId) },
            )
        }
        Text(
            text = stringResource(if (keepable) R.string.prune_help_keepable else R.string.prune_help),
            style = HelpStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LeavingPanelRow(
    line: LeavingPanelLine,
    online: Boolean,
    nowEpochMillis: Long,
    onKeep: () -> Unit,
    onKeepForever: () -> Unit,
) {
    val countdown = leavingCountdownText(line.pruneAtEpochMillis, nowEpochMillis)
    val description = describeParts(line.seasonLabel, countdown)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
    ) {
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .clearAndSetSemantics {
                        contentDescription = description
                        liveRegion = LiveRegionMode.Polite
                    },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
        ) {
            Icon(
                imageVector = Icons.Outlined.Schedule,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(ClockGlyphSize),
            )
            PanelLineText(label = line.seasonLabel, countdown = countdown, modifier = Modifier.weight(1f))
        }
        if (line.showKeep) {
            KeepItButton(
                target = line.target,
                keeping = line.keeping,
                enabled = !line.busy,
                online = online,
                onClick = onKeep,
            )
        }
        if (line.showKeepForever) {
            KeepForeverIconButton(
                target = line.target,
                busy = line.keepingForever,
                enabled = !line.busy,
                online = online,
                onClick = onKeepForever,
            )
        }
    }
}

/** A season line: its name, the countdown under it, smaller; a movie line: the countdown alone. */
@Composable
private fun PanelLineText(
    label: String?,
    countdown: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = label ?: countdown,
            style = PanelTitleStyle,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = if (label == null) 2 else 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (label != null) {
            Text(
                text = countdown,
                style = HelpStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val OFFLINE_ALPHA = 0.45f

private val CountdownPillScrim = Color.Black.copy(alpha = 0.72f)

private val CountdownPillVerticalPadding = 3.dp

private val CountdownPillStyle = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.W600, lineHeight = 14.sp)

private val PanelTitleStyle = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.W600, lineHeight = 20.sp)

private val HelpStyle = TextStyle(fontSize = 12.sp, lineHeight = 17.sp)

private val KeepForeverGlyphSize = 22.dp

private val MarkGlyphSize = 16.dp

private val ClockGlyphSize = 18.dp

private val SpinnerStroke = 2.dp

private val PanelMaxWidth = 640.dp

private const val DAY_MILLIS = 86_400_000L

private val PreviewCard =
    LeavingCardModel(
        noticeId = "n1",
        itemId = "i1",
        title = "Paper Harbour",
        isSeason = false,
        seasonNumber = null,
        year = 2021,
        imageUrl = null,
        pruneAtEpochMillis = 0L,
        showKeep = true,
        showKeepForever = true,
    )

@Preview(name = "LeavingCard", showBackground = true, backgroundColor = 0xFF101010)
@Composable
private fun LeavingCardPreview() {
    JellyfinTheme {
        LeavingCard(model = PreviewCard, nowEpochMillis = 0L, onOpen = {}, onKeep = {}, onKeepForever = {})
    }
}

@Preview(name = "LeavingPanel", showBackground = true, backgroundColor = 0xFF101010, widthDp = 400)
@Composable
private fun LeavingPanelPreview() {
    JellyfinTheme {
        LeavingPanel(
            lines =
                listOf(
                    LeavingPanelLine("n1", "Season 2", "Season 2", DAY_MILLIS, showKeep = true, showKeepForever = true),
                    LeavingPanelLine(
                        noticeId = "n2",
                        seasonLabel = "Specials",
                        target = "Specials",
                        pruneAtEpochMillis = 6 * DAY_MILLIS,
                        showKeep = true,
                        showKeepForever = true,
                    ),
                ),
            online = true,
            nowEpochMillis = 0L,
            onKeep = {},
            onKeepForever = {},
        )
    }
}
