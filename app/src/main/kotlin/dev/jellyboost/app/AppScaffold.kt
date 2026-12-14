package dev.jellyboost.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navOptions
import androidx.navigation.toRoute
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.jellyboost.core.common.Routes
import dev.jellyboost.core.common.music.MusicMessage
import dev.jellyboost.core.common.music.MusicPlaybackState
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.ui.component.JellyboostSnackbarHost
import dev.jellyboost.core.ui.component.LocalNetworkAvailable
import dev.jellyboost.core.ui.discover.LocalDiscoverSlots
import dev.jellyboost.core.ui.theme.ChromeBackdrop
import dev.jellyboost.core.ui.theme.Dimens
import dev.jellyboost.core.ui.theme.JellyfinGradients
import dev.jellyboost.core.ui.theme.LocalAppChromePadding
import dev.jellyboost.core.ui.theme.LocalChromeBackdrop
import dev.jellyboost.core.ui.theme.LocalHazeState
import dev.jellyboost.player.cast.CastExitReason
import dev.jellyboost.player.cast.CastNotice
import dev.jellyboost.player.cast.CastingItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import dev.jellyboost.feature.detail.R as DetailR
import dev.jellyboost.player.R as PlayerR

/**
 * The app's outer frame: the [JellyfinNavHost] with the app's floating chrome drawn *over* it.
 *
 * The frame reserves no space for anything — every bar is a *sibling* of the nav host — so a
 * top-level screen must consume [LocalAppChromePadding] in the `contentPadding` of whatever it
 * scrolls, or its content comes to rest under the glass. [MiniPlayer] follows the queue rather than
 * the destination ([showsMiniPlayer]), so that padding's *bottom* is non-zero on pushed screens too.
 *
 * The bars are animated rather than switched because `isTopLevel` flips the instant `navigate()` is
 * called, a whole [NAV_TRANSITION_MILLIS] before the page cross-fade ends; the chrome is fed the last
 * *top-level* destination so the selected-tab pill does not blink off halfway through the fade.
 *
 * **This frame is the app's ground.** Nothing else paints `colorScheme.background`: screens draw
 * their own cards and chrome onto whatever is behind them, and until this fill existed that was the
 * window background, which `themes.xml` locks dark because it is painted before Compose or DataStore
 * exist. A light scheme therefore drew light-page ink onto a near-black window. The fill sits below
 * the `hazeSource` node exactly as the window did, so glass still samples page content and composites
 * it over `GlassDefaults.style`'s `backgroundColor` — the same role — when the page is empty there.
 * The player is the one screen that must not take it, and does not: `PlayerScreen` fills itself with
 * literal black for its letterbox.
 *
 * The chrome is a sibling of the nav host and cannot see what the page under it draws, so
 * [ChromeBackdrop] is published downward and written by the one screen that puts artwork under the
 * bars. It decides the band's ink and the cluster's glass — not the theme, which cannot answer a
 * question whose answer changes as a hero scrolls away.
 *
 * The nav host is the app's only `hazeSource` — every glass surface samples it through
 * [LocalHazeState]. The source is detached on the player: video is a `SurfaceView` composited by the
 * system, so its pixels never land in the recorded layer and a blur there would sample black.
 *
 * Overlapping siblings with no declared reading order are sorted geometrically, which interleaves the
 * chrome with the page, so each piece is its own traversal group with an index: top chrome
 * ([CHROME_TOP_INDEX]) → page ([PAGE_INDEX]) → bottom pill ([CHROME_BOTTOM_INDEX]). The scrim (no
 * semantics) and the snackbar (announced, not traversed to) are deliberately left out.
 */
