package dev.jellyboost.feature.discover

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.LibraryAddCheck
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.jellyboost.core.common.discover.DiscoverDownload
import dev.jellyboost.core.common.discover.DiscoverDownloadEntry
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverRefusal
import dev.jellyboost.core.common.discover.DiscoverRequestState
import dev.jellyboost.core.common.discover.DiscoverStatus
import dev.jellyboost.core.ui.component.ErrorBanner
import dev.jellyboost.core.ui.component.GhostPillButton
import dev.jellyboost.core.ui.component.GlassIconButton
import dev.jellyboost.core.ui.component.JellyboostSnackbarHost
import dev.jellyboost.core.ui.component.JellyfinAsyncImage
import dev.jellyboost.core.ui.component.PrimaryPillButton
import dev.jellyboost.core.ui.component.rememberOneShotSnackbar
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.pageInk
import timber.log.Timber

/** Above this width the sheet is a centred dialog over the page; below, a full-screen sheet. */
private val DialogMinWidth = 600.dp
private val DialogMaxWidth = 640.dp
private val DialogMargin = 24.dp
private val DialogShape = RoundedCornerShape(24.dp)
private val HeroHeight = 200.dp
private val SheetPosterWidth = 96.dp
private val SheetPosterHeight = 144.dp
private val PosterOverlap = 72.dp

/** What the sheet's buttons do. */
@Immutable
@Suppress("LongParameterList") // One lambda per button of the sheet; a bundle exists to be remembered once.
internal class SheetActions(
    val onClose: () -> Unit,
    val onToggleSeason: (Int) -> Unit,
    val onRequest: () -> Unit,
    val onToggleSearchSeason: (Int) -> Unit,
    val onSearchAgain: () -> Unit,
    val onPlay: (jellyfinId: String) -> Unit,
    val onTrailer: (youTubeId: String) -> Unit = {},
)

/** The controller's sheet, drawn while a title is open, with its own snackbar. */
@Composable
internal fun TitleSheetHost(
    controller: TitleSheetController,
    onPlay: (jellyfinId: String) -> Unit,
) {
    val ui by controller.ui.collectAsStateWithLifecycle()
    val sheet = ui ?: return
    val context = LocalContext.current
    val actions =
        remember(controller, onPlay, context) {
            SheetActions(
                onClose = controller::close,
                onToggleSeason = controller::toggleSeason,
                onRequest = controller::request,
                onToggleSearchSeason = controller::toggleSearchSeason,
                onSearchAgain = controller::searchAgain,
                onPlay = { id ->
                    controller.close()
                    onPlay(id)
                },
                onTrailer = { id -> openYouTube(context, id) },
            )
        }
    val message by controller.message.collectAsStateWithLifecycle()
    Dialog(
        onDismissRequest = actions.onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val snackbar = rememberOneShotSnackbar(message, onShown = controller::messageShown) { sheetMessageText(it) }
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            if (maxWidth >= DialogMinWidth) {
                SheetScrim(onClose = actions.onClose)
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(
                                WindowInsets.systemBars,
                            ).padding(DialogMargin),
                    contentAlignment = Alignment.Center,
                ) {
                    TitleSheetContent(
                        ui = sheet,
                        actions = actions,
                        edgeToEdge = false,
                        modifier = Modifier.widthIn(max = DialogMaxWidth).fillMaxWidth().clip(DialogShape),
                    )
                }
            } else {
                TitleSheetContent(ui = sheet, actions = actions, edgeToEdge = true, modifier = Modifier.fillMaxSize())
            }
            JellyboostSnackbarHost(hostState = snackbar, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }
}

/**
 * The dimmed page around the dialog: a tap closes it. Silent to TalkBack — the close button and Back say
 * and do the same, and a screen-sized unlabelled control would be the first stop in the dialog.
 */
@Composable
internal fun SheetScrim(onClose: () -> Unit) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = SCRIM_ALPHA))
                // Outside the click, so the click's own semantics are cleared with the rest.
                .clearAndSetSemantics {}
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClose,
                ),
    )
}

private const val SCRIM_ALPHA = 0.5f

@Composable
internal fun sheetMessageText(message: SheetMessage): String =
    when (message) {
        SheetMessage.RequestSent -> stringResource(R.string.discover_request_sent)
        is SheetMessage.RequestedSeasons ->
            pluralStringResource(R.plurals.discover_requested_seasons, message.count, message.count)
        SheetMessage.SearchingAgain -> stringResource(R.string.discover_searching_again)
        is SheetMessage.SearchingAgainSeasons ->
            pluralStringResource(R.plurals.discover_searching_again_seasons, message.count, message.count)
    }

