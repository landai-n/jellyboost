package dev.jellyboost.app

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navOptions
import androidx.navigation.toRoute
import dev.jellyboost.core.common.Routes
import dev.jellyboost.core.common.model.CollectionKind
import dev.jellyboost.core.common.model.ItemType
import dev.jellyboost.core.common.model.JellyfinItem
import dev.jellyboost.core.common.model.LibraryView
import dev.jellyboost.core.network.model.SessionState
import dev.jellyboost.core.ui.theme.LocalHazeState
import dev.jellyboost.feature.auth.LoginScreen
import dev.jellyboost.feature.auth.SavedAccountsScreen
import dev.jellyboost.feature.auth.ServerSetupScreen
import dev.jellyboost.feature.auth.SignInAsScreen
import dev.jellyboost.feature.detail.ItemDetailScreen
import dev.jellyboost.feature.downloads.DownloadsScreen
import dev.jellyboost.feature.home.HomeActions
import dev.jellyboost.feature.home.HomeScreen
import dev.jellyboost.feature.library.LibraryGridScreen
import dev.jellyboost.feature.library.libraries.LibrariesScreen
import dev.jellyboost.feature.music.AlbumDetailScreen
import dev.jellyboost.feature.music.ArtistDetailScreen
import dev.jellyboost.feature.music.MusicLibraryScreen
import dev.jellyboost.feature.music.PlaylistDetailScreen
import dev.jellyboost.feature.music.nowplaying.NowPlayingScreen
import dev.jellyboost.feature.search.SearchScreen
import dev.jellyboost.feature.settings.AccountNavigation
import dev.jellyboost.feature.settings.LicenceScreen
import dev.jellyboost.feature.settings.SettingsAccountScreen
import dev.jellyboost.feature.settings.SettingsCategory
import dev.jellyboost.feature.settings.SettingsCategoryScreen
import dev.jellyboost.feature.settings.SettingsScreen
import dev.jellyboost.feature.settings.ThirdPartyLicencesScreen
import dev.jellyboost.feature.settings.languages.LanguagesNavigation
import dev.jellyboost.feature.settings.languages.SettingsLanguagePickerScreen
import dev.jellyboost.feature.settings.languages.SettingsUnderstoodLanguagesScreen
import dev.jellyboost.player.syncplay.ui.SyncPlayGroupsScreen
import dev.jellyboost.player.ui.PlayerScreen
import timber.log.Timber

/**
 * One constant for the whole frame: [AppScaffold] animates the chrome and the insets it publishes
 * over exactly this span, so a page fading in stays in step with the bars. Also replaces `NavHost`'s
 * ~700ms default fade, which felt unresponsive to a tab tap.
 */
internal const val NAV_TRANSITION_MILLIS = 300

/**
 * The app's navigation graph. Every `@HiltViewModel` is resolved here and handed to the feature
 * screen, which keeps the feature modules free of a dependency on `:core:network`'s Hilt component.
 */