@Suppress(
    // Every block binds one chrome slot to one inset rule; extracting a slot moves its rule away from the five it
    // trades with.
    "LongMethod",
)
@Composable
internal fun AppScaffold(
    startsSignedIn: Boolean,
    sessionState: SessionState,
    castingPlayerRequested: Boolean = false,
    onCastingPlayerRequestHandled: () -> Unit = {},
) {
    val navController: NavHostController = rememberNavController()
    val currentDestination = navController.currentBackStackEntryAsState().value?.destination
    val isTopLevel = currentDestination.isTopLevel()
    val discoverShown = FlavorDiscover.rememberTabShown(currentDestination)
    val tabs = remember(discoverShown) { visibleTabs(discoverShown) }
    val onPlayer = currentDestination?.hasRoute<Routes.Player>() == true
    val onNowPlaying = currentDestination?.hasRoute<Routes.NowPlaying>() == true

    // Written during composition, which is safe only because it is idempotent (the same value for the
    // same destination) and read below, after this line has run.
    var barDestination by remember { mutableStateOf<NavDestination?>(null) }
    if (isTopLevel) barDestination = currentDestination

    val connectionViewModel: ConnectionViewModel = hiltViewModel()
    val connectionState by connectionViewModel.connectionState.collectAsStateWithLifecycle()
    val incompatibleServer by connectionViewModel.incompatibleServer.collectAsStateWithLifecycle()

    val syncPlayBadgeViewModel: SyncPlayBadgeViewModel = hiltViewModel()
    val activeSyncPlayGroup by syncPlayBadgeViewModel.activeGroup.collectAsStateWithLifecycle()

    // No NavBackStackEntry owns this destination-independent chrome, so this and the `hiltViewModel()`
    // calls in `MusicMessageEffect` and `JellyfinNavHost` all resolve the same Activity-scoped instance.
    val musicViewModel: MusicPlaybackViewModel = hiltViewModel()
    val musicState by musicViewModel.state.collectAsStateWithLifecycle()

    // The same Activity-scoped resolution as the music one above: the receiver's session belongs to no
    // destination either.
    val castingViewModel: CastingBarViewModel = hiltViewModel()
    val casting by castingViewModel.state.collectAsStateWithLifecycle()
    // Kept at this level, not inside the bar's `AnimatedVisibility`: the state turns `null` the moment
    // the bar should go, and the exit animation still has to draw what it was showing.
    var lastCasting by remember { mutableStateOf<CastingItem?>(null) }
    casting?.let { lastCasting = it }
    val showCastingBar = showsCastingBar(casting, onPlayer, onNowPlaying)

    // Not gated on `isTopLevel`: playback starts on album/artist/playlist screens, all of them pushed.
    val showMiniPlayer = showsMiniPlayer(musicState, onPlayer, onNowPlaying, castingBarShown = showCastingBar)

    CastNotificationEffect(
        requested = castingPlayerRequested,
        navController = navController,
        signedIn = sessionState is SessionState.LoggedIn,
        currentCasting = castingViewModel::current,
        onHandled = onCastingPlayerRequestHandled,
    )

    val snackbarHostState = remember { SnackbarHostState() }
    val showConnectionStatus =
        rememberConnectionStatusExplainer(
            status = connectionState.toStatusCopy(incompatibleServer),
            snackbarHostState = snackbarHostState,
            onRetry = connectionViewModel::refresh,
            onLeaveOfflineMode = { connectionViewModel.setForceOffline(false) },
        )

    MusicMessageEffect(snackbarHostState = snackbarHostState)
    GroupPlayMessageEffect(snackbarHostState = snackbarHostState)
    AccountSwitchNoticeEffect(snackbarHostState = snackbarHostState)
    CastNoticeEffect(notices = castingViewModel.notices, snackbarHostState = snackbarHostState)
    CastingStoppedEffect(
        casting = casting,
        onPlayer = onPlayer,
        lastExitReason = castingViewModel::lastExitReason,
        snackbarHostState = snackbarHostState,
    )

    // The network may well have changed while nothing was listening.
    LifecycleResumeEffect(Unit) {
        connectionViewModel.refresh()
        onPauseOrDispose { }
    }

    val hazeState = remember { HazeState() }
    val chromeBackdrop = remember { ChromeBackdrop() }

    val chrome =
        AppChromeState(
            connectionState = connectionState,
            hasActiveSyncPlayGroup = activeSyncPlayGroup != null,
            incompatibleServer = incompatibleServer,
        )
    val chromeActions =
        remember(navController, connectionViewModel, showConnectionStatus) {
            AppChromeActions(
                onConnectionStatusClick = showConnectionStatus,
                onOpenSyncPlayGroups = { navController.navigate(Routes.SyncPlay) },
                onNavigateToSettings = { navController.navigate(Routes.Settings) },
                onSetForceOffline = connectionViewModel::setForceOffline,
            )
        }

    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxSize()
                // Deliberately only the fill, not a `Surface`: a Surface would also provide
                // `LocalContentColor`, moving what an unstyled `Text` draws from black to
                // `onBackground` in both schemes — a separate change, and not one to make blind.
                .background(MaterialTheme.colorScheme.background),
    ) {
        val bottomNav = useBottomNav(maxWidth)
        val chromePadding =
            chromePadding(
                isTopLevel = isTopLevel,
                bottomNav = bottomNav,
                // One slot, whichever bar holds it: the clearance is the same.
                showMiniPlayer = showMiniPlayer || showCastingBar,
            )

        val discoverSlots =
            FlavorDiscover.rememberSlots(
                onOpenDiscover = { navController.navigateToTab(Routes.Discover) },
                onOpenItem = { id -> navController.navigate(Routes.ItemDetail(id)) },
            )
        CompositionLocalProvider(
            LocalHazeState provides hazeState,
            LocalAppChromePadding provides chromePadding,
            LocalChromeBackdrop provides chromeBackdrop,
            LocalNetworkAvailable provides connectionState.isOnline,
            LocalDiscoverSlots provides discoverSlots,
        ) {
            JellyfinNavHost(
                startsSignedIn = startsSignedIn,
                sessionState = sessionState,
                navController = navController,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .pageTraversal()
                        .then(if (onPlayer) Modifier else Modifier.hazeSource(hazeState)),
            )

            AnimatedVisibility(
                visible = isTopLevel,
                enter = fadeIn(tween(NAV_TRANSITION_MILLIS)),
                exit = fadeOut(tween(NAV_TRANSITION_MILLIS / CHROME_EXIT_DIVISOR)),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                TopChromeScrim(
                    height = topChromeInset + if (bottomNav) ActionClusterHeight else TopNavHeight,
                    overMedia = chromeBackdrop.overMedia,
                )
            }

            AnimatedVisibility(
                visible = isTopLevel && !bottomNav,
                enter = slideInVertically { -it } + fadeIn(tween(NAV_TRANSITION_MILLIS)),
                exit = slideOutVertically { -it } + fadeOut(tween(NAV_TRANSITION_MILLIS / CHROME_EXIT_DIVISOR)),
                modifier = Modifier.align(Alignment.TopCenter).topChromeTraversal(),
            ) {
                GlassTopNav(
                    currentDestination = barDestination,
                    tabs = tabs,
                    chrome = chrome,
                    actions = chromeActions,
                    onSelectTab = navController::navigateToTab,
                )
            }

            AnimatedVisibility(
                visible = isTopLevel && bottomNav,
                enter = fadeIn(tween(NAV_TRANSITION_MILLIS)),
                exit = fadeOut(tween(NAV_TRANSITION_MILLIS / CHROME_EXIT_DIVISOR)),
                modifier = Modifier.align(Alignment.TopEnd).topChromeTraversal(),
            ) {
                AppActionCluster(
                    chrome = chrome,
                    actions = chromeActions,
                    ground = chromeGroundProgress(chromeBackdrop.overMedia),
                )
            }

            AnimatedVisibility(
                visible = isTopLevel && bottomNav,
                enter = slideInVertically { it } + fadeIn(tween(NAV_TRANSITION_MILLIS)),
                exit = slideOutVertically { it } + fadeOut(tween(NAV_TRANSITION_MILLIS / CHROME_EXIT_DIVISOR)),
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = BottomNavMargin)
                        .bottomChromeTraversal(),
            ) {
                GlassBottomNav(
                    currentDestination = barDestination,
                    tabs = tabs,
                    onSelectTab = navController::navigateToTab,
                )
            }

            AnimatedVisibility(
                visible = showMiniPlayer,
                enter = slideInVertically { it } + fadeIn(tween(NAV_TRANSITION_MILLIS)),
                exit = slideOutVertically { it } + fadeOut(tween(NAV_TRANSITION_MILLIS / CHROME_EXIT_DIVISOR)),
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = Dimens.ScreenPadding)
                        .padding(bottom = miniPlayerBottomOffset(isTopLevel = isTopLevel, bottomNav = bottomNav)),
            ) {
                (musicState as? MusicPlaybackState.Active)?.let { active ->
                    DismissableMiniPlayer(
                        state = active,
                        onTogglePlayPause = musicViewModel::togglePlayPause,
                        onPrevious = musicViewModel::previous,
                        onNext = musicViewModel::next,
                        onClick = { navController.navigate(Routes.NowPlaying) },
                        onDismiss = musicViewModel::stop,
                    )
                }
            }

            // `MiniPlayer`'s slot, entrance and exit, for the film on the television.
            AnimatedVisibility(
                visible = showCastingBar,
                enter = slideInVertically { it } + fadeIn(tween(NAV_TRANSITION_MILLIS)),
                exit = slideOutVertically { it } + fadeOut(tween(NAV_TRANSITION_MILLIS / CHROME_EXIT_DIVISOR)),
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = Dimens.ScreenPadding)
                        .padding(bottom = miniPlayerBottomOffset(isTopLevel = isTopLevel, bottomNav = bottomNav)),
            ) {
                lastCasting?.let { item ->
                    CastingBar(
                        state = item,
                        onTogglePlayPause = castingViewModel::togglePlayPause,
                        onClick = {
                            navController.navigate(
                                Routes.Player(itemId = item.itemId, startPositionTicks = item.positionTicks),
                                navOptions { launchSingleTop = true },
                            )
                        },
                    )
                }
            }

            JellyboostSnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

