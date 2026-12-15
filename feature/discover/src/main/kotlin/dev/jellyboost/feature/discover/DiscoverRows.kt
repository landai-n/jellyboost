package dev.jellyboost.feature.discover

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.ConfigurationCompat
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.ui.component.POSTER_CARD_CONTENT_TYPE
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.JellyfinTypeExtras
import dev.jellyboost.core.ui.theme.POSTER_ASPECT_RATIO
import dev.jellyboost.core.ui.theme.pageInk
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The wording rules over this configuration's resources, locale and time zone. */
@Composable
internal fun rememberDiscoverFormat(): DiscoverFormat {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) {
        val locale = ConfigurationCompat.getLocales(configuration)[0] ?: Locale.getDefault()

        fun pattern(skeleton: String) =
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
        DiscoverFormat(
            strings = ResourceStrings(context.resources),
            locale = locale,
            dates =
                DiscoverDates(
                    zone = ZoneId.systemDefault(),
                    time = pattern(if (DateFormat.is24HourFormat(context)) "Hmm" else "hmm a"),
                    weekdayTime = pattern(if (DateFormat.is24HourFormat(context)) "EEEHmm" else "EEEhmm a"),
                    dayMonth = pattern("MMMMd"),
                ),
        )
    }
}

/** A row's heading, with its note ("Week of December 8") and See all. */
@Composable
internal fun DiscoverRowHeader(
    title: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    onSeeAll: (() -> Unit)? = null,
) {
    // MediaRow's layout: the heading group takes what is left, so See all ends at the row's padding.
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = Dimens.ScreenPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
        ) {
            Text(
                text = title,
                style = JellyfinTypeExtras.SectionTitle,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier.weight(1f, fill = false).semantics {
                        heading()
                        contentDescription = listOfNotNull(title, note).joinToString(", ")
                    },
            )
            if (note != null) {
                Text(
                    text = note,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }
        if (onSeeAll != null) {
            val described = stringResource(dev.jellyboost.core.ui.R.string.media_row_see_all_section, title)
            TextButton(
                onClick = onSeeAll,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.semantics { contentDescription = described },
            ) {
                Text(
                    stringResource(dev.jellyboost.core.ui.R.string.media_row_see_all),
                    style = JellyfinTypeExtras.SeeAll,
                )
            }
        }
    }
}

/** A row of posters; an empty one draws nothing. */
@Composable
internal fun DiscoverTitleRow(
    title: String,
    items: List<DiscoverItem>,
    format: DiscoverFormat,
    actions: CardActions,
    cardWidth: Dp,
    modifier: Modifier = Modifier,
    note: String? = null,
    hideAvailable: Boolean = false,
    onSeeAll: (() -> Unit)? = null,
) {
    if (items.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall)) {
        DiscoverRowHeader(title = title, note = note, onSeeAll = onSeeAll)
        LazyRow(
            contentPadding = PaddingValues(horizontal = Dimens.ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
        ) {
            items(items = items, key = { it.key }, contentType = { POSTER_CARD_CONTENT_TYPE }) { item ->
                DiscoverCard(
                    item = item,
                    subtitle = format.cardSubtitle(item),
                    label = format.cardLabel(item),
                    actions = actions,
                    width = cardWidth,
                    hideAvailable = hideAvailable,
                )
            }
        }
    }
}

private const val SKELETON_CARDS = 8

/**
 * A row still loading, as tall as a loaded one, so nothing moves when it comes: its title when known, then
 * placeholder posters. Spoken once, politely, as "Loading…".
 */
@Composable
internal fun SkeletonRow(
    cardWidth: Dp,
    modifier: Modifier = Modifier,
    title: String? = null,
) {
    val loading = stringResource(dev.jellyboost.core.ui.R.string.state_loading)
    Column(
        modifier =
            modifier.fillMaxWidth().semantics {
                contentDescription = listOfNotNull(title, loading).joinToString(", ")
                liveRegion = LiveRegionMode.Polite
            },
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
    ) {
        if (title != null) {
            Text(
                text = title,
                style = JellyfinTypeExtras.SectionTitle,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = Dimens.ScreenPadding).clearAndSetSemantics {},
            )
        } else {
            Box(
                modifier =
                    Modifier
                        .padding(horizontal = Dimens.ScreenPadding)
                        .width(140.dp)
                        .height(20.dp)
                        .background(skeletonInk, RoundedCornerShape(6.dp)),
            )
        }
        LazyRow(
            userScrollEnabled = false,
            contentPadding = PaddingValues(horizontal = Dimens.ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
        ) {
            items(SKELETON_CARDS) { SkeletonCard(cardWidth) }
        }
    }
}

@Composable
private fun SkeletonCard(cardWidth: Dp) {
    val ink = skeletonInk
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraSmall)) {
        Box(
            modifier =
                Modifier
                    .width(cardWidth)
                    .aspectRatio(POSTER_ASPECT_RATIO)
                    .background(ink, RoundedCornerShape(Dimens.CardCornerRadius)),
        )
        Box(
            modifier =
                Modifier
                    .width(
                        cardWidth * TITLE_FRACTION,
                    ).height(12.dp)
                    .background(ink, RoundedCornerShape(4.dp)),
        )
        Box(
            modifier =
                Modifier
                    .width(
                        cardWidth * FACT_FRACTION,
                    ).height(10.dp)
                    .background(ink, RoundedCornerShape(4.dp)),
        )
    }
}

private const val TITLE_FRACTION = 0.8f
private const val FACT_FRACTION = 0.5f

private val skeletonInk
    @Composable @ReadOnlyComposable
    get() = pageInk(darkAlpha = 0.08f)
