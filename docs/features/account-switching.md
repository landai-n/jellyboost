# Feature: account switching (M14 track 1)

Landed in **M14 track 1**, on top of the scoping backend in [server-scoping.md](server-scoping.md). Covers
more than one server and more than one account on the device: the credential slots, the switch operation,
sign-in over an active account, the five switching surfaces, Downloads provenance, and what playing another
server's download means. Branch `m14-track1-switching-ui`; its device walk is still owed (see the end).

## What it does

The device remembers every account that has signed in on it, each with its own token. From Server Setup
(saved servers), from a server's saved-accounts screen, or from Settings → Account (the switcher sheet), one
tap makes another saved account the active one without a password. Becoming another account ends what the
outgoing one was playing, forgets its cached browsing, and lands on Home with nothing behind it.
The image caches are per account (M15 wave 1), so the incoming account never draws the outgoing
one's per-user artwork; see [server-scoping.md](server-scoping.md#images-m15-wave-1).

An account whose token the server no longer honours turns into a sign-in with the username prefilled.
Downloads belong to the device, not the account: the Downloads tab lists them all, names the server of those
that are not the active one, draws their stored artwork, opens another server's film or episode on its own
detail page read from this device, and plays them from disk.

Signing out (see [auth.md](auth.md)) removes only the active account's token.

## Key classes

- `:core:datastore` `CredentialSlots` (`core/datastore/.../CredentialSlots.kt`) — the layout, pure over a
  `SharedPreferences`; `EncryptedSecureCredentialStore` supplies the encrypted prefs. Behind
  `SecureCredentialStore`: `read` (the active slot), `readAccount`, `held` (ids only), `save`, `forget`,
  `forgetServer`, `clear`.
- `:core:network`
  - `SessionRepository` — `switchTo(serverId, userId): SwitchResult`, `leaveForSignIn`, `signOut`,
    `restoreSession`; one `transitions` mutex serialises all four; `switched` is the replay-free flow of
    completed switches.
  - `SwitchResult` — `Switched`, `NeedsSignIn`, `Failed(error)`.
  - `SessionIdentity(serverId, userId, generation)` and `SessionStateHolder.nextGeneration()` /
    `credentialsChanged()` / `credentialsVersion`.
  - `ApiClientProvider` — the session `apiClient`, the token-less `authClient`, `useSession`, `useAddress`,
    `clearSession`; one lock (`pointing`) over the client's base URL, token and identity.
  - `SavedAccountsRepository` — `observeSavedServers()`, `forgetAccount`, `forgetServer`; models
    `SavedServer`, `SavedAccount`.
  - `SignOutHook` — the seam the leave paths run (see below).
  - `ServerReachabilityProbe` — re-points the session client at another of the server's addresses.
- `:core:database` — schema **v16**: `users.lastUsedAt` (ordering only); `UserDao`/`ServerDao` list queries.
- `:player` `PlaybackStopSignOutHook` and `HandoverActivePlayback` (`player/session/`) — the playback stop
  and the `ActivePlayback` answer the confirm reads; `CastSessionCoordinator.endDetachedForSessionLeave`,
  `MusicPlaybackController.stopAndAwait`, `ReportSessionGuard`, `PlaybackReporter`,
  `PlaybackSourceResolver` (foreign downloads), `PlaybackSessionController` (`SessionOpenResult.NotCastable`).
- `:core:common` — `ActivePlayback`/`NowPlaying` (`playback/ActivePlayback.kt`), `Routes.SavedAccounts`,
  `Routes.SignInAs`, `Routes.Player.serverId`, `JellyfinItem.ownerServerId`.