/**
 * Acts on a Cast notification tap ([castNotificationRoute]) once there is a graph to act on. Consumed
 * before it is acted on, so a recomposition mid-navigation cannot act twice.
 *
 * The item is read fresh ([currentCasting]) rather than from the bar's collected state, which stops
 * with the activity and has not caught up in the instant the tap brings it back.
 */
@Composable
private fun CastNotificationEffect(
    requested: Boolean,
    navController: NavHostController,
    signedIn: Boolean,
    currentCasting: () -> CastingItem?,
    onHandled: () -> Unit,
) {
    val entry = navController.currentBackStackEntryAsState().value
    val hasGraph = entry != null
    val currentSignedIn by rememberUpdatedState(signedIn)
    val readCasting by rememberUpdatedState(currentCasting)
    val handled by rememberUpdatedState(onHandled)

    LaunchedEffect(requested, hasGraph) {
        if (!requested || !hasGraph) return@LaunchedEffect
        handled()
        val top = navController.currentBackStackEntry
        val playerItemId = top?.takeIf { it.destination.hasRoute<Routes.Player>() }?.toRoute<Routes.Player>()?.itemId
        when (val route = castNotificationRoute(readCasting(), playerItemId, currentSignedIn)) {
            is CastNotificationRoute.OpenPlayer ->
                navController.navigate(
                    Routes.Player(itemId = route.itemId, startPositionTicks = route.startPositionTicks),
                    navOptions {
                        launchSingleTop = true
                        if (route.replacePlayer) popUpTo<Routes.Player> { inclusive = true }
                    },
                )

            CastNotificationRoute.Home -> navController.navigateHome()

            CastNotificationRoute.StayPut -> Unit
        }
    }
}