/** The server's own sentence when it gave one; else what the refusal means, in this app's words. */
@Composable
@ReadOnlyComposable
internal fun sheetErrorText(error: SheetError): String =
    error.serverMessage
        ?: stringResource(
            when (error.reason) {
                DiscoverRefusal.NOT_ALLOWED -> R.string.discover_request_forbidden
                DiscoverRefusal.UNAVAILABLE -> R.string.discover_request_unavailable
                DiscoverRefusal.CONFLICT, DiscoverRefusal.FAILED -> R.string.discover_request_failed
            },
        )

/**
 * Everything about one title: what it is, whether Jellyfin has it, where it streams, and the one thing to do next —
 * play it from the library (its detail page; nothing plays from here), request it, or follow its request or download.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TitleSheetContent(
    ui: TitleSheetUi,
    actions: SheetActions,
    edgeToEdge: Boolean,
    modifier: Modifier = Modifier,
) {
    val format = rememberDiscoverFormat()
    val item = ui.item
    val background = MaterialTheme.colorScheme.background
    Column(
        modifier =
            modifier
                .background(background)
                .verticalScroll(rememberScrollState())
                .then(if (edgeToEdge) Modifier.navigationBarsPadding() else Modifier),
    ) {
        SheetHero(item = item, background = background, edgeToEdge = edgeToEdge, onClose = actions.onClose)
        SheetHeading(ui = ui, format = format)
        Column(
            modifier = Modifier.padding(horizontal = 20.dp).offset(y = -PosterOverlap + Dimens.SpaceLarge),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            StateLine(status = item.status, label = format.status(item.status), providers = ui.providers)
            val download = item.download
            when {
                download != null -> DownloadPanel(download, format)
                item.request != null -> RequestPanel(ui = ui, format = format, actions = actions)
            }
            if (ui.showChecklist) SeasonChecklist(ui = ui, format = format, onToggle = actions.onToggleSeason)
            ui.requestError?.let { ErrorBanner(message = sheetErrorText(it)) }
            if (ui.showRequest || ui.showPlay) SheetButtons(ui = ui, actions = actions)
            ui.trailerYouTubeId?.let { id -> TrailerButton(onClick = { actions.onTrailer(id) }) }
            if (ui.showNotAllowed) {
                Text(
                    text = stringResource(R.string.discover_not_allowed),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item.overview?.let {
                Text(
                    text = it,
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(Dimens.SpaceLarge))
        }
    }
}

@Composable
private fun SheetHero(
    item: DiscoverItem,
    background: Color,
    edgeToEdge: Boolean,
    onClose: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth().height(HeroHeight)) {
        JellyfinAsyncImage(
            url = item.backdrop?.url,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            placeholderIcon = null,
        )
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to background)),
        )
        GlassIconButton(
            icon = Icons.Filled.Close,
            contentDescription = stringResource(R.string.discover_close),
            onClick = onClose,
            overMedia = true,
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .then(if (edgeToEdge) Modifier.windowInsetsPadding(WindowInsets.statusBars) else Modifier)
                    .padding(12.dp),
        )
    }
}

@Composable
private fun SheetHeading(
    ui: TitleSheetUi,
    format: DiscoverFormat,
) {
    val item = ui.item
    Row(
        modifier = Modifier.padding(horizontal = 20.dp).offset(y = -PosterOverlap),
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceLarge),
        verticalAlignment = Alignment.Bottom,
    ) {
        JellyfinAsyncImage(
            url = item.poster?.url,
            contentDescription = null,
            modifier =
                Modifier
                    .width(
                        SheetPosterWidth,
                    ).height(SheetPosterHeight)
                    .clip(RoundedCornerShape(Dimens.CardCornerRadius)),
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraSmall),
            modifier = Modifier.padding(bottom = 4.dp),
        ) {
            Text(
                text = item.title,
                fontSize = 22.sp,
                lineHeight = 27.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = format.facts(item, ui.seasons.size, ui.runtime),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (ui.genres.isNotEmpty()) {
                Text(
                    text = ui.genres.joinToString(", "),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SeasonChecklist(
    ui: TitleSheetUi,
    format: DiscoverFormat,
    onToggle: (Int) -> Unit,
) {
    val item = ui.item
    Text(
        text =
            stringResource(R.string.discover_seasons_to_request).uppercase(LocalConfiguration.current.locales[0]),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.6.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { heading() },
    )
    Checklist(
        options =
            ui.seasons.map { season ->
                ChecklistOption(
                    value = season.seasonNumber,
                    label = format.seasonName(season),
                    hint = format.seasonHint(season, item.download?.entries.orEmpty()),
                    enabled = season.status.requestable,
                )
            },
        picked = ui.picked,
        onToggle = onToggle,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SheetButtons(
    ui: TitleSheetUi,
    actions: SheetActions,
) {
    val item = ui.item
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
    ) {
        if (ui.showRequest) {
            val text =
                when {
                    ui.requestPending -> stringResource(R.string.discover_requesting)
                    ui.isTv ->
                        pluralStringResource(
                            R.plurals.discover_request_seasons,
                            ui.requestCount,
                            ui.requestCount,
                        )
                    else -> stringResource(R.string.discover_request)
                }
            PrimaryPillButton(
                text = text,
                onClick = actions.onRequest,
                enabled = ui.requestEnabled,
                leadingIcon = Icons.Filled.Add,
                loading = ui.requestPending,
            )
        }
        item.jellyfinId?.let { id ->
            if (ui.showRequest) {
                GhostPillButton(
                    text = stringResource(R.string.discover_play),
                    onClick = { actions.onPlay(id) },
                    leadingIcon = Icons.Filled.PlayArrow,
                )
            } else {
                PrimaryPillButton(
                    text = stringResource(R.string.discover_play),
                    onClick = { actions.onPlay(id) },
                    leadingIcon = Icons.Filled.PlayArrow,
                )
            }
        }
    }
}

/** Opens the title's trailer outside the app: YouTube's app when installed, else the browser. */
@Composable
private fun TrailerButton(onClick: () -> Unit) {
    GhostPillButton(
        text = stringResource(R.string.discover_trailer),
        onClick = onClick,
        leadingIcon = Icons.Filled.PlayArrow,
        trailingIcon = Icons.AutoMirrored.Filled.OpenInNew,
        contentDescription = stringResource(R.string.discover_trailer_description),
    )
}