@Suppress(
    // The route list read top to bottom *is* the app's map; per-area hosts would hide whether it is complete.
    "LongMethod",
)
@Composable
internal fun JellyfinNavHost(
    startsSignedIn: Boolean,
    sessionState: SessionState,
    navController: NavHostController = rememberNavController(),
    modifier: Modifier = Modifier,
) {
    LogoutRedirectEffect(navController = navController, sessionState = sessionState)
    SyncPlayLaunchEffect(navController = navController)

    // Hoisted rather than resolved per destination: the queue behind it is a process-wide singleton.
    val music: MusicPlaybackViewModel = hiltViewModel()
    val videoLaunch: VideoLaunchViewModel = hiltViewModel()
    VideoLaunchEffect(navController = navController, viewModel = videoLaunch)

    NavHost(
        navController = navController,
        startDestination = if (startsSignedIn) Routes.Home else Routes.ServerSetup,
        modifier = modifier,
        enterTransition = { fadeIn(tween(NAV_TRANSITION_MILLIS)) },
        exitTransition = { fadeOut(tween(NAV_TRANSITION_MILLIS)) },
        popEnterTransition = { fadeIn(tween(NAV_TRANSITION_MILLIS)) },
        popExitTransition = { fadeOut(tween(NAV_TRANSITION_MILLIS)) },
    ) {
        composable<Routes.ServerSetup> {
            ServerSetupScreen(
                onNavigateToLogin = { navController.navigate(Routes.Login) },
                onOpenSavedServer = { serverId -> navController.navigate(Routes.SavedAccounts(serverId)) },
                onSignInAs = { serverId -> navController.navigate(Routes.SignInAs(serverId)) },
            )
        }

        composable<Routes.SavedAccounts> {
            SavedAccountsScreen(
                onSwitched = { navController.navigateClearingBackStack(Routes.Home) },
                onSignIn = { serverId, userName -> navController.navigate(Routes.SignInAs(serverId, userName)) },
                onUseDifferentServer = { navController.popBackStack() },
            )
        }

        composable<Routes.SignInAs> {
            SignInAsScreen(
                onReady = {
                    navController.navigate(Routes.Login) {
                        popUpTo<Routes.SignInAs> { inclusive = true }
                    }
                },
                onGone = { navController.popBackStack() },
            )
        }

        composable<Routes.Login> {
            LoginScreen(
                onLoggedIn = { navController.navigateClearingBackStack(Routes.Home) },
                onBackToServerSetup = { navController.popBackStack() },
            )
        }

        composable<Routes.Home> {
            HomeScreen(
                viewModel = hiltViewModel(),
                actions =
                    HomeActions(
                        onItemClick = { item -> navController.navigateToItem(item) },
                        onPlay = { item ->
                            when (playbackRouteFor(item.type)) {
                                PlaybackRoute.MUSIC_QUEUE -> music.playResumed(item)
                                PlaybackRoute.VIDEO_PLAYER ->
                                    videoLaunch.play(item.id, item.userData.playbackPositionTicks, item)
                            }
                        },
                        onLibraryClick = { library -> navController.navigateToLibrary(library) },
                        // A tab switch, not a push: back stack and all, exactly as the nav bar's button.
                        onOpenDownloads = { navController.navigateToTab(Routes.Downloads) },
                        onPlayTrack = music::playResumed,
                    ),
            )
        }

        composable<Routes.Libraries> {
            LibrariesScreen(
                viewModel = hiltViewModel(),
                onLibraryClick = { library -> navController.navigateToLibrary(library) },
            )
        }

        composable<Routes.Search> {
            SearchScreen(
                viewModel = hiltViewModel(),
                onItemClick = { item -> navController.navigateToItem(item) },
            )
        }

        with(FlavorDiscover) { register(onOpenItem = { id -> navController.navigate(Routes.ItemDetail(id)) }) }

        composable<Routes.Downloads> {
            DownloadsScreen(
                viewModel = hiltViewModel(),
                onOpenDetails = { itemId, ownerServerId ->
                    navController.navigate(Routes.ItemDetail(itemId = itemId, serverId = ownerServerId))
                },
                onPlay = { itemId, startPositionTicks, item, ownerServerId ->
                    // A wiped cache row leaves the kind unknowable, and only then does the video
                    // route act as the fallback.
                    val route = item?.let { playbackRouteFor(it.type) } ?: PlaybackRoute.VIDEO_PLAYER
                    if (item != null && route == PlaybackRoute.MUSIC_QUEUE) {
                        music.playDownloadedAudio(item.copy(ownerServerId = ownerServerId), startPositionTicks)
                    } else if (ownerServerId != null) {
                        // Another server's download plays from disk, without asking anyone.
                        navController.navigate(
                            Routes.Player(
                                itemId = itemId,
                                startPositionTicks = startPositionTicks,
                                serverId = ownerServerId,
                            ),
                        )
                    } else {
                        videoLaunch.play(itemId, startPositionTicks, item)
                    }
                },
            )
        }

        composable<Routes.Settings> {
            SettingsScreen(
                viewModel = hiltViewModel(),
                onBack = { navController.popBackStack() },
                onOpenCategory = { navController.navigate(it.route()) },
                onOpenAccount = { navController.navigate(Routes.SettingsAccount) },
                onOpenLicence = { navController.navigate(Routes.Licence) },
                onOpenThirdPartyLicences = { navController.navigate(Routes.ThirdPartyLicences) },
                appVersion = BuildConfig.VERSION_NAME,
                accountNavigation = navController.accountNavigation(),
                languagesNavigation = navController.languagesNavigation(),
            )
        }

        composable<Routes.SettingsAccount> {
            SettingsAccountScreen(
                viewModel = hiltViewModel(),
                onBack = { navController.popBackStack() },
                appVersion = BuildConfig.VERSION_NAME,
                accountNavigation = navController.accountNavigation(),
            )
        }

        // One destination per category rather than one carrying the category as an argument: each is
        // its own deep-linkable screen, and a route with no arguments cannot be navigated to with a
        // category that does not exist. A wide window never reaches these — there the category is
        // saveable state on `Routes.Settings` — but a pushed one survives the rotation into it.
        settingsCategory<Routes.SettingsPlayback>(navController, SettingsCategory.PLAYBACK)
        settingsCategory<Routes.SettingsLanguages>(navController, SettingsCategory.LANGUAGES)
        settingsCategory<Routes.SettingsDownloads>(navController, SettingsCategory.DOWNLOADS)
        settingsCategory<Routes.SettingsAppearance>(navController, SettingsCategory.APPEARANCE)
        settingsCategory<Routes.SettingsNetwork>(navController, SettingsCategory.NETWORK)
        settingsCategory<Routes.SettingsAbout>(navController, SettingsCategory.ABOUT)

        composable<Routes.SettingsLanguagePicker> {
            SettingsLanguagePickerScreen(viewModel = hiltViewModel(), onBack = { navController.popBackStack() })
        }

        composable<Routes.SettingsUnderstoodLanguages> {
            SettingsUnderstoodLanguagesScreen(
                viewModel = hiltViewModel(),
                onBack = { navController.popBackStack() },
            )
        }

        composable<Routes.Licence> {
            LicenceScreen(
                viewModel = hiltViewModel(),
                onBack = { navController.popBackStack() },
                onHome = { navController.navigateHome() },
            )
        }

        composable<Routes.ThirdPartyLicences> {
            ThirdPartyLicencesScreen(
                // The AboutLibraries Gradle plugin generates this from `:app`'s resolved graph, which
                // is the one that ships; `:feature:settings` cannot name it.
                librariesRawResId = R.raw.aboutlibraries,
                onBack = { navController.popBackStack() },
                onHome = { navController.navigateHome() },
            )
        }

        composable<Routes.LibraryGrid> {
            LibraryGridScreen(
                viewModel = hiltViewModel(),
                onItemClick = { item -> navController.navigateToItem(item) },
                onBack = { navController.popBackStack() },
                onHome = { navController.navigateHome() },
            )
        }

        composable<Routes.ItemDetail> { entry ->
            // Another server's page stays inside that server's rows: every link out of it carries the owner.
            val owner = entry.toRoute<Routes.ItemDetail>().serverId
            ItemDetailScreen(
                viewModel = hiltViewModel(),
                onItemClick = { item -> itemRoute(item, owner)?.let { navController.navigate(it) } },
                onPlay = { itemId, startPositionTicks, ownerServerId ->
                    navController.navigate(
                        Routes.Player(
                            itemId = itemId,
                            startPositionTicks = startPositionTicks,
                            serverId = ownerServerId,
                        ),
                    )
                },
                onBack = { navController.popBackStack() },
                onHome = { navController.navigateHome() },
                onNavigateToItemId = { id -> navController.navigate(Routes.ItemDetail(id, owner)) },
            )
        }

        // Music
        composable<Routes.MusicLibrary> {
            MusicLibraryScreen(
                viewModel = hiltViewModel(),
                onAlbumClick = { item -> navController.navigateToItem(item) },
                onArtistClick = { item -> navController.navigateToItem(item) },
                onPlaylistClick = { item -> navController.navigateToItem(item) },
                onBack = { navController.popBackStack() },
                onHome = { navController.navigateHome() },
            )
        }

        composable<Routes.AlbumDetail> {
            AlbumDetailScreen(
                viewModel = hiltViewModel(),
                onArtistClick = { item -> navController.navigateToItem(item) },
                onPlay = music::play,
                onShuffle = music::shuffle,
                onStartRadio = music::startRadio,
                onBack = { navController.popBackStack() },
                onHome = { navController.navigateHome() },
            )
        }

        composable<Routes.ArtistDetail> {
            ArtistDetailScreen(
                viewModel = hiltViewModel(),
                onAlbumClick = { item -> navController.navigateToItem(item) },
                onTrackClick = music::play,
                onStartRadio = music::startRadio,
                onBack = { navController.popBackStack() },
                onHome = { navController.navigateHome() },
            )
        }

        composable<Routes.PlaylistDetail> {
            PlaylistDetailScreen(
                viewModel = hiltViewModel(),
                onTrackClick = music::play,
                onBack = { navController.popBackStack() },
                onHome = { navController.navigateHome() },
            )
        }

        composable<Routes.NowPlaying> {
            NowPlayingScreen(
                viewModel = hiltViewModel(),
                onArtistClick = { item -> navController.navigateToItem(item) },
                onStartRadio = music::startRadio,
                onBack = { navController.popBackStack() },
            )
        }

        composable<Routes.Player> {
            // `AppScaffold` detaches the `hazeSource` here, and a Haze effect whose state has no
            // source draws *nothing* — every glass control would turn transparent. Nulling the local
            // routes them onto `glassSurface`'s flat-fill fallback instead.
            CompositionLocalProvider(LocalHazeState provides null) {
                PlayerScreen(onBack = { navController.popBackStack() })
            }
        }

        composable<Routes.SyncPlay> {
            SyncPlayGroupsScreen(
                onBack = { navController.popBackStack() },
                onHome = { navController.navigateHome() },
                onOpenPlayer = { itemId, startPositionTicks ->
                    navController.navigate(
                        Routes.Player(itemId = itemId, startPositionTicks = startPositionTicks),
                    )
                },
            )
        }
    }
}