/**
 * [GlassTopNav] (wide) and [AppActionCluster] (compact) are never on screen together, so they share
 * one index. `internal`, with the two below it, so the instrumented suite can assert the three
 * indices without composing the whole signed-in app.
 */
internal fun Modifier.topChromeTraversal(): Modifier =
    semantics {
        isTraversalGroup = true
        traversalIndex = CHROME_TOP_INDEX
    }

internal fun Modifier.pageTraversal(): Modifier =
    semantics {
        isTraversalGroup = true
        traversalIndex = PAGE_INDEX
    }

internal fun Modifier.bottomChromeTraversal(): Modifier =
    semantics {
        isTraversalGroup = true
        traversalIndex = CHROME_BOTTOM_INDEX
    }

internal const val CHROME_TOP_INDEX = -1f

internal const val PAGE_INDEX = 0f

internal const val CHROME_BOTTOM_INDEX = 1f

/**
 * The chrome leaves at half the page's clock: for the whole transition the incoming pushed screen is
 * fading its *own* top-right buttons in, and two semi-transparent sets in one corner read as a smear.
 * The padding stays on the full clock — a faster collapse makes a list's content jump under the fade.
 */
private const val CHROME_EXIT_DIVISOR = 2

/**
 * The detail page says the same thing in its own snackbar; this is for the plays [VideoLaunchViewModel]
 * sends on behalf of surfaces with no snackbar of their own. Its copy is the detail page's, reused
 * rather than re-translated into every locale.
 */
