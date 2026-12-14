package dev.jellyboost.feature.discover

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.ui.component.JellyfinAsyncImage
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.POSTER_ASPECT_RATIO

/** The card sizes of the canvas: 112 × 168 on a phone, 150 × 225 on a tablet. */
internal val PhoneCardWidth: Dp = 112.dp
internal val TabletCardWidth: Dp = 150.dp

/** Artwork colours keep the dark-theme values in both themes, as the web's badges do. */
internal object DiscoverInk {
    val Accent = Color(0xFF00A4DC)
    val Stalled = Color(0xFFCF6679)
    val Scrim = Color.Black.copy(alpha = 0.6f)
    val Dark = Color(0xFF101010)
    val RingTrack = Color.White.copy(alpha = 0.22f)
    val RingWaiting = Color.White.copy(alpha = 0.7f)
    val LogoTile = Color(0xFF141414)
    val LogoEdge = Color.White.copy(alpha = 0.12f)
}

/** What a card does: open the sheet, or (long press, or TalkBack's actions) play from the library. */
internal class CardActions(
    val onOpen: (DiscoverItem) -> Unit,
    val onPlay: (jellyfinId: String) -> Unit,
)

/**
 * A Discover poster: the artwork (the library's when the title is there), the Top 10 rank, one corner badge, the
 * title and one fact. A tap opens the title sheet; a long press offers Play on Jellyfin (titles in the library) and
 * Details. [width] `null` fills a grid cell. Spoken as one sentence, [label] ([DiscoverFormat.cardLabel]: rank,
 * title, subtitle, status), with the same two choices as custom actions.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DiscoverCard(
    item: DiscoverItem,
    subtitle: String,
    label: String,
    actions: CardActions,
    width: Dp?,
    modifier: Modifier = Modifier,
    hideAvailable: Boolean = false,
) {
    var menu by rememberSaveable(item.key) { mutableStateOf(false) }
    val badge = remember(item, hideAvailable) { resolveBadge(item, hideAvailable) }
    Column(
        modifier =
            modifier
                .then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth())
                .clip(RoundedCornerShape(Dimens.CardCornerRadius))
                .combinedClickable(onClick = { actions.onOpen(item) }, onLongClick = { menu = true })
                .cardSemantics(
                    label = label,
                    item = item,
                    actions = actions,
                    playLabel = stringResource(R.string.discover_play),
                    detailsLabel = stringResource(R.string.discover_details),
                    menuLabel = stringResource(R.string.discover_more_options),
                    onMenu = { menu = true },
                ),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraSmall),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(POSTER_ASPECT_RATIO)
                    .clip(RoundedCornerShape(Dimens.CardCornerRadius)),
        ) {
            JellyfinAsyncImage(url = item.poster?.url, contentDescription = null, modifier = Modifier.fillMaxSize())
            if (item.poster == null) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(Dimens.SpaceSmall),
                )
            }
            item.rank?.let { RankBadge(it, Modifier.align(Alignment.TopStart).padding(Dimens.SpaceSmall)) }
            badge?.let { StatusBadge(it, Modifier.align(Alignment.TopEnd).padding(6.dp)) }
            CardMenu(expanded = menu, item = item, actions = actions, onDismiss = { menu = false })
        }
        CardLines(title = item.title, subtitle = subtitle)
    }
}

/** One stop, one sentence; Play on Jellyfin (library titles) and Details as TalkBack actions. */
@Suppress("LongParameterList")
private fun Modifier.cardSemantics(
    label: String,
    item: DiscoverItem,
    actions: CardActions,
    playLabel: String,
    detailsLabel: String,
    menuLabel: String,
    onMenu: () -> Unit,
): Modifier {
    val jellyfinId = item.jellyfinId
    return clearAndSetSemantics {
        contentDescription = label
        role = Role.Button
        // The long press opens the menu; its two choices are also the custom actions below.
        onLongClick(label = menuLabel) {
            onMenu()
            true
        }
        customActions =
            listOfNotNull(
                jellyfinId?.let {
                    CustomAccessibilityAction(playLabel) {
                        actions.onPlay(it)
                        true
                    }
                },
                CustomAccessibilityAction(detailsLabel) {
                    actions.onOpen(item)
                    true
                },
            )
    }
}

@Composable
private fun CardMenu(
    expanded: Boolean,
    item: DiscoverItem,
    actions: CardActions,
    onDismiss: () -> Unit,
) {
    val jellyfinId = item.jellyfinId
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (jellyfinId != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.discover_play)) },
                leadingIcon = { Icon(Icons.Outlined.PlayArrow, contentDescription = null) },
                onClick = {
                    onDismiss()
                    actions.onPlay(jellyfinId)
                },
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.discover_details)) },
            leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
            onClick = {
                onDismiss()
                actions.onOpen(item)
            },
        )
    }
}

@Composable
private fun CardLines(
    title: String,
    subtitle: String,
) {
    Text(
        text = title,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onBackground,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Text(
        text = subtitle,
        fontSize = 11.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun RankBadge(
    rank: Int,
    modifier: Modifier = Modifier,
) {
    Text(
        text = "#$rank",
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        modifier =
            modifier
                .background(DiscoverInk.Dark.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

private val BadgeSize = 22.dp
private val BadgeGlyph = 14.dp

/** One badge per card, told apart by its glyph and colour; the card's sentence already says the state in words. */
@Composable
internal fun StatusBadge(
    badge: Badge,
    modifier: Modifier = Modifier,
) {
    val (fill, glyphTint) =
        when (badge.kind) {
            BadgeKind.AVAILABLE -> DiscoverInk.Accent to DiscoverInk.Dark
            BadgeKind.PARTIAL -> DiscoverInk.Scrim to DiscoverInk.Accent
            BadgeKind.REQUESTED -> DiscoverInk.Scrim to Color.White
            BadgeKind.DOWNLOADING -> DiscoverInk.Scrim to Color.White
            BadgeKind.STALLED -> DiscoverInk.Stalled to DiscoverInk.Dark
        }
    Box(
        modifier = modifier.size(BadgeSize).background(fill, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        when (badge.kind) {
            BadgeKind.AVAILABLE, BadgeKind.PARTIAL ->
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = glyphTint,
                    modifier = Modifier.size(BadgeGlyph),
                )
            BadgeKind.REQUESTED ->
                Icon(
                    Icons.Filled.Schedule,
                    contentDescription = null,
                    tint = glyphTint,
                    modifier = Modifier.size(BadgeGlyph),
                )
            BadgeKind.STALLED ->
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = glyphTint,
                    modifier = Modifier.size(BadgeGlyph),
                )
            BadgeKind.DOWNLOADING -> ProgressRing(progress = badge.progress ?: 0f, waiting = badge.waiting)
        }
    }
}

@Composable
private fun ProgressRing(
    progress: Float,
    waiting: Boolean,
) {
    val arc = if (waiting) DiscoverInk.RingWaiting else DiscoverInk.Accent
    Canvas(modifier = Modifier.size(BadgeGlyph)) {
        val stroke = 2.5.dp.toPx()
        val inset = stroke / 2
        val arcSize = Size(size.width - stroke, size.height - stroke)
        drawArc(DiscoverInk.RingTrack, 0f, FULL_TURN, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
        drawArc(
            arc,
            START_AT_TOP,
            FULL_TURN * progress.coerceIn(0f, 1f),
            false,
            Offset(inset, inset),
            arcSize,
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
}

private const val FULL_TURN = 360f
private const val START_AT_TOP = -90f