/**
 * A switch lands on Home with nothing behind it: the screens below belonged to the other account. The
 * switcher's sign-in and server paths go through the auth flow, which can be backed out of.
 */
private fun NavHostController.accountNavigation(): AccountNavigation =
    AccountNavigation(
        onSwitched = { navigateClearingBackStack(Routes.Home) },
        onSignIn = { serverId, userName -> navigate(Routes.SignInAs(serverId, userName)) },
        onManageServers = { navigate(Routes.ServerSetup) },
    )

/**
 * Written against the live session rather than the sign-out button so it also covers logouts the UI
 * did not ask for, such as a rejected token. The auth flow is exempt: logged out is normal there.
 */
@Composable
private fun LogoutRedirectEffect(
    navController: NavHostController,
    sessionState: SessionState,
) {
    val currentEntry by navController.currentBackStackEntryAsState()
    val destination = currentEntry?.destination
    val inAuthFlow =
        destination?.hasRoute<Routes.ServerSetup>() == true ||
            destination?.hasRoute<Routes.Login>() == true ||
            destination?.hasRoute<Routes.SavedAccounts>() == true ||
            destination?.hasRoute<Routes.SignInAs>() == true

    LaunchedEffect(sessionState, destination) {
        if (sessionState is SessionState.LoggedOut && destination != null && !inAuthFlow) {
            navController.navigateClearingBackStack(Routes.ServerSetup)
        }
    }
}