@Composable
private fun GroupPlayMessageEffect(snackbarHostState: SnackbarHostState) {
    val viewModel: VideoLaunchViewModel = hiltViewModel()
    val requested = stringResource(DetailR.string.detail_message_group_play)
    val refused = stringResource(DetailR.string.detail_message_group_play_failed)

    LaunchedEffect(viewModel, requested) {
        viewModel.groupPlayRequested.collect {
            snackbarHostState.showSnackbar(message = requested, duration = SnackbarDuration.Short)
        }
    }
    LaunchedEffect(viewModel, refused) {
        viewModel.groupPlayRefused.collect {
            snackbarHostState.showSnackbar(message = refused, duration = SnackbarDuration.Short)
        }
    }
}

/**
 * Shows the music queue's one-shot notices in the chrome's snackbar, at the scaffold's level because
 * the screen that asked for the queue is very often gone by the time the answer comes back. The flow
 * is hot and unreplayed: a message emitted while the app is not composing is dropped rather than
 * surfacing later out of context.
 */
@Composable
private fun MusicMessageEffect(snackbarHostState: SnackbarHostState) {
    val viewModel: MusicPlaybackViewModel = hiltViewModel()

    // A collector runs outside composition, where `stringResource` is not available; the
    // parameterized ones are resolved as raw positional templates and formatted at collect time.
    val refusedInGroup = stringResource(R.string.music_refused_in_group)
    val queueUnavailable = stringResource(R.string.music_queue_unavailable)
    val trackUnavailable = stringResource(R.string.music_track_unavailable)
    val playbackFailed = stringResource(R.string.music_playback_failed)
    val radioFailed = stringResource(R.string.music_radio_failed)

    LaunchedEffect(viewModel, refusedInGroup, queueUnavailable, trackUnavailable, playbackFailed, radioFailed) {
        viewModel.messages.collect { message ->
            val text =
                when (message) {
                    MusicMessage.RefusedInSyncPlayGroup -> refusedInGroup
                    is MusicMessage.TrackUnavailable -> trackUnavailable.format(message.itemName)
                    MusicMessage.QueueUnavailable -> queueUnavailable
                    is MusicMessage.PlaybackFailed -> playbackFailed.format(message.itemName)
                    is MusicMessage.RadioFailed -> radioFailed.format(message.itemName)
                }
            snackbarHostState.showSnackbar(message = text, duration = SnackbarDuration.Short)
        }
    }
}

/**
 * A cast session that started with no player screen open has no screen of its own to say what it cost:
 * leaving the SyncPlay group is said here, in the player's own words.
 */
@Composable
private fun CastNoticeEffect(
    notices: SharedFlow<CastNotice>,
    snackbarHostState: SnackbarHostState,
) {
    val leftGroup = stringResource(PlayerR.string.player_message_cast_left_syncplay)
    val unnamed = stringResource(PlayerR.string.player_cast_device_unnamed)
    LaunchedEffect(notices, leftGroup, unnamed) {
        notices.collect { notice ->
            val text =
                when (notice) {
                    is CastNotice.LeftSyncPlayGroup -> leftGroup.format(notice.deviceName ?: unnamed)
                }
            snackbarHostState.showSnackbar(message = text, duration = SnackbarDuration.Short)
        }
    }
}

/**
 * Says so when the casting bar goes away on its own ([castingStopped]): the snackbar host is a polite
 * live region, so TalkBack reads "Playback stopped on <device>" where the bar used to be, or
 * "Finished on <device>" when the receiver played the film to its end rather than dropping it. The
 * "stopped" wording is the player screen's own copy of the same notice, reused; "finished" has no
 * screen-attached counterpart, since a film that ends with a screen open advances to up-next instead.
 *
 * The previous item is kept here, at the scaffold's lifetime, not in the bar's `AnimatedVisibility`;
 * and the snackbar runs in this composable's scope rather than the effect's, so the next item arriving
 * (a new cast, a second later) does not cut the notice short.
 *
 * @param lastExitReason [CastingBarViewModel.lastExitReason], read fresh inside the effect rather than
 *   collected: it only matters at the instant [casting] turns `null`, and the coordinator sets it,
 *   synchronously, in the very call that clears the item behind that transition.
 */