- `:core:ui` — `AccountChip` and `StopAndSwitchDialog` (`core/ui/.../component/`).
- `:feature:auth` — `SavedServers.kt` + `SavedServersViewModel` (Server Setup's saved section),
  `SavedAccountsScreen`/`ViewModel`, `SignInAsViewModel`, `LoginViewModel`, `PendingServerStore`.
- `:feature:settings` — `AccountSwitcherSheet`, `AccountSwitcherViewModel`, `AccountRoutes.kt`
  (`AccountNavigation`), the Account page rows.
- `:data:downloads` — `DownloadProvenance.kt` (`DownloadProvenanceRepository`), `DownloadedMediaProvider`,
  `DownloadedMetadataRefresher`, `DownloadNotifier`; `:feature:downloads` `DownloadRows`.
- `:app` — `JellyfinNavHost` (`accountNavigation()`, `navigateClearingBackStack`),
  `AccountSwitchNoticeViewModel`.

## Credential slots and migration

One access token per account, key `token:<serverId>:<userId>`, plus a pointer (`server_id`, `user_id`) naming
the active slot. The pointer keeps the single-slot store's key names. A single-slot install's `access_token`
is moved into its slot on first read (`migrateSingleSlot`, run by every read), so an upgrade keeps its
session; a legacy token with no pointer is dropped.

- `held()` returns ids only (`SavedAccountKey`): a list of who can be switched to is never a list of
  credentials. A malformed key is skipped.
- `clearActive` (sign-out) removes the active slot and the pointer and **keeps every other slot**.
  `forget` / `forgetServer` remove slots; `wipe` clears all.
- `CredentialSlots.toString()` is redacted, as is `SwitchTarget.toString()`.

## The switch operation

`SessionRepository.switchTo(serverId, userId)`:

1. **Same account:** returns `Switched` without doing anything.
2. **Read the target** (token, server row, user row of that server, first address). Anything missing, or no
   token held, is `NeedsSignIn`; a storage failure is `Failed`. Nothing is changed.
3. **Token check** on a throwaway client (`apiFacade.getCurrentUserWith(address, token)`, `GET /Users/Me`).
   Refused only on a settling answer: `Unauthorized` (401/403), or a user id that is not the target's. The
   refused token is forgotten and `credentialsChanged()` bumps `credentialsVersion` so the lists re-read what
   is held; result `NeedsSignIn`. Offline, a timeout or a 5xx is transient and the switch goes on
   (local-first, as a restore is). Cost: one OkHttp instance per switch.
4. **Commit**, as an application-scope job the caller awaits (a caller that goes away cannot cancel it
   half-done), under the `transitions` mutex. A second tap queued behind the first finds the target already
   active and returns `Switched`.
   1. The outgoing session's `SignOutHook`s run against its still-valid token.
   2. The target becomes the active slot (`secureCredentialStore.save`). Failure: `Failed`, nothing else
      touched.
   3. **Invalidate before purge:** `clearSession()` drops the client's identity, *then* `forgetLocalDataOf`
      purges. A write in flight fails its own identity check instead of landing after the purge.
   4. The client is re-pointed (`useSession`) under a fresh `SessionIdentity.generation`, the new
      `SessionState.LoggedIn` is published, `switched` emits once, `markUsed` records `lastUsedAt`.

A switch is a sign-out minus the credential deletion and minus the session-ended report: that report would
revoke a token the device means to keep. `forgetLocalDataOf` (shared with sign-out) deletes the outgoing
server's `BROWSE_CACHE` rows, the outgoing user's *synced* `user_data` and the home-layout cache; a
`toBeSynced` row is never deleted, and downloads are never touched.

### Hooks and budgets

`runSignOutHooks` launches every `SignOutHook` concurrently, each under its own
`SERVER_GOODBYE_TIMEOUT` (5 s). One slow or failing hook cannot starve another or push the leave past one
budget; a thrown error is logged and the leave goes on; `CancellationException` is rethrown. The sign-out
path then spends a **separate** 5 s on the server goodbye (`reportSessionEnded`), after the hooks.

A hook's local teardown must survive its own cancellation: `PlaybackStopSignOutHook` runs the player
release, queue clear, handover release and `Idle` state non-cancellable in a `finally`, so a hung stop report
cannot leave the outgoing account's player running.

`PlaybackStopSignOutHook.onSignOut` ends, in order: a cast left playing with no screen
(`endDetachedForSessionLeave`, before the client is re-pointed so its stop report goes out under the outgoing
account; a cast an attached screen owns is left to the screen), the video owner (`stopOwner(VIDEO)`), and the
music queue including a parked one (`stopAndAwait`). It runs on a switch, on sign-in over an active account
and on plain sign-out (a sign-out now ends the music queue, which it previously did not).

### Generation

`SessionIdentity.generation` is minted per published session (`nextGeneration()` on restore, switch and
sign-in) and is part of equality. Room keys use `serverId`/`userId` only; `isSameAccountAs` is the
generation-blind comparison. An A → B → A switch during one in-flight request therefore compares unequal to
the A it started under, and fails every identity check. `UserDataSyncer`, the one sender of user data,
compares the full identity under its mutex before each request and again before acting on its answer: a push
begun under the first A is not settled once the session is B or a *new* A, its pending flag is kept and the
worker is scheduled.

`PlaybackReporter` pins each playback session to the identity it opened under (`ReportSessionGuard`, keyed by
item): once the current identity differs, every later report and local write for that item is refused, its
start report included, and a stray tick after its stop too. The identity is recorded synchronously where the
session commits to the item (`PlaybackReporter.sessionOpened`: the player's publish, each intro, the film after
its intros, each music track), never later in the launched start report, so a stop landing before that report
runs is judged against this play rather than an earlier one. An item never opened here is not refused.

### Restore serialisation

`restoreSession` takes the `transitions` mutex and publishes only if the session state is still the object it
read before waiting; a switch or sign-out that finished meanwhile wins. `signOut` queued behind another finds
`LoggedOut` and does nothing (no second goodbye, no second cache drop).

## Sign-in over an active account

`AuthRepository.completeAuthentication` calls `SessionRepository.leaveForSignIn(incoming)` after the token is
issued and before the new session is published. For a different account it runs the hooks, clears the client
identity and forgets the outgoing account's local data, exactly as a switch does, and **keeps** the outgoing
token, so that account stays one tap away. For the same account, or with nobody signed in, it does nothing.
The new session then gets a fresh generation and `lastUsedAt` is written on its user row.

## The token-less pre-auth client

`ApiClientProvider.authClient` is a second `ApiClient` that never carries a token. `useServer` re-points
only it. Public users, branding, Quick Connect and the credential exchange go through it, so "Add another
server" or "Sign in as someone else" while signed in does not touch the live session's client, base URL or
identity until a sign-in succeeds. The session client is only changed by `useSession`, `useAddress` and
`clearSession`.

## The probe's identity guard

`ServerReachabilityProbe` captures `apiClientProvider.sessionIdentity` (when it is on the probed server)
**before** any request goes out. When another address answers, `useAddress(address, probedFor)` applies only
while the client still carries that exact identity, under the same `pointing` lock as `useSession` /
`clearSession`; it returns whether it applied. A probe answered after a switch can no longer point the new
account's token at the old server's address.

## Surfaces

Built from `design/screens/` (`server-setup-saved*`, `server-accounts*`, `account-switcher-sheet`,
`settings-account`, `switch-edge-cases`) and `design/components/` (`account-chip`, `saved-server-card`).
Departures are in DECISIONS.md 2026-12-12.

1. **Server Setup, saved servers** (`:feature:auth` `SavedServers.kt`). Saved servers above the live
   discovery list; one that is also broadcasting is one card marked "On this network". The overflow menu
   forgets it (confirm dialog; "Also delete downloads from this server" is off by default). The active
   server cannot be forgotten. Forgetting deletes that server's download rows first, then the server; a
   failed row delete is logged and the forget goes on, a failed forget keeps the card and shows a banner.
   The `servers` row stays while any of its downloads remain, so Downloads can still name it.
2. **Saved accounts** (`SavedAccountsScreen`, `Routes.SavedAccounts`). One chip per saved account: held token
   (one tap switches), needs sign-in (opens `Routes.SignInAs` with the username prefilled — which first
   re-checks the saved address live through `ServerDiscoveryRepository`, so a server below 12.0 shows the
   "Unsupported version or product" error with *Retry* / *Use a different server* instead of Login), long-press
   removes after a second confirming tap (the active account cannot be removed; removing a server's last
   account leaves the screen). "Sign in as someone else" and "Use a different server" are the exits. A
   switch lands on Home via `navigateClearingBackStack`.
3. **Switcher sheet** (`:feature:settings` `AccountSwitcherSheet`), opened from Settings → Account:
   server → accounts, a switching chip, a refusal banner ("signed <user> out. Sign in again to finish
   switching") that flips the row to "Sign in", a failure banner, "Add another server". Tapping the current
   account closes the sheet. A dismissed sheet forgets its refusal, failure and pending stop.
4. **Settings → Account rows**: "Switch account" (summary "<user> on <server>") and "Manage servers".
5. **Switch edge cases**: the "Now watching as <user> · <server>" snackbar
   (`AccountSwitchNoticeViewModel` over `SessionRepository.switched`, text only, no mini avatar), the
   refused-token path, and the confirm-and-stop dialog.

`AccountChip` carries `Ready`, `Switching`, `NeedsSignIn` and `Current` states. A state that is news (a
switch in flight, a refusal) is spoken once as a live region; a ready chip puts its detail in its
description and announces nothing.

**Downloads provenance (surface 6).** `DownloadProvenanceRepository` says which servers have downloads.
Only when downloads of more than one server exist, each Downloaded row's subtitle gains a "From <server>"
segment; a queued or running row of another server reads "Waiting for <server>" (or "Waiting for its
server" when the name is gone). Paused and failed rows keep their own status. Every row action, including
Delete, still applies to a foreign row. The saved canvas is mirrored at
`design/screens/downloads-multiserver*.html` (DECISIONS.md 2026-12-14), which settled three additions:
a series or album group header's subtitle gains the same "From <server>" segment (`Season 1 · From Lake
house`, or alone when the group has no subtitle; nothing when the name is unknown), and a group is
keyed by its server for a foreign row so two servers' copies of one show or album never merge; the
Downloaded tab's delete dialog adds a line for a foreign row ("It belongs to <server>, so you can
download it again only while signed in there", or "another server" without a name); and a held queue
row (queued or running, foreign) draws its bar in `onSurfaceVariant` with a leading clock icon before
a status in `onSurface`, in both the two-tier and one-tier layouts.

## Foreign downloads

A download of a server other than the signed-in one:

- **Belongs to the account that downloaded it.** Its owner identity is `(DownloadEntity.serverId,
  DownloadEntity.userId)`, read from the download row by `(itemId, serverId)` (`DownloadOwners`), never from the
  session. Its watch state is that account's `user_data` row, written locally and synced by that account.
- **Opens its detail page (film, episode).** The Downloaded row's tap (click label "Open details",
  `DownloadItem.opensDetails`) navigates to `Routes.ItemDetail(itemId, serverId = owner)`. `ItemDetailViewModel`
  reads the page through `JellyfinRepository.LocalCopies.of(owner)` (`OfflineJellyfinRepository.ownedBy`): that
  server's rows on this device, never a request to the signed-in server or the owner, online or offline. Each
  item's watch state is its downloader's `user_data` row (`UserDataDao.getDownloadOwnersUserData`, joined
  through the download row), falling back to the cached blob; resume, played, favourite, a foreign series' or
  season's episode cards and Play's start position all follow it. **Watched and the favourite heart** stand where
  an own page puts them (compact: the watched circle in the action row, the heart in the overlay nav; wide: both
  in the action row) and toggle through `UserDataRepository.writeForDownloadOwner`, local-first and pending for
  the owner. The page follows `UserDataRepository.downloadOwnerChanges(owner)` — the player's final stop
  write lands after the page is back on screen — and patches itself from each write's answer. A foreign
  **series or season** page has no download row of its own to name the account, and a page whose download was
  just removed no longer has one, so neither offers them (`ItemDetailUiState.offersWatchState`). Absent everywhere on a foreign page: the
  download/retry/cancel button (only "Remove download" for a finished one, deleting that server's rows), batch
  selection (episode cards have no long-press), SyncPlay group actions, the leaving panel and keep forever,
  similar items (none offline); the connectivity reload and the user-data change feed are not subscribed. The
  Remove confirmation adds "It belongs to <server>, so you can download it again only while signed in there."
  (or "another server" when the name is gone; `DownloadProvenanceRepository`). The series/season chips and every
  card on the page open the same server's page (`itemRoute(item, owner)`); music pages are not reachable from it.
  Play sends `PlayRequest(ownerServerId = owner)` straight to the foreign player route below, at the owner's
  resume position — no SyncPlay check. Own rows still play directly on tap (M10 precedent); a foreign track
  still plays directly (tracks have no detail page here), and so does a foreign row whose cached item is gone.
- **Draws its stored artwork.** Image URLs are never built against the signed-in server for another server's
  row (that server may hand out the same id for a different item). `ItemEntityMapper.artworkOf(owner)` indexes the
  owner's finished `IMAGE_PRIMARY`, `IMAGE_SERIES_PRIMARY` and `IMAGE_BACKDROP` files; the mapper then emits a
  `jellyboost-artwork://<server>/<item>/<Primary|Backdrop>?tag=` reference only where a file exists and `null`
  elsewhere, so the ordinary fallback chain picks what is on disk (an episode's still for its backdrop, the series
  poster for a season header). Thumbs and logos are never stored, so they are absent. `DownloadedArtworkInterceptor`
  answers a reference from its file before anything loads (`DownloadedMediaProvider.artworkFile` →
  `ItemEntityMapper.storedArtworkFile`, read again at load time, signed in or not; every copy of the image is
  tried, the item's own first, and the first still on disk wins). This covers the Downloads rows
  and group headers, the detail page, and a foreign track's mini-player, Now Playing and media notification
  (they draw the row's item). A row mapped with no artwork of its server draws nothing rather than a wrong URL.
- Plays from disk. The detail page (or, for a track, the Downloads row) passes the owner to the player route (`Routes.Player.serverId`);
  `PlaybackSourceResolver.isForeign` answers from `LocalPlaybackResolver` or fails `NotFound`. It never
  streams, negotiates or falls back to the signed-in server. A foreign item that is not on disk fails
  rather than streaming from the wrong server.
- **Reports to no server, writes for its owner** (`PlaybackReporter`, `MusicReportTarget.ownerServerId`): no
  start, progress or stop report and no encoder kill — not even inside a SyncPlay group — since the signed-in
  server does not hold the item. Progress ticks, the stop's position and played-at-end go through
  `UserDataRepository.writeForDownloadOwner` for the owner identity: `toBeSynced = true`, nothing published on
  the signed-in account's change feed, nothing pushed. A foreign track writes what an own downloaded track
  writes, and Now Playing's heart for a foreign track is written for its owner too and shows the owner's row
  (`NowPlayingViewModel`, both layouts). No download row (deleted mid-play), no write: the refusal is logged, and the source naming no owner
  writes nothing. A play opened before a switch writes nothing after it (`ReportSessionGuard`, opened for
  foreign plays too); the switch's stop hook writes the final position first.
- **Synced by its owner:** the pending drain is keyed by the active `(serverId, userId)`, so the owner's rows
  wait through every other account's drains and 404-abandons, and `UserDataSyncTrigger` drains them on the switch
  to the owner while online (most-recent-wins). `UserDataSyncer`, the one sender, only ever sends the
  signed-in account's rows. The push sends only the fields this device changed
  (`UserDataEntity.dirtyFields`) and takes the rest from the server, so a heart tapped on a copy older than a
  web watch leaves the film watched, and a heart tapped there is pushed even if the owner played the item
  elsewhere since (`lastPlayedDate` outranks only the played state and position, weighed against when this
  device wrote each, `playedChangedAt` and `playStateChangedAt`). Removing the owner's account, forgetting its server, and deleting
  its downloads drop synced `user_data` only: a pending row waits for that account to sign in again.
- The player titles it from cached metadata and does not ask the signed-in server for segments, up-next or
  the item. A foreign music track plays as a one-track queue.
- **Refused while casting:** `PlaybackSessionController` answers `SessionOpenResult.NotCastable` before
  anything is prepared, and the player shows "This download belongs to another server, which the TV can't
  play from. Disconnect from the TV to play it on this device." Playing it locally around a live cast
  session was not attempted.
- The queue holds a foreign unfinished row (`DownloadSessionTrigger`, see server-scoping.md) and resumes it
  when its account is active again; `DownloadedMetadataRefresher` refreshes the new server's downloads right
  after a switch while online, and waits for the connection when offline.

## The confirm-and-stop step

While `ActivePlayback.current()` is non-null (video owned by the handover, an unparked playing music queue,
or a film casting with no screen open), every surface that would leave the account asks first through the one
`StopAndSwitchDialog` in `:core:ui`: the switcher, the saved-accounts screen, and the sign-in screen (password
and Quick Connect). The body names the outgoing user and server, whose place is saved there, and the playing
title when known. A Quick Connect sign-in names the *server* in the title (the approving user is unknown
until approval). A sign-in as the account already active does not ask. Declining switches nothing and leaves
playback and the session alone; only the confirm calls `switchTo` / completes the sign-in.

## Saved tabs dropped on switch

`navigateClearingBackStack` clears the back stack **and** the saved back stack of every `TopLevelTab`
(`clearBackStack(tab.route)`), because a popped stack is not a saved one and a tab tapped after the switch
would restore the previous account's screens and view models. It is used at both ends of the auth flow and
after every switch.

## Server endpoints used

- `GET /Users/Me` with the held token on a throwaway client (the pre-switch token check;
  `JellyfinApiFacade.getCurrentUserWith`).
- Sign-in as a different account reuses the auth endpoints in [auth.md](auth.md), through `authClient`.
- Stop reports for the outgoing account, through the playback hook, while its token is still valid.
- The session-ended report is **not** sent on a switch or on sign-in over an account.
- Nothing else is new; no Jellyboost-only route is involved, so stock Jellyfin is unaffected.

## Offline behavior

A switch needs no connection: the token check treats an unreachable server as transient, and the rest is
local (credential store, Room, client re-point). Saved lists read Room and the credential ids only. A
refused-token result needs a reachable server to be known. Downloads of any saved server stay playable
offline. A foreign unfinished download waits for its server.

## Accessibility

- Each saved account / switcher account is one merged, spoken sentence naming its server; the saved-server
  card carries its actions on the focused node.
- A switch in flight, a refusal and a failure are live regions (the switching `AccountChip` has its own);
  the Forget and stop dialogs are checked as windows.
- Verified at fontScale 2.0, compact and wide, in the instrumented suite below.
- **Known debt:** `:feature:auth` left the a11y scaffolding allowlist when this suite landed, but the suite
  covers only the saved-server cards, the saved-accounts screen and the Forget dialog. Login (error and
  progress states, the public-user picker, the password field) and Quick Connect have no ATF case yet
  (STATUS.md).

## Test coverage

Each claim and the test that pins it:

| claim | test |
|---|---|
| slots are independent; the same user on two servers; `held` is ids only; sign-out keeps other slots | `CredentialSlotsTest` (`slotsAreIndependent`, `sameUserTwoServers`, `heldIsIdsOnly`, `clearActiveKeepsOtherSlots`) |
| a single-slot token migrates; a bad pointer is rejected; `toString` redacts | `CredentialSlotsTest` (`migratesSingleSlot`, `unparseablePointer`, `toStringRedacts`); `forgetActive`/`forgetOther`/`forgetServer` for removal |
| held token switches; hooks run without ending the session; outgoing cache forgotten | `SessionRepositorySwitchTest` (`switchActivatesTheHeldAccount`, `switchRunsHooksWithoutEndingTheSession`, `switchForgetsTheOutgoingCache`) |
| invalidate before purge | `SessionRepositorySwitchTest.switchInvalidatesBeforePurging`, `SessionRepositoryTest.signOutInvalidatesBeforePurging` |
| token check: another user's token refused, no token, refused token dropped, unreachable still switches | `tokenOfAnotherUserIsRefused`, `switchWithoutTokenNeedsSignIn`, `refusedTokenIsForgotten`, `unreachableServerStillSwitches` |
| generation: a round trip mints a fresh identity | `roundTripMintsAFreshIdentity`; `UserDataSenderTest` (a push answered after a switch away and back does not clear the pending flag) |
| restore serialisation, double tap, self switch, notice only when it happens | `aRestoreCannotOverwriteASwitch`, `doubleTapSignsOutOnce`, `doubleTapSwitchesOnce`, `switchToSelfIsANoOp`, `switchIsAnnouncedOnlyWhenItHappens`; `AccountSwitchNoticeViewModelTest` |
| per-hook budget, a hung hook cannot starve the others or hold the sign-out | `SessionRepositoryTest` (`signOutGivesUpOnAHangingHook`, `aHangingHookCannotStarveTheOthers`, `signOutSurvivesHookFailure`, `signOutHooksRunBeforeRevocation`, `signOutSurvivesCallerCancellation`) |
| sign-in over an account keeps the outgoing token | `SessionRepositorySwitchTest` (`leaveForSignInKeepsTheOutgoingToken`, `leaveForSignInAsSelfIsANoOp`) |
| the pre-auth client leaves the session client alone | `ApiClientProviderTest` (pointing the sign-in client at another server leaves the session client and its identity alone) |
| the probe's guard | `ApiClientProviderTest` (an address change for a session the client no longer carries is refused); `ServerReachabilityProbeTest` |
| the playback stop (video, parked music, detached cast) | `PlaybackStopSignOutHookTest`, `CastSessionLeaveTest`, `PlaybackSessionControllerTest` (a leave whose stop report is cut short still stops the film), `MusicPlaybackControllerTest` |
| reports refused once the session changed | `PlaybackReporterTest`, `PlaybackReporterMusicTest` |
| foreign downloads: disk only, no report, not on disk fails | `PlaybackSourceResolverTest` (three cases), `PlaybackReporterTest`, `PlaybackReporterMusicTest`, `MusicStreamResolverTest` |
| foreign watch state: written for the downloader, refused with no download row, seeded from the blob, never pushed; survives other accounts' drains and is pushed by its own | `PlaybackReporterTest` and `PlaybackReporterMusicTest` (…writes for the account that downloaded it, SyncPlay, refusal, late tick after a switch), `DownloadOwnerWriteTest`, `DownloadOwnerUserDataSqlTest` (join, drain filter, both synced-row deletes) |
| foreign download refused while casting | `PlaybackSessionControllerTest` (…asked for while casting is refused before anything is prepared) |
| confirm-and-stop on every surface; declining switches nothing | `AccountSwitcherViewModelTest`, `SavedAccountsViewModelTest`, `LoginViewModelTest` (`signInOverPlaybackAsksFirst`, `signInOverPlaybackDeclined`, `quickConnectOverPlaybackAsksFirst`) |
| refused token lands on sign-in with the username prefilled | `AccountSwitcherViewModelTest`, `SavedAccountsViewModelTest`, `LoginViewModelTest` (`prefilledUserNameSeedsTheField`), `SignInAsViewModelTest` |
| sign-in on a saved server re-checks it live; an outdated or replaced server never reaches Login; a stored version below 12.0 still restores and switches | `SignInAsViewModelTest`, instrumented `SignInAsA11yTest`; `SessionRepositoryTest.restoresDespiteAnOutdatedStoredVersion`, `SessionRepositorySwitchTest.outdatedStoredVersionStillSwitches` |
| saved servers: ordering, forget rules, downloads kept or deleted | `SavedAccountsRepositoryTest`, `SavedServersViewModelTest`, `SavedServerTest` |
| Downloads provenance and "Waiting for" | `DownloadsViewModelTest`, `DownloadSpeedTrackerTest`, `DownloadProgressRatchetTest`, `NotificationProgressTest` |
| foreign row opens its detail page; tracks and own rows play | `DownloadedRowTapTest`, `ItemRouteTest` |
| foreign detail page: owner's rows and user data, no server action, watched/favourite for the owner, foreign Play, delete-dialog server name | `ItemDetailForeignTest`, `OfflineOwnedByTest`, instrumented `ForeignDetailActionsTest` |
| foreign artwork from stored files, never a signed-in server URL | `StoredArtworkTest`, `DownloadedArtworkTest`, `DownloadedArtworkInterceptorTest`, `DownloadRepositoryImplTest` |
| metadata refresh after a switch | `DownloadedMetadataRefresherTest` |
| saved tabs dropped on switch | instrumented `SwitchClearsSavedTabsTest` |
| a11y, fontScale 2.0, compact and wide, live regions, one sentence per row | instrumented `SavedAccountsA11yTest`, `AccountSwitcherA11yTest`; `AccountChipSpeechTest`; the Account page rows ride `SettingsCategoryPagesA11yTest` |
| schema v16, v17 (`user_data.dirtyFields`), v18 (`user_data.playStateChangedAt`), v19 (`playedChangedAt`, `favoriteChangedAt`) | `SchemaMigrationTest` |

The instrumented tests are not part of `/verify`, and the test tablet's OEM ROM refuses test APKs, so they
run only where a device accepts them.

## Known limits and owed device walks

- **Device walk owed** (STATUS.md): switch while a film casts with the player closed (the TV stops, no
  report under the new account); switch from Saved accounts and sign in over an account while music plays
  (both ask); tap Libraries after a switch (a fresh screen); the full M14 DoD of a second server added and
  switched both ways on test-server.
- The `:feature:auth` a11y debt above.
- The post-switch notice has no avatar, and the Settings identity row shows the initial only: the session
  state carries no image tag.
- New strings are translated for fr/de/es/it; other locales carry the English text until the translation
  pass.
- A foreign download cannot be played locally around a live cast session; it is refused.
- A foreign series or season page offers no watched or favourite: no download row names an account for it.
- A foreign download's watch state reaches its server only when the account that downloaded it is the active
  one and online; until then the owner's server and other clients do not see it.
- A foreign page shows what the owner's downloads cached: a season poster, a series backdrop, thumbs, logos and
  cast headshots are not stored with a download, so the fallbacks above stand in or the slot is empty. A
  foreign series/season page lists only that server's downloaded seasons and episodes.
- The throwaway token check costs one OkHttp instance per switch.
