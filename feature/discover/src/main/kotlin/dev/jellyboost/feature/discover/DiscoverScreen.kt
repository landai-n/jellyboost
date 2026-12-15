package dev.jellyboost.feature.discover

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selectableGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import dev.jellyboost.core.common.discover.DiscoverItem
import dev.jellyboost.core.common.discover.DiscoverMediaType
import dev.jellyboost.core.common.discover.DiscoverRowKind
import dev.jellyboost.core.common.discover.DiscoverService
import dev.jellyboost.core.common.discover.DiscoverSort
import dev.jellyboost.core.ui.component.EmptyState
import dev.jellyboost.core.ui.component.GlassIconButton
import dev.jellyboost.core.ui.component.POSTER_CARD_CONTENT_TYPE
import dev.jellyboost.core.ui.component.PillChip
import dev.jellyboost.core.ui.theme.ChromeAwarePadding
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.JellyfinTypeExtras
import dev.jellyboost.core.ui.theme.LocalAppChromePadding

private const val TABLET_MIN_WIDTH_DP = 600
private val GridGap = 12.dp

@Composable
internal fun rememberCardWidth(): Dp =
    if (LocalConfiguration.current.screenWidthDp >=
        TABLET_MIN_WIDTH_DP
    ) {
        TabletCardWidth
    } else {
        PhoneCardWidth
    }

/**
 * The Discover destination. [onOpenItem] opens a library title's detail page (Play on Jellyfin): nothing plays from
 * Discover itself.
 */
@Composable
internal fun DiscoverScreen(
    viewModel: DiscoverViewModel,
    onOpenItem: (jellyfinId: String) -> Unit,
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.onResume()
        onPauseOrDispose { viewModel.onPause() }
    }
    val screen = ui
    if (screen == null) {
        EmptyState(
            message = stringResource(dev.jellyboost.core.ui.R.string.error_network),
            modifier = Modifier.fillMaxSize(),
        )
        return
    }
    BackHandler(enabled = screen.seeAll != null || screen.seeAllGone) { viewModel.closeSeeAll() }
    val actions = remember(viewModel, onOpenItem) { CardActions(onOpen = viewModel.sheet::open, onPlay = onOpenItem) }
    val screenActions =
        remember(viewModel) {
            ScreenActions(
                onType = viewModel::selectType,
                onService = viewModel::selectService,
                catalog = CatalogFilters(onSort = viewModel::selectSort, onGenre = viewModel::selectGenre),
                onSeeAll = viewModel::openSeeAll,
                onCloseSeeAll = viewModel::closeSeeAll,
                onRowShown = viewModel::onRowShown,
            )
        }
    val catalog = viewModel.catalogItems.collectAsLazyPagingItems()
    val seeAll = viewModel.seeAllItems.collectAsLazyPagingItems()
    DiscoverContent(
        ui = screen,
        catalog = catalog,
        seeAllItems = seeAll,
        cardActions = actions,
        actions = screenActions,
    )
    TitleSheetHost(controller = viewModel.sheet, onPlay = onOpenItem)
}

internal class CatalogFilters(
    val onSort: (DiscoverSort) -> Unit,
    val onGenre: (Int?) -> Unit,
)

internal class ScreenActions(
    val onType: (DiscoverMediaType) -> Unit,
    val onService: (Int?) -> Unit,
    val catalog: CatalogFilters,
    val onSeeAll: (String) -> Unit,
    val onCloseSeeAll: () -> Unit,
    val onRowShown: (String) -> Unit,
)

@Composable
internal fun DiscoverContent(
    ui: DiscoverScreenUi,
    catalog: LazyPagingItems<DiscoverItem>,
    seeAllItems: LazyPagingItems<DiscoverItem>,
    cardActions: CardActions,
    actions: ScreenActions,
    modifier: Modifier = Modifier,
) {
    val format = rememberDiscoverFormat()
    val cardWidth = rememberCardWidth()
    val chrome = LocalAppChromePadding.current
    val padding =
        remember(chrome) {
            ChromeAwarePadding(
                chrome = chrome,
                top = Dimens.SpaceLarge,
                bottom = Dimens.SpaceLarge,
                start = Dimens.ScreenPadding,
                end = Dimens.ScreenPadding,
                takeChromeTop = true,
                takeChromeBottom = true,
            )
        }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val columns = ((maxWidth - Dimens.ScreenPadding * 2 + GridGap) / (cardWidth + GridGap)).toInt().coerceAtLeast(2)
        val state = rememberLazyGridState()
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = state,
            contentPadding = padding,
            horizontalArrangement = Arrangement.spacedBy(GridGap),
            verticalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraLarge),
            modifier = Modifier.fillMaxSize(),
        ) {
            val seeAll = ui.seeAll
            when {
                seeAll != null -> {
                    full("see-all-header") {
                        SeeAllHeader(
                            title = format.rowTitle(seeAll.row),
                            note = seeAll.week?.let(format::weekOf),
                            onBack = actions.onCloseSeeAll,
                        )
                    }
                    pagedGrid(seeAllItems, format, cardActions)
                }
                ui.seeAllGone -> {
                    full("see-all-header") {
                        SeeAllHeader(
                            title = stringResource(R.string.discover_title),
                            note = null,
                            onBack = actions.onCloseSeeAll,
                        )
                    }
                    full("gone") { EmptyState(message = stringResource(R.string.discover_empty)) }
                }
                else -> {
                    full("header") { Header(type = ui.type, onType = actions.onType) }
                    full("chips") { ServiceChips(ui.services, ui.selectedService, actions.onService) }
                    ui.featured?.let { featured(it, format, cardActions, cardWidth, actions) }
                    ui.service?.let { service(it, format, cardActions, cardWidth, actions, catalog) }
                }
            }
        }
    }
}