@Composable
private fun CastingStoppedEffect(
    casting: CastingItem?,
    onPlayer: Boolean,
    lastExitReason: () -> CastExitReason,
    snackbarHostState: SnackbarHostState,
) {
    val stoppedOn = stringResource(PlayerR.string.player_message_cast_stopped)
    val finishedOn = stringResource(PlayerR.string.player_message_cast_finished)
    val unnamed = stringResource(PlayerR.string.player_cast_device_unnamed)
    val currentOnPlayer by rememberUpdatedState(onPlayer)
    val previous = remember { mutableStateOf(casting) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(casting) {
        val stopped = castingStopped(previous.value, casting, currentOnPlayer, lastExitReason())
        previous.value = casting
        if (stopped != null) {
            val template = if (stopped.reason == CastExitReason.FINISHED) finishedOn else stoppedOn
            val text = template.format(stopped.deviceName ?: unnamed)
            scope.launch { snackbarHostState.showSnackbar(message = text, duration = SnackbarDuration.Short) }
        }
    }
}

/**
 * The band of darkened background the top chrome is read against — a sibling of the nav host, and
 * deliberately not a background on the bars themselves: inside the `hazeSource` it would be blurred
 * into the very surfaces it protects, and inside a `hazeEffect` it would be sampling an effect
 * rather than a backdrop, which Haze does not do.
 *
 * A crossfade of the two bands rather than a swapped brush: the page band and the over-media one are
 * different ramps and lerping their stops would be a third ramp neither was calibrated as, while an
 * `if` puts a near-black band over a light page in a single frame. Each side keeps its exact
 * calibration and only the alphas move.
 *
 * @param overMedia the band has landed on a screen's full-bleed artwork rather than on its page, so
 *   it takes the pinned dark ink: darkening the page's own colour over a picture is a white haze on
 *   the light side, which is the reading the saved canvas rejected.
 */
@Composable
private fun TopChromeScrim(
    height: Dp,
    overMedia: Boolean,
    modifier: Modifier = Modifier,
) {
    val ground = chromeGroundProgress(overMedia)
    Box(modifier = modifier.fillMaxWidth().height(height)) {
        if (ground < 1f) {
            Box(
                modifier =
                    Modifier
                        .matchParentSize()
                        .alpha(1f - ground)
                        .background(JellyfinGradients.TopChromeScrim),
            )
        }
        if (ground > 0f) {
            Box(
                modifier =
                    Modifier
                        .matchParentSize()
                        .alpha(ground)
                        .background(JellyfinGradients.OverMediaTopChromeScrim),
            )
        }
    }
}

/**
 * How far the chrome has travelled from the page's ground to the artwork's. One clock for every
 * consumer — same target, same spec — so the band and the cluster's circles cannot cross at
 * different speeds and leave a frame where one has arrived and the other has not.
 */
@Composable
internal fun chromeGroundProgress(overMedia: Boolean): Float {
    val progress by
        animateFloatAsState(
            targetValue = if (overMedia) 1f else 0f,
            animationSpec = tween(CHROME_GROUND_MILLIS),
            label = "chromeGround",
        )
    return progress
}

/** Half the nav transition: the ground under the bars has changed by the time the page has. */
private const val CHROME_GROUND_MILLIS = NAV_TRANSITION_MILLIS / 2

/**
 * How much of a screen the chrome covers, published through [LocalAppChromePadding].
 *
 * The two animated values are **not read here**: rebuilding a `PaddingValues` per frame would
 * recompose the whole scaffold scope on every frame of the transition. They go into one stable
 * [AnimatedChromePadding] that reads them where `contentPadding` is consumed — inside a lazy
 * layout's measure pass — so the animation invalidates layout rather than composition.
 *
 * The compact top value keeps the status bar plus the floating [AppActionCluster] clear rather than
 * being zero: a screen's first *non-scrolling* row would otherwise sit permanently under the
 * cluster's buttons. [Dimens.SpaceSmall] is added on top of the bar's own height because reserving
 * exactly the bar left the first row touching the glass.
 */
@Composable
private fun chromePadding(
    isTopLevel: Boolean,
    bottomNav: Boolean,
    showMiniPlayer: Boolean,
): PaddingValues {
    val navigationBarInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val statusBarInset = topChromeInset

    val topTarget =
        when {
            !isTopLevel -> 0.dp
            bottomNav -> statusBarInset + ActionClusterHeight + Dimens.SpaceSmall
            else -> statusBarInset + TopNavHeight + Dimens.SpaceSmall
        }
    val bottomTarget =
        chromeBottomTarget(
            isTopLevel = isTopLevel,
            bottomNav = bottomNav,
            showMiniPlayer = showMiniPlayer,
            navigationBarInset = navigationBarInset,
        )

    val top =
        animateDpAsState(
            targetValue = topTarget,
            animationSpec = tween(NAV_TRANSITION_MILLIS),
            label = "chromeTopPadding",
        )
    val bottom =
        animateDpAsState(
            targetValue = bottomTarget,
            animationSpec = tween(NAV_TRANSITION_MILLIS),
            label = "chromeBottomPadding",
        )

    return remember { AnimatedChromePadding(top = top, bottom = bottom) }
}

/**
 * [chromePadding]'s `bottom`, as a plain function so the arithmetic is testable without a device.
 *
 * The mini-player's term carries no navigation-bar inset of its own — it is the bar's extent *above*
 * whatever is already at the bottom edge, which is what [miniPlayerBottomOffset] docks it past. On a
 * top-level compact window the pill's term supplies that inset; on a pushed one the screen does
 * (`LibraryGridScreen`'s convention), so the two never double-count it.
 */
internal fun chromeBottomTarget(
    isTopLevel: Boolean,
    bottomNav: Boolean,
    showMiniPlayer: Boolean,
    navigationBarInset: Dp,
): Dp =
    (if (isTopLevel && bottomNav) navigationBarInset + BottomNavMargin + BottomNavHeight else 0.dp) +
        (if (showMiniPlayer) MiniPlayerHeight + MiniPlayerGap else 0.dp)

/**
 * How far above whatever is already at the bottom edge [MiniPlayer] docks — the mirror of
 * [chromeBottomTarget]'s mini-player term, gated on the same condition.
 */
internal fun miniPlayerBottomOffset(
    isTopLevel: Boolean,
    bottomNav: Boolean,
): Dp = if (isTopLevel && bottomNav) BottomNavMargin + BottomNavHeight + MiniPlayerGap else MiniPlayerGap

/** A stable identity whose top and bottom are read from the animated states at *use* — see [chromePadding]. */
@Stable
internal class AnimatedChromePadding(
    private val top: State<Dp>,
    private val bottom: State<Dp>,
) : PaddingValues {
    override fun calculateTopPadding(): Dp = top.value

    override fun calculateBottomPadding(): Dp = bottom.value

    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = 0.dp

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = 0.dp
}

/**
 * The action behind the chrome's offline status icon. The strings are resolved here because a click
 * handler runs outside composition, where `stringResource` is not available.
 */
@Composable
private fun rememberConnectionStatusExplainer(
    status: ConnectionStatusCopy?,
    snackbarHostState: SnackbarHostState,
    onRetry: () -> Unit,
    onLeaveOfflineMode: () -> Unit,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val message = (status ?: ConnectionStatusCopy(ConnectionStatus.NO_NETWORK)).message()
    val actionLabel = status?.status?.actionLabelRes?.let { stringResource(it) }
    val pending = remember { mutableStateOf<Job?>(null) }

    return {
        val action =
            when (status?.status) {
                ConnectionStatus.SERVER_UNREACHABLE, ConnectionStatus.SERVER_INCOMPATIBLE -> onRetry
                ConnectionStatus.FORCED -> onLeaveOfflineMode
                else -> null
            }
        // `showSnackbar` is a mutex queue: without the cancel, each repeated tap appends another
        // entry instead of replacing the one on screen.
        pending.value?.cancel()
        pending.value =
            scope.launch {
                // An `actionLabel` alone would default `duration` to Indefinite.
                val result =
                    snackbarHostState.showSnackbar(
                        message = message,
                        actionLabel = actionLabel,
                        duration = SnackbarDuration.Long,
                    )
                if (result == SnackbarResult.ActionPerformed) action?.invoke()
            }
    }
}
