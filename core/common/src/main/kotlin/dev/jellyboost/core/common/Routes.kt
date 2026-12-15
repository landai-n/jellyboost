package dev.jellyboost.core.common

import kotlinx.serialization.Serializable

/**
 * Type-safe routes. They live in `:core:common` so feature modules can navigate to each other without
 * ever depending on each other.
 */
object Routes {
    @Serializable
    data object Home

    @Serializable
    data object Libraries

    @Serializable
    data object Search

    @Serializable
    data object Downloads

    /** Registered only by the `oss` distribution (`:feature:discover`); `play` has no such destination. */
    @Serializable
    data object Discover

    /**
     * The category **hub**, and — at ≥840dp — the two-pane shell that draws a category beside it.
     * The routes below are the compact push path only; a wide window never navigates to them,
     * which is why the open category is saveable state on this destination rather than a route.
     */
    @Serializable
    data object Settings

    @Serializable
    data object SettingsAccount

    @Serializable
    data object SettingsPlayback

    /** Only reachable on a Jellyboost server, whose hub draws the row. */
    @Serializable
    data object SettingsLanguages

    /** The Languages page's "Language" picker, in both settings shapes. */
    @Serializable
    data object SettingsLanguagePicker

    @Serializable
    data object SettingsUnderstoodLanguages

    @Serializable
    data object SettingsDownloads

    @Serializable
    data object SettingsAppearance

    @Serializable
    data object SettingsNetwork

    @Serializable
    data object SettingsAbout

    /** The app's own licence, verbatim — GPL-3.0 §4 requires the binary to convey it. */
    @Serializable
    data object Licence

    @Serializable
    data object ThirdPartyLicences

    @Serializable
    data object ServerSetup

    @Serializable
    data object Login

    /** One saved server's accounts on this device (multi-server surface 2). */
    @Serializable
    data class SavedAccounts(
        val serverId: String,
    )

    /**
     * Sign-in on a saved server without resolving it again: the re-auth path of a saved account
     * ([userName] filled in) and "Sign in as someone else" ([userName] `null`).
     */
    @Serializable
    data class SignInAs(
        val serverId: String,
        val userName: String? = null,
    )

    @Serializable
    data object SyncPlay

    @Serializable
    data class Library(
        val libraryId: String,
    )

    /**
     * @param serverId set only for a download of a server **other than the signed-in one**: the page is read
     *   from that server's rows on this device, and offers nothing that would ask a server.
     */
    @Serializable
    data class ItemDetail(
        val itemId: String,
        val serverId: String? = null,
    )

    /**
     * A play the user picked must ask `VideoPlayLauncher` (`:feature:detail`) before navigating here: in a SyncPlay
     * group the play is the group's, and a player opened for an item the group never queued has a Play
     * button that does nothing. Only the group's own launch and a cast reattach navigate here directly.
     *
     * @param mediaSourceId `null` lets the server pick the default one (see `PlaybackInfoResolver`'s dash-less
     *   media-source-id quirk).
     * @param startPositionTicks in Jellyfin ticks; `0` for Play from the beginning.
     * @param serverId set only for a download of a server **other than the signed-in one**: the item is
     *   played from disk, reported nowhere, and never negotiated with the signed-in server.
     */
    @Serializable
    data class Player(
        val itemId: String,
        val mediaSourceId: String? = null,
        val startPositionTicks: Long = 0L,
        val serverId: String? = null,
    )

    // Only the grid needs a route of its own: it carries the library name for its top bar, and a second
    // `getUserViews` round trip just to render a title would be wasteful.

    @Serializable
    data class LibraryGrid(
        val libraryId: String,
        val libraryName: String,
    )

    @Serializable
    data class MusicLibrary(
        val libraryId: String,
        val libraryName: String,
    )

    @Serializable
    data class AlbumDetail(
        val albumId: String,
    )

    @Serializable
    data class ArtistDetail(
        val artistId: String,
    )

    /** View-only — playlist *editing* is not implemented. */
    @Serializable
    data class PlaylistDetail(
        val playlistId: String,
    )

    /**
     * No arguments — unlike [Player], this is a *view* onto the one process-wide
     * [dev.jellyboost.core.common.music.MusicController.state], not something opened for a particular item.
     */
    @Serializable
    data object NowPlaying
}