private fun LazyGridScope.full(
    key: String,
    content: @Composable () -> Unit,
) = item(key = key, span = { GridItemSpan(maxLineSpan) }) {
    Box(modifier = Modifier.bleed(Dimens.ScreenPadding)) { content() }
}

/**
 * The grid pads its cells by [Dimens.ScreenPadding], so every poster cell is one width and its 2:3 box one height;
 * a full-width row takes that padding back, so it still scrolls edge to edge and draws its own.
 */
private fun Modifier.bleed(horizontal: Dp): Modifier =
    layout { measurable, constraints ->
        val extra = horizontal.roundToPx() * 2
        val width = constraints.maxWidth + extra
        val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
        layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
    }

private fun LazyGridScope.featured(
    featured: FeaturedUi,
    format: DiscoverFormat,
    cardActions: CardActions,
    cardWidth: Dp,
    actions: ScreenActions,
) {
    if (!featured.settled) {
        repeat(SKELETON_ROWS) { full("skeleton-$it") { SkeletonRow(cardWidth = cardWidth) } }
        return
    }
    if (featured.empty) {
        full("empty") { EmptyState(message = stringResource(R.string.discover_empty)) }
        return
    }
    if (featured.downloading.isNotEmpty()) {
        full("downloading") {
            DiscoverTitleRow(
                stringResource(R.string.discover_downloading_now),
                featured.downloading,
                format,
                cardActions,
                cardWidth,
            )
        }
    }
    if (featured.requested.isNotEmpty()) {
        full("requested") {
            DiscoverTitleRow(
                stringResource(R.string.discover_requested_row),
                featured.requested,
                format,
                cardActions,
                cardWidth,
            )
        }
    }
    if (featured.forYou.isNotEmpty()) {
        full("for-you") {
            DiscoverTitleRow(
                stringResource(R.string.discover_for_you),
                featured.forYou,
                format,
                cardActions,
                cardWidth,
            )
        }
    }
    feedRows(featured.rows, format, cardActions, cardWidth, actions)
}

private fun LazyGridScope.feedRows(
    rows: List<FeedRowUi>,
    format: DiscoverFormat,
    cardActions: CardActions,
    cardWidth: Dp,
    actions: ScreenActions,
) {
    rows.forEach { row ->
        if (row.hidden) return@forEach
        full("row-${row.row.id}") {
            val title = format.rowTitle(row.row)
            LaunchedEffect(row.row.id) { actions.onRowShown(row.row.id) }
            if (row.loading) {
                SkeletonRow(cardWidth = cardWidth, title = title)
            } else {
                DiscoverTitleRow(
                    title = title,
                    items = row.items,
                    format = format,
                    actions = cardActions,
                    cardWidth = cardWidth,
                    note = row.week?.takeIf { row.row.kind == DiscoverRowKind.TOP10 }?.let(format::weekOf),
                    onSeeAll = { actions.onSeeAll(row.row.id) },
                )
            }
        }
    }
}

@Suppress("LongParameterList")
private fun LazyGridScope.service(
    service: ServiceUi,
    format: DiscoverFormat,
    cardActions: CardActions,
    cardWidth: Dp,
    actions: ScreenActions,
    catalog: LazyPagingItems<DiscoverItem>,
) {
    feedRows(service.rows, format, cardActions, cardWidth, actions)
    full("catalogue-header") {
        CatalogueHeader(service = service, format = format, actions = actions)
    }
    pagedGrid(catalog, format, cardActions)
}

