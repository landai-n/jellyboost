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
| Browse-cache write-through (`BrowseCacheWriter`) | identity captured by `OnlineJellyfinRepository` before the fetch | write dropped |
| Offline reads (`OfflineJellyfinRepository`) | active server, active account | nothing is read with no session |
| Enqueue (`DownloadEnqueuer`) | rows stamped with the enqueueing identity | `Unauthorized`, nothing written |
| Download queue (`DownloadQueue`) | `nextRunnable(serverId)` | transfer stops, row back to `QUEUED`, no attempt spent |
| Metadata refresh, subtitle top-up | active server's rows | nothing stored |
| Delete cascade (`DownloadDeleter`) | `(serverId, itemId)`; orphan prune per server | — |
| Sign-out hygiene | outgoing server's `BROWSE_CACHE`, outgoing user's synced `user_data` | — |
| Sign-out "delete downloads too" | `ownedBy(serverId, userId)` | — |

Device-wide on purpose: the Downloads tab list, the queue order and reorder, directory names under
the storage root, the orphan sweep, browse-cache age and size eviction, and requeueing interrupted
rows at worker start.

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
