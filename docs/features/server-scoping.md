# Server scoping (M14 track 1 backend)

More than one server, and more than one account, can have left data on the device. This is the
backend that keeps them apart. It has no screen of its own; the switching UI
([account-switching.md](account-switching.md)) builds on it.

## Why a server id is in the keys

A Jellyfin item id is derived from the item's type and path. Two servers that mount the same library
at the same path hand out the **same** ids, so a bare item id cannot be a primary key once two servers
are involved. User ids are random and do name their server.

## Schema v14

| Table | Key | Owner columns |
|---|---|---|
| `items` | `(id, serverId)` | `serverId` |
| `library_views` | `(id, serverId, userId)` | `serverId`, `userId` |
| `downloads` | `(itemId, serverId)` | `serverId` (+ the existing `userId`) |
| `download_files` | `id` | `serverId`; composite foreign key to `downloads`, cascading on delete and update |
| `user_data` | `(itemId, userId)` | `serverId`, as a filter column |

`id` leads each composite key so the planner keeps using the relation indices (`seriesId`, `albumId`,
…) rather than walking one server's rows through the primary key. The two `items` list indices lead
with `serverId`.

The bump is a Room auto-migration: Room rebuilds the four re-keyed tables. Every new column is
`NOT NULL` with `DatabaseConstants.LEGACY_OWNER` as its SQL default.

Room's `@Relation` joins on one column, so `DownloadWithFiles.files` is matched on `itemId` alone;
every `DownloadDao` query returning it passes the result through `ownFilesOnly()`.

## Rows written before v14

A migrated row carries the placeholder owner, which matches no server: nothing drains, fetches or
refreshes it. `ServerScopeDao.claimLegacyRows(serverId, userId)` places such rows, and
`LegacyRowClaimer` runs it from both `SessionRepository.restoreSession` and the sign-in path, before
the session is published:

1. Pending user data and downloads go to the server of the `users` row that wrote them (user rows
   survive sign-out), whoever is signed in now.
2. A download that belongs to another server takes its cached item with it, and the series, season,
   album and artist rows it opens through — unless one of the session's own downloads needs the same
   parent.
3. Everything left goes to the session being established.

A failure is only logged and the session still comes up: unclaimed rows stay held until the next
session establishment runs the claim again. That later run has to converge over whatever the session
wrote in between under its own id, so each re-homing statement is preceded by one that settles a key
held twice: an unclaimed download and its rich item row win over a re-queued twin and a browse-cache
row; in every other pairing the session's newer row stands.

## Identity

`SessionIdentity(serverId, userId)` is one account on one server. `ApiClientProvider.sessionIdentity`
records whose credentials the client is carrying, written by the same call that points it.
`SessionGate.activeIdentity()` / `currentIdentity()` answer with an identity only when the client is
configured **and** carries the identity the session state names.

The rule every scoped path follows: capture the identity before the request, and check it is still
current before acting on the answer.

| Path | Scope | On a mismatch |
|---|---|---|
| Pending user-data drain (`UserDataSyncer`) | `getPendingSync(serverId, userId)` | drain stops; the row is not pushed, adopted or abandoned; worker retries |
| Local-first write (`UserDataRepositoryImpl`) | row stamped with the active server | push skipped, flag kept, drain scheduled |
| Another server's download's watch state (`UserDataRepository.writeForDownloadOwner`) | the account its download row names, read in the write's transaction; local only, pending until that account's drain | no download row: refused, nothing written |
| Browse-cache write-through (`BrowseCacheWriter`) | identity captured by `OnlineJellyfinRepository` before the fetch | write dropped |
| Offline reads (`OfflineJellyfinRepository`) | active server, active account | nothing is read with no session |
| Another server's download page (`OfflineJellyfinRepository.ownedBy`, via `JellyfinRepository.LocalCopies`) | the route's owner server; each item's downloader's `user_data`, else the blob | lists needing an account answer empty |
| Enqueue (`DownloadEnqueuer`) | rows stamped with the enqueueing identity | `Unauthorized`, nothing written |
| Download queue (`DownloadQueue`) | `nextRunnable(serverId)` | transfer stops, row back to `QUEUED`, no attempt spent |
| Metadata refresh, subtitle top-up | active server's rows | nothing stored |
| Delete cascade (`DownloadDeleter`) | `(serverId, itemId)`; orphan prune per server | — |
| Sign-out hygiene | outgoing server's `BROWSE_CACHE`, outgoing user's synced `user_data` | — |
| Sign-out "delete downloads too" | `ownedBy(serverId, userId)` | — |

Device-wide on purpose: the Downloads tab list, the queue order and reorder, directory names under
the storage root, the orphan sweep, browse-cache age and size eviction, and requeueing interrupted
rows at worker start.

## Images (M15 wave 1)

### Cache keys

The one Coil loader (`JellyboostApplication.newImageLoader`) files every `http(s)` image under the
account that loaded it: `AccountScopedImageCacheInterceptor` (`:app`, first interceptor) adds a
`jellyboost.account` memory-cache key extra and prefixes the disk-cache key with
`<serverId>/<userId>|`. A Jellyboost server can answer one URL with per-user artwork, so after a
switch the incoming account never draws the outgoing one's translated art from either cache.