private fun LazyGridScope.pagedGrid(
    items: LazyPagingItems<DiscoverItem>,
    format: DiscoverFormat,
    cardActions: CardActions,
) {
    when (val refresh = items.loadState.refresh) {
        is LoadState.Loading ->
            if (items.itemCount ==
                0
            ) {
                full("grid-loading") { SkeletonRow(cardWidth = rememberCardWidth()) }
            }
        is LoadState.Error ->
            if (items.itemCount == 0) {
                full("grid-error") {
                    Text(
                        text = stringResource(R.string.discover_row_error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier =
                            Modifier.padding(horizontal = Dimens.ScreenPadding).semantics {
                                liveRegion =
                                    LiveRegionMode.Polite
                            },
                    )
                }
            }
        is LoadState.NotLoading ->
            if (items.itemCount == 0 && refresh.endOfPaginationReached) {
                full("grid-empty") { EmptyState(message = stringResource(R.string.discover_empty)) }
            }
    }
    items(
        count = items.itemCount,
        key = items.itemKey { it.key },
        contentType = { POSTER_CARD_CONTENT_TYPE },
    ) { index ->
        val item = items[index] ?: return@items
        DiscoverCard(
            item = item,
            subtitle = format.cardSubtitle(item),
            label = format.cardLabel(item),
            actions = cardActions,
            width = null,
        )
    }
}

private const val SKELETON_ROWS = 3

@Composable
private fun Header(
    type: DiscoverMediaType,
    onType: (DiscoverMediaType) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.ScreenPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
    ) {
        Text(
            text = stringResource(R.string.discover_title),
            style = JellyfinTypeExtras.ScreenTitle,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        val label = stringResource(R.string.discover_type_label)
        Row(
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
            modifier =
                Modifier.semantics {
                    selectableGroup()
                    contentDescription = label
                },
        ) {
            PillChip(
                text =
                    stringResource(
                        R.string.discover_movies,
                    ),
                selected = type == DiscoverMediaType.MOVIE,
                onClick = {
                    onType(DiscoverMediaType.MOVIE)
                },
            )
            PillChip(
                text =
                    stringResource(
                        R.string.discover_series,
                    ),
                selected = type == DiscoverMediaType.TV,
                onClick = {
                    onType(DiscoverMediaType.TV)
                },
            )
        }
    }
}

@Composable
private fun ServiceChips(
    services: List<DiscoverService>,
    selected: Int?,
    onService: (Int?) -> Unit,
) {
    if (services.isEmpty()) return
    val label = stringResource(R.string.discover_services_label)
    LazyRow(
        contentPadding = PaddingValues(horizontal = Dimens.ScreenPadding),
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
        modifier =
            Modifier.fillMaxWidth().semantics {
                selectableGroup()
                contentDescription = label
            },
    ) {
        item(key = "featured") {
            PillChip(
                text = stringResource(R.string.discover_featured),
                selected = selected == null,
                onClick = { onService(null) },
            )
        }
        items(services, key = { it.providerId }) { service ->
            PillChip(
                text = service.name,
                selected = selected == service.providerId,
                onClick = { onService(service.providerId) },
            )
        }
    }
}

@Composable
private fun CatalogueHeader(
    service: ServiceUi,
    format: DiscoverFormat,
    actions: ScreenActions,
) {
    androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall)) {
        DiscoverRowHeader(title = stringResource(R.string.discover_catalogue))
        val sortLabel = stringResource(R.string.discover_sort_label, format.sort(service.sort))
        LazyRow(
            contentPadding = PaddingValues(horizontal = Dimens.ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
            modifier =
                Modifier.fillMaxWidth().semantics {
                    selectableGroup()
                    contentDescription = sortLabel
                },
        ) {
            items(DiscoverSort.entries, key = { it.name }) { sort ->
                PillChip(
                    text = format.sort(sort),
                    selected = service.sort == sort,
                    onClick = { actions.catalog.onSort(sort) },
                )
            }
        }
        if (service.genres.isNotEmpty()) {
            val genresLabel = stringResource(R.string.discover_genres_label)
            LazyRow(
                contentPadding = PaddingValues(horizontal = Dimens.ScreenPadding),
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall),
                modifier =
                    Modifier.fillMaxWidth().semantics {
                        selectableGroup()
                        contentDescription = genresLabel
                    },
            ) {
                item(key = "all") {
                    PillChip(
                        text =
                            stringResource(
                                R.string.discover_all_genres,
                            ),
                        selected = service.activeGenre == null,
                        onClick = {
                            actions.catalog.onGenre(null)
                        },
                    )
                }
                items(service.genres, key = { it.id }) { genre ->
                    PillChip(
                        text = genre.name,
                        selected = service.activeGenre == genre.id,
                        onClick = { actions.catalog.onGenre(genre.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SeeAllHeader(
    title: String,
    note: String?,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.ScreenPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
    ) {
        GlassIconButton(
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = stringResource(R.string.discover_back),
            onClick = onBack,
        )
        androidx.compose.foundation.layout.Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = JellyfinTypeExtras.ScreenTitle,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.semantics { heading() },
            )
            note?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