/** The watch page for [youTubeId], which the id was already checked to fit; no query but the video's. */
internal fun youTubeWatchUrl(youTubeId: String): String = "https://www.youtube.com/watch?v=$youTubeId"

private fun openYouTube(
    context: Context,
    youTubeId: String,
) {
    val intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(youTubeWatchUrl(youTubeId))).addCategory(Intent.CATEGORY_BROWSABLE)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Timber.w("Nothing on this device opens a web page; the trailer stays unopened")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StateLine(
    status: DiscoverStatus,
    label: String,
    providers: List<String>,
) {
    val icon =
        when (status) {
            DiscoverStatus.AVAILABLE, DiscoverStatus.PARTIAL -> Icons.Filled.LibraryAddCheck
            DiscoverStatus.REQUESTED -> Icons.Filled.Schedule
            DiscoverStatus.MISSING -> Icons.Outlined.RemoveCircleOutline
        }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
        itemVerticalAlignment = Alignment.CenterVertically,
        // The state changes as the live status comes in: said when it does.
        modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        providers.forEach { name ->
            Row(
                modifier =
                    Modifier
                        .heightIn(min = 26.dp)
                        .border(1.dp, lineInk, CircleShape)
                        .padding(start = 4.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(
                                18.dp,
                            ).background(
                                DiscoverInk.LogoTile,
                                RoundedCornerShape(5.dp),
                            ).border(1.dp, DiscoverInk.LogoEdge, RoundedCornerShape(5.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = name.take(1), fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                }
                Text(
                    text = name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
    }
}

private val lineInk
    @Composable @ReadOnlyComposable
    get() = pageInk(darkAlpha = 0.18f)

@Composable
private fun InfoBox(content: @Composable () -> Unit) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(Dimens.CardCornerRadius))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
    ) { content() }
}

@Composable
private fun Hint(text: String) {
    Text(text = text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A download to the Jellyfin server, not to this device: status and percent, the bar, sizes and time left. */
@Composable
internal fun DownloadPanel(
    download: DiscoverDownload,
    format: DiscoverFormat,
) {
    val summary = download.summary
    InfoBox {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        ) {
            Icon(
                if (summary.stalled) Icons.Filled.Warning else Icons.Filled.CloudDownload,
                contentDescription = null,
                tint = if (summary.stalled) DiscoverInk.Stalled else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = format.downloadHead(summary),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        DownloadBar(summary)
        format.downloadDetails(summary).takeIf { it.isNotEmpty() }?.let { Hint(it) }
        if (download.entries.size <= 1) {
            download.entries
                .firstOrNull()
                ?.title
                ?.let { Hint(it) }
        } else {
            download.entries.forEach { entry ->
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(
                            Dimens.SpaceExtraSmall,
                        ),
                    modifier =
                        Modifier.semantics(mergeDescendants = true) {
                        },
                ) {
                    Text(
                        text = format.downloadEntryName(entry),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    DownloadBar(entry)
                    Hint(
                        listOf(
                            format.downloadHead(entry),
                            format.downloadDetails(entry),
                        ).filter { it.isNotEmpty() }.joinToString(" · "),
                    )
                }
            }
        }
    }
}

/** A determinate bar: the platform's progress semantics say its percent. */
@Composable
private fun DownloadBar(entry: DiscoverDownloadEntry) {
    val color =
        when {
            entry.stalled -> DiscoverInk.Stalled
            entry.waiting -> DiscoverInk.RingWaiting
            else -> DiscoverInk.Accent
        }
    LinearProgressIndicator(
        progress = { entry.progress },
        color = color,
        trackColor = Color.White.copy(alpha = 0.14f),
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
        modifier = Modifier.fillMaxWidth().height(4.dp),
    )
}

/** Where a request stands, for a title asked for but not downloading yet; Search again while it is not found. */
@Composable
private fun RequestPanel(
    ui: TitleSheetUi,
    format: DiscoverFormat,
    actions: SheetActions,
) {
    val request = ui.item.request ?: return
    val icon =
        when (request.state) {
            DiscoverRequestState.UNRELEASED -> Icons.Filled.Event
            DiscoverRequestState.SEARCHING -> Icons.Filled.Search
            DiscoverRequestState.NOT_FOUND -> Icons.Outlined.Info
        }
    InfoBox {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = format.request(request),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        format.requestedBy(request)?.let { Hint(it) }
        format.requestHint(request.state)?.let { Hint(it) }
        if (ui.canSearchAgain && ui.searchManySeasons) {
            Checklist(
                options =
                    request.seasons.map {
                        ChecklistOption(
                            it,
                            format.seasons(listOf(it)),
                            hint = null,
                            enabled = true,
                        )
                    },
                picked = ui.searchPicked,
                onToggle = actions.onToggleSearchSeason,
            )
        }
        ui.searchError?.let { ErrorBanner(message = sheetErrorText(it)) }
        if (ui.canSearchAgain) {
            GhostPillButton(
                text = stringResource(R.string.discover_search_again),
                onClick = actions.onSearchAgain,
                enabled = ui.searchEnabled,
                small = true,
                leadingIcon = Icons.Filled.Search,
                loading = ui.searchPending,
            )
        }
    }
}

@Immutable
internal data class ChecklistOption(
    val value: Int,
    val label: String,
    val hint: String?,
    val enabled: Boolean,
)

/** One row per choice in one bordered list; a row that cannot be ticked is dimmed and says so to TalkBack. */
@Composable
internal fun Checklist(
    options: List<ChecklistOption>,
    picked: Set<Int>,
    onToggle: (Int) -> Unit,
) {
    val shape = RoundedCornerShape(Dimens.CardCornerRadius)
    Column(modifier = Modifier.fillMaxWidth().border(1.dp, lineInk, shape).clip(shape)) {
        options.forEach { option ->
            val checked = option.value in picked
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = Dimens.MinTouchTarget)
                        .toggleable(
                            value = checked,
                            enabled = option.enabled,
                            role = Role.Checkbox,
                        ) { onToggle(option.value) }
                        .alpha(if (option.enabled) 1f else DISABLED_ROW_ALPHA)
                        .padding(horizontal = 14.dp, vertical = Dimens.SpaceSmall),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(20.dp)
                            .then(
                                if (checked) {
                                    Modifier.background(DiscoverInk.Accent, RoundedCornerShape(6.dp))
                                } else {
                                    Modifier.border(2.dp, lineInk, RoundedCornerShape(6.dp))
                                },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (checked) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = null,
                            tint = DiscoverInk.Dark,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Text(
                    text = option.label,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                option.hint?.takeIf { it.isNotEmpty() }?.let {
                    Text(text = it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private const val DISABLED_ROW_ALPHA = 0.45f