- The scope is the server and user id only, never `SessionIdentity.generation`: one account's keys
  are identical across sessions and restarts, so its hit rate is unchanged. Two accounts on one
  server each hold their own copy.
- A caller's explicit disk key (the trickplay tiles' token-stripped key) is scoped, not replaced by
  the URL. With no session (the sign-in screens) and for non-network data (a stored download file)
  the request is untouched. Every surface loads through this loader — cards, heroes, rows, the
  mini-player, the media notification and lock screen (`ImageLoaderBitmapLoader`), trickplay.
- Upgrading drops the URL-keyed entries written before it once (they age out of the 256 MB LRU).

Other in-memory caches were audited for item-id-only keys: the download metadata and season
artwork memos are keyed by `(serverId, itemId)` + `revisedAt`; the rest (`knownUserData`,
`favoriteOverrides`, `lyricsByTrackId`, `downloadStates`, the SyncPlay queue items, the download
speed/ratchet maps) are `ViewModel`-scoped, and a switch drops every tab's back stack. No
process-wide cache is keyed by item id alone.

### Every image URL carries the DTO's tag

`SdkImageUrlFactory` returns no URL without a tag. Every builder and what it passes:

| Builder | Images and tags |
|---|---|
| `ItemMapper` (every card, hero, row, search result, home row, music, people, the player title art, cast metadata, the SyncPlay queue, up-next) | primary: own `ImageTags.Primary` → album `AlbumPrimaryImageTag` → series `SeriesPrimaryImageTag` → parent `ParentPrimaryImageTag`; backdrop: own `BackdropImageTags[0]` → `ParentBackdropImageTags[0]`; thumb: own → `SeriesThumbImageTag` → `ParentThumbImageTag`; an episode's still: own `ImageTags.Primary` only; logo: own → `ParentLogoImageTag`; a person's headshot: `BaseItemPerson.PrimaryImageTag` |
| `ItemEntityMapper` (offline) | items: the blob through `ItemMapper`; the series/album fallback cards: `SeriesPrimaryImageTag`/`SeriesThumbImageTag`, `AlbumPrimaryImageTag`; library tiles: the stored own primary/thumb tags. A row of a server other than the signed-in one gets no server URL: a `jellyboost-artwork://` reference to its own stored file where one exists, nothing elsewhere (see [account-switching.md](account-switching.md#foreign-downloads)) |
| `DownloadFilePlanner` (stored artwork) | own primary, own first backdrop, `SeriesPrimaryImageTag`, a track's `AlbumPrimaryImageTag`; refreshed on tag change (see [downloads.md](downloads.md)) |
| `SavedServer.avatarUrlOf`, `publicUserAvatarUrl` (`LoginViewModel`) (user avatars) | the user's `PrimaryImageTag`; no URL without one |

Tag-less on purpose, because the DTO has no tag for them:

- **Trickplay tiles** (online and downloaded): `TrickplayInfo` carries no tag; the URL is keyed by
  item, width and tile index.
- **The post-switch notice and the Settings identity row** draw no avatar (an initial): the session
  state carries no image tag, so no URL is built.
- The **video** media notification sets no artwork at all; the music one uses the track's tagged
  `primaryImageUrl`.

## Held downloads

A queued row of a server other than the signed-in one is never picked: it keeps its status, its
queue position and its attempt count. `DownloadSessionTrigger` reacts to each new identity — it
restarts the worker when that identity has queued rows and stops a transfer that belongs to another
server.

## Built on this

The multi-slot credential store, the switch operation, the switching surfaces, the "Waiting for
<server>" state, the provenance label and playing another server's download are in
[account-switching.md](account-switching.md).

## Tests

- `ServerScopeMigrationTest` runs the generated 13 → 14 migration and the real
  `ServerScopeDao.claimLegacyRows` (its statements executed over JDBC) against a real SQLite
  (`JdbcSqlite`, `org.xerial:sqlite-jdbc`, test-only), including a claim that follows a failed one.
- `DownloadWithFilesTest` pins `ownFilesOnly()` and that each `DownloadDao` read goes through it.
- `SchemaMigrationTest` pins the v14 columns, defaults and indices.
- `SessionGateTest`, `SessionRepositoryTest`, `AuthRepositoryTest` cover the identity check, the
  scoped sign-out and the claim ordering.
- Two-server isolation: `UserDataSyncerTest`, `UserDataSyncTriggerTest`, `UserDataRepositoryImplTest`,
  `BrowseCacheWriterTest`, `OfflineJellyfinRepositoryTest`, `OnlineJellyfinRepositoryTest`,
  `DownloadQueueServerScopeTest`, `DownloadSessionTriggerTest`, and the enqueuer, deleter, refresher,
  top-up, repository and media-provider suites under `data/downloads`.
- Images: `AccountScopedImageCacheInterceptorTest` (`:app`: two accounts never share an entry, one
  account's keys stable across sessions, an explicit key scoped not replaced, no session and stored
  files untouched, the fetched URL unchanged); `TranslatedImagesStockServerTest` (`:data`: the real
  `SdkImageUrlFactory` builds the stock `/Items/…/Images/…?tag=` route with each DTO's own tag);
  `ItemMapperTest` (album and parent-logo fallbacks, a changed tag is a changed URL for every
  inherited image); `DownloadedArtworkRefreshTest`.