/**
 * Opens the player for whatever the group moved on to: membership survives leaving the player screen,
 * so a `PlayQueueUpdate` can arrive while nobody has one open. A global effect because no one
 * destination owns it.
 *
 * The destination check and `launchSingleTop` are two layers of the same guard: a launch request
 * arriving while the app already sits on the player must not stack a duplicate screen.
 */
@Composable
private fun SyncPlayLaunchEffect(navController: NavHostController) {
    val viewModel: SyncPlayLaunchViewModel = hiltViewModel()
    val currentEntry by navController.currentBackStackEntryAsState()

    LaunchedEffect(viewModel) {
        viewModel.launchRequests.collect { request ->
            // Consumed first, acted-on or ignored alike: the flow replays its last request to the
            // next collector, and a replay after either outcome would navigate twice.
            viewModel.consume()
            if (currentEntry?.destination?.hasRoute<Routes.Player>() == true) {
                Timber.d("Ignoring a SyncPlay launch request while already on the player")
                return@collect
            }
            navController.navigate(
                Routes.Player(itemId = request.itemId.toString(), startPositionTicks = request.startPositionTicks),
                navOptions { launchSingleTop = true },
            )
        }
    }
}

/** The solo half of [VideoLaunchViewModel]; the group half arrives through [SyncPlayLaunchEffect]. */
@Composable
private fun VideoLaunchEffect(
    navController: NavHostController,
    viewModel: VideoLaunchViewModel,
) {
    LaunchedEffect(viewModel) {
        viewModel.openPlayer.collect { route -> navController.navigate(route) }
    }
}

