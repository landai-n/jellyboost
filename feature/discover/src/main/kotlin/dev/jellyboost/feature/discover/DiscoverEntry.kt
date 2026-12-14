package dev.jellyboost.feature.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import dev.jellyboost.core.common.Routes
import dev.jellyboost.core.common.discover.DiscoverService
import dev.jellyboost.core.ui.component.JellyfinAsyncImage
import dev.jellyboost.core.ui.discover.DiscoverSlots
import dev.jellyboost.core.ui.theme.Dimens

/** Registers [Routes.Discover]. [onOpenItem] opens a library title's detail page. */
fun NavGraphBuilder.discoverDestination(onOpenItem: (jellyfinId: String) -> Unit) {
    composable<Routes.Discover> {
        DiscoverScreen(viewModel = hiltViewModel(), onOpenItem = onOpenItem)
    }
}

/** Whether this session has Discover: a Jellyboost server, online, with the acquisition features. */
@Composable
fun rememberDiscoverAvailable(): Boolean {
    val viewModel: DiscoverAvailabilityViewModel = hiltViewModel()
    val meta by viewModel.meta.collectAsStateWithLifecycle()
    return meta != null
}

/**
 * The Discover parts other screens draw: the Home tiles and the Search rows. [onOpenDiscover] navigates to
 * [Routes.Discover] (a tile has already chosen its service); [onOpenItem] opens a library title's detail page.
 */
@Composable
fun rememberDiscoverSlots(
    onOpenDiscover: () -> Unit,
    onOpenItem: (jellyfinId: String) -> Unit,
): DiscoverSlots {
    val currentOpenDiscover by rememberUpdatedState(onOpenDiscover)
    val currentOpenItem by rememberUpdatedState(onOpenItem)
    return remember { OssDiscoverSlots({ currentOpenDiscover() }, { currentOpenItem(it) }) }
}

@Stable
private class OssDiscoverSlots(
    private val onOpenDiscover: () -> Unit,
    private val onOpenItem: (String) -> Unit,
) : DiscoverSlots {
    @Composable
    override fun HomeTiles(modifier: Modifier) {
        val viewModel: DiscoverAvailabilityViewModel = hiltViewModel()
        val meta by viewModel.meta.collectAsStateWithLifecycle()
        val services = meta?.services.orEmpty()
        if (services.isEmpty()) return
        val launch = viewModel.launch
        DiscoverHomeTiles(
            services = services,
            onOpenDiscover = onOpenDiscover,
            onOpenService = { id ->
                launch.openService(id)
                onOpenDiscover()
            },
            modifier = modifier,
        )
    }

    @Composable
    override fun SearchRows(
        query: String,
        modifier: Modifier,
    ) {
        val viewModel: SearchDiscoverViewModel = hiltViewModel()
        androidx.compose.runtime.LaunchedEffect(viewModel, query) { viewModel.onQuery(query) }
        LifecycleResumeEffect(viewModel) {
            viewModel.onResume()
            onPauseOrDispose { viewModel.onPause() }
        }
        val ui by viewModel.ui.collectAsStateWithLifecycle()
        val format = rememberDiscoverFormat()
        val cardWidth = rememberCardWidth()
        val actions = remember(viewModel) { CardActions(onOpen = viewModel.sheet::open, onPlay = onOpenItem) }
        Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraLarge)) {
            DiscoverTitleRow(
                stringResource(R.string.discover_not_in_library),
                ui.notInLibrary,
                format,
                actions,
                cardWidth,
            )
            DiscoverTitleRow(
                stringResource(R.string.discover_other_seasons),
                ui.otherSeasons,
                format,
                actions,
                cardWidth,
                hideAvailable = true,
            )
        }
    }

    @Composable
    override fun SearchSheet() {
        val viewModel: SearchDiscoverViewModel = hiltViewModel()
        TitleSheetHost(controller = viewModel.sheet, onPlay = onOpenItem)
    }
}

private val TileWidth = 200.dp
private val TilePlate = Brush.linearGradient(listOf(Color(0xFF262A33), Color(0xFF14161B)))

/** "Discover ›" and one 16:9 tile per service; a tile opens Discover on that service. */
@Composable
internal fun DiscoverHomeTiles(
    services: List<DiscoverService>,
    onOpenDiscover: () -> Unit,
    onOpenService: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSmall)) {
        DiscoverRowHeader(title = stringResource(R.string.discover_title), onSeeAll = onOpenDiscover)
        LazyRow(
            contentPadding = PaddingValues(horizontal = Dimens.ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMedium),
        ) {
            items(services, key = { it.providerId }) { service ->
                ServiceTile(service = service, onOpen = { onOpenService(service.providerId) })
            }
        }
    }
}

@Composable
private fun ServiceTile(
    service: DiscoverService,
    onOpen: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .width(TileWidth)
                .clip(RoundedCornerShape(Dimens.CardCornerRadius))
                .clickable(onClick = onOpen)
                .clearAndSetSemantics {
                    contentDescription = service.name
                    role = Role.Button
                },
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceExtraSmall),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(TILE_ASPECT)
                    .clip(RoundedCornerShape(Dimens.CardCornerRadius))
                    .background(TilePlate),
            contentAlignment = Alignment.Center,
        ) {
            val logo = service.logo
            if (logo != null) {
                JellyfinAsyncImage(
                    url = logo.url,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    placeholderIcon = null,
                    modifier = Modifier.fillMaxSize().padding(28.dp),
                )
            } else {
                Text(
                    text = service.name,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }
        }
        Text(
            text = service.name,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private const val TILE_ASPECT = 16f / 9f