/**
 * The compact settings path: one destination per category, each drawing the same page body a wide
 * window draws in its pane. Reified so the route stays type-safe while the five registrations below
 * stay one line each.
 */
private inline fun <reified T : Any> NavGraphBuilder.settingsCategory(
    navController: NavHostController,
    category: SettingsCategory,
) = composable<T> {
    SettingsCategoryScreen(
        viewModel = hiltViewModel(),
        category = category,
        onBack = { navController.popBackStack() },
        onOpenLicence = { navController.navigate(Routes.Licence) },
        onOpenThirdPartyLicences = { navController.navigate(Routes.ThirdPartyLicences) },
        appVersion = BuildConfig.VERSION_NAME,
        languagesNavigation = navController.languagesNavigation(),
    )
}

/** Both settings shapes push the two language pickers as screens of their own. */
private fun NavHostController.languagesNavigation() =
    LanguagesNavigation(
        onOpenLanguage = { navigate(Routes.SettingsLanguagePicker) },
        onOpenUnderstood = { navigate(Routes.SettingsUnderstoodLanguages) },
    )

/** The hub's row-to-destination map; the only place a category becomes a route. */
private fun SettingsCategory.route(): Any =
    when (this) {
        SettingsCategory.PLAYBACK -> Routes.SettingsPlayback
        SettingsCategory.LANGUAGES -> Routes.SettingsLanguages
        SettingsCategory.DOWNLOADS -> Routes.SettingsDownloads
        SettingsCategory.APPEARANCE -> Routes.SettingsAppearance
        SettingsCategory.NETWORK -> Routes.SettingsNetwork
        SettingsCategory.ABOUT -> Routes.SettingsAbout
    }

/**
 * Navigates to [route] and drops everything behind it — used at both ends of the auth flow and on an
 * account switch. A pop does not touch the tabs' *saved* stacks (`topLevelNavOptions` saves them), and
 * a tab tapped afterwards would restore the previous account's screens and view models, so those go
 * too.
 */
internal fun NavController.navigateClearingBackStack(route: Any) {
    // `play` never registers Discover, and a route the graph does not hold cannot be cleared.
    TopLevelTab.entries
        .filter {
            it != TopLevelTab.DISCOVER || FlavorDiscover.available
        }.forEach { clearBackStack(it.route) }
    navigate(route) {
        popUpTo(graph.id) { inclusive = true }
        launchSingleTop = true
    }
}

private fun NavController.navigateToLibrary(library: LibraryView) {
    if (library.collectionType == CollectionKind.MUSIC) {
        navigate(Routes.MusicLibrary(library.id, library.name))
    } else {
        navigate(Routes.LibraryGrid(library.id, library.name))
    }
}

private fun NavController.navigateToItem(item: JellyfinItem) {
    itemRoute(item, ownerServerId = null)?.let { navigate(it) }
}

/**
 * The one place an item click becomes a destination. A track with no `albumId` deliberately goes
 * nowhere rather than to a broken album page. Inside another server's download page only that
 * server's item details are reachable: the music pages read the signed-in server.
 */
internal fun itemRoute(
    item: JellyfinItem,
    ownerServerId: String?,
): Any? =
    when {
        ownerServerId != null ->
            Routes.ItemDetail(item.id, ownerServerId).takeIf { item.type in FOREIGN_DETAIL_TYPES }
        item.type == ItemType.MUSIC_ALBUM -> Routes.AlbumDetail(item.id)
        item.type == ItemType.MUSIC_ARTIST -> Routes.ArtistDetail(item.id)
        item.type == ItemType.PLAYLIST -> Routes.PlaylistDetail(item.id)
        item.type == ItemType.AUDIO -> item.albumId?.let { albumId -> Routes.AlbumDetail(albumId) }
        else -> Routes.ItemDetail(item.id)
    }

private val FOREIGN_DETAIL_TYPES = setOf(ItemType.MOVIE, ItemType.SERIES, ItemType.SEASON, ItemType.EPISODE)
