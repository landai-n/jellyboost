# Feature: User data (watched / favourite / resume) — M4

Every watched, favourite and resume-position write in the app goes through one local-first path.
This is the piece that makes the online/offline UI feel like one product: a toggle is durable and
on screen before the network is involved at all, and it works identically with no network.

## The contract

`UserDataRepository` (`:data`, `dev.jellyboost.data.userdata`) does the same three things for
every operation, in this order (docs/PLAN.md, "Data layer"; the single sender is a divergence logged in
`DECISIONS.md`, 2026-12-14 "One sender for user data"):

1. **Upsert Room** — in one transaction: `UserDataEntity` with `toBeSynced = true`, a fresh `updatedAt`,
   the field it changed added to `dirtyFields` and that field's write stamp set.
2. **Publish** on `UserDataEventBus` — every list ViewModel patches its items in place.
3. **Signal the sender** — `UserDataSyncer.requestSync`, which sends what the signed-in account owes at
   once when online (see "One sender" below).

A write never talks to a server. Steps 1–2 are the contract; what the sender does with the row is its
business. Consequently the returned `AppResult` describes the **local** write: `Success` means the change
is durable and visible, whether or not the server has heard about it. A failed push is a logged warning
plus a scheduled retry, never a failed operation.

`AppResult.Failure` therefore only happens when the change could not be recorded at all:

| Failure | Cause |
|---|---|
| `AppError.Unauthorized` | No signed-in session, so there is no `userId` to key the row on |
| `AppError.NotFound` | The item id is not a UUID |
| `AppError.Storage` | The Room write itself failed |

## Operations and the calls behind them

| Operation | Local effect | Server call, when the sender pushes the field |
|---|---|---|
| `setPlayed(itemId, played)` | `played`, clears the resume position and stamps `lastPlayedDate` when marking watched | `playStateApi.markPlayedItem` / `markUnplayedItem`, then the full state |
| `setFavorite(itemId, favorite)` | `isFavorite` | `userLibraryApi.markFavoriteItem` / `unmarkFavoriteItem`, then the full state |
| `setPosition(itemId, ticks)` | `playbackPositionTicks`, `lastPlayedDate` | `itemsApi.updateItemUserData` with the item's **full** desired state |

The plan specifies `updateItemUserData` for all three; using the dedicated endpoints for played and
favourite is logged in `DECISIONS.md` (2026-07-28). Every push ends with the full state
(`pushUserData`), the fields not being pushed carrying the server's own values.

## The offline push gate (M9)

`UserDataSyncer.requestSync` checks `ConnectionStateProvider` first. When `state.value.isOnline` is
`false` nothing is sent and nothing is scheduled: the row is already pending.

Why: `PlaybackReporter` calls `setPosition` every five seconds, so an offline session fired one
request that could only fail — plus a `Timber.w` stack — per tick (STATUS.md, "Known issues": *while
offline, `UserDataRepositoryImpl` still attempts one doomed push per position tick*). The request
bought nothing, because the row is left pending either way.

The offline path deliberately also skips `syncScheduler.enqueue()`. That is not a gap:
`UserDataSyncTrigger` already drains **every** pending row on each `OFFLINE → ONLINE` edge and at app
start, so a per-write enqueue while offline is redundant work whose only effect is to re-schedule the
same drain a few hundred times during a film.

What does **not** change: steps 1 and 2, so the Room row (`toBeSynced = true`) and the `UserDataChange`
event are identical online and offline, and the return value, still `AppResult.Success`. A skipped push is
no more a failure than a failed one — the contract above is unconditional. `UserDataSenderTest` pins the
gate; every other sender test runs online.

Marking watched clears the resume position locally because the server does the same — not
mirroring it would leave a progress bar on a watched card until the next sync overwrote it.

## Reads refresh the mirror — the other half of the contract

`setPosition` sends the item's **full** desired state (position, played, favourite,
`lastPlayedDate`), because `POST /UserItems/{id}/UserData` merges what it is given and a partial DTO
would risk resetting the rest. That is only safe if the local row it is built from is honest.

It was not. Rows were written *only* by local writes, so a row went stale the moment the same user
changed the item from another client, and the next five seconds of playback pushed the stale state
back — an item unwatched in jellyfin-web came back watched (STATUS.md, "Known issues").

So the read path now maintains the mirror too. `BrowseCacheWriter.writeItems` — which every
successful `OnlineJellyfinRepository` read already funnels through — adopts each DTO's `userData`
block into `user_data`:

| Local row | What a server read does |
|---|---|
| absent | creates it from `dto.userData` |
| `toBeSynced = false` | overwrites it — **the server is authoritative** |
| `toBeSynced = true` | **nothing at all** — the pending local write wins until it drains |
| any, but `dto.userData == null` | nothing — silence is not "unwatched, not favourite" |
| any, but signed out | nothing — there is no `userId` to key rows on |

The pending case is the whole subtlety: that row is the only copy of a change the server has not
seen, and reconciling the two versions is most-recent-wins in `UserDataSyncWorker` (M8), not a cache
write's business.

Timestamps when adopting server state (`UserItemDataDto.toEntity`):

- `lastPlayedDate` — the server's value **verbatim**, `null` included. It is the *server* half of
  most-recent-wins; inventing one from the read time would make an unplayed item look freshly
  watched.
- `updatedAt` — the moment this device learned the server's state. It is the *local* half, and it
  only ever decides anything for a `toBeSynced = true` row, which a refresh never produces (the
  worker's work list is `toBeSynced = 1`, and any later local write re-stamps it from the clock).
  So it records when the mirror was refreshed without ever claiming the local row is newer than the
  server's.
- `toBeSynced` — always `false`: an adopted row is a copy of server state, not a debt the server
  owes.

The write path is untouched: `UserDataRepositoryImpl` is still local-first always. See
`DECISIONS.md`, 2026-07-28 "server reads refresh `user_data` rows that are not pending sync".

## Room: `user_data` (schema v2)

Composite primary key `(itemId, userId)` — multi-user ready without a separate scoping mechanism.
Since schema v14 each row also carries its `serverId`: not part of the key (a user id already names
its server), but the filter the pending drain reads by — see [`server-scoping.md`](server-scoping.md).

| Column | Notes |
|---|---|
| `itemId`, `userId` | UUID, composite pk |
| `played`, `isFavorite` | |
| `playbackPositionTicks` | Jellyfin ticks |
| `lastPlayedDate` | Epoch millis, nullable |
| `toBeSynced` | Indexed; `true` while the server has not accepted this row |
| `updatedAt` | Epoch millis; the local half of most-recent-wins |

`Instant` columns are stored as **epoch milliseconds**, not ISO-8601 text, because the sync path
compares timestamps in SQL and `Instant.toString()` is not lexicographically ordered
(`…T10:00:00.500Z` sorts before `…T10:00:00Z`). `InstantConverter` owns that mapping.

v1 → v2 is a Room `@AutoMigration`: the change adds a table and touches nothing existing. As with
every other entity in `:core:database`, there is **no token column** anywhere — tokens live only in
`SecureCredentialStore`.

`UserDataDao.clearPendingSync` is guarded on the timestamp
(`WHERE … AND updatedAt <= :syncedAt`): if the user toggled the same item again while the push was
in flight, the newer row keeps its flag instead of being declared synced.

`UserDataDao.getPendingSyncIds` + `upsertAll` are the pair the read refresh below uses: ask which of
a page's items still owe the server a write, then batch-write the rest. The filtering itself lives
in `BrowseCacheWriter` rather than in a `@Transaction` DAO method, for the same reason the
download-demotion rule does — so it is JVM-unit-testable instead of device-only.

### Sign-out keeps what the server has never seen

`SessionRepository.signOut` calls `UserDataDao.deleteSynced(userId)` before publishing
`SessionState.LoggedOut` (audit HYG-2 — until then the method had zero callers and an account's rows
outlived it indefinitely on a shared device). The line it draws is the one the DAO already
documented: a **synced** row is pure cache, a copy of state the server holds, and goes; a
`toBeSynced` row is the only copy of a change the server has never accepted, and **stays**. That is
not leniency, it is the plan's local-first promise — a favourite toggled on a train is not lost by
signing out at the station, and the drain pushes it when the same account signs back in. The M7
download-delete cascade draws the same line per item with `DownloadDao.deleteSyncedUserData`.

## `UserDataEventBus` — patch first, and never refetch for the patch's own sake

A `@Singleton` `SharedFlow<UserDataChange>` (`itemId` + the new `UserData`), replay-free and
buffered so publishing never suspends. It is the Swiftfin pattern the plan adopts: marking an
episode watched on its detail page updates the home rows behind it with **no request at all**.

Collectors today:

- `HomeViewModel` → `HomeUiState.withUserData(...)` patches *Continue watching*, *Next up* and
  every *Latest* row. Rows that do not contain the item are returned unchanged, so Compose skips
  them.
- `ItemDetailViewModel` → `ItemDetailUiState.withUserData(...)` patches the item itself plus the
  seasons, episodes, next-up and similar rows. This is also how the detail page's own toggles
  reflect optimistically — the button flips from the local write, not from a round-trip.

Replay is deliberately off: a screen that loads after a toggle reads the current value from its own
request, and a replayed stale change would fight with it.

### What a patch cannot do — and what home does about it

A patch rewrites the `userData` of a card **that is already on screen, under that exact id**. Three
things fall outside that, and all three were visible as "changing watched state doesn't update the
home screen":

| Case | Why the patch misses it |
|---|---|
| Marking a movie watched | The card should *leave* *Continue watching*, not restyle |
| Marking an episode watched | *Next up* should advance to the **next** episode — an item the screen has never seen |
| *Mark watched* on a series/season page | The change is published under the **container's** id, which no episode card matches |

`HomeViewModel` answers these in two layers (`docs/features/home.md` has the screen-side detail):

1. **Instantly, with no request.** `withUserData` treats *Continue watching* and *Next up* as rows
   of unfinished items: a change that says `played` evicts the item rather than patching it. This
   is the first case, and it works offline, where nothing else can.
2. **Once the server holds it**, a debounced (1.5 s) silent re-fetch of just those two rows —
   `getResumeItems()` + `getNextUp()`, online only, no spinner, no error state, *Latest* untouched
   because "recently added" is not a function of what was watched. It is triggered by
   `UserDataEventBus.synced`, which the sender publishes after a run that settled a played state, never by
   the local write: a batch is still being sent when its last write lands. This covers the other two cases
   and un-marking, and one pass covers a whole season's worth of writes.

This is a deliberate softening of "patch, **never** refetch" (DECISIONS.md, 2026-07-29): the patch
is still the only thing the user waits for, and the refetch exists solely for row *membership*,
which is a server-side question. Two rules keep it honest:

- **The read must not undo the write.** `UserDataRepositoryImpl` publishes *before* the sender pushes,
  so a refetch can overtake its own write — and a push that failed is queued for `UserDataSyncWorker`
  and may stay pending for a while. The ViewModel therefore keeps the last value it published per
  item and re-applies it on top of whatever comes back (`HomeUiState.mergeLocalUserData`), which is
  the same rule `StaleUserDataRegressionTest` pins in `:data`: a server read is authoritative
  unless a local write is still waiting.
- **Only `played`, or a first position the resume rows do not show, triggers it.** Settled positions
  of an item the resume rows already show, or already asked about since the last full load, do not, even though they reorder
  *Continue watching*: `PlaybackReporter` writes one every five seconds, so a position-triggered refresh
  would be a poll for the length of a film. The first one of an item the resume rows do not show (*Latest* or *Next up* may) does, once, which is
  how a film started from a detail page joins *Continue watching*. A finished item is marked played by
  that same reporter, so returning from the player still corrects the row.

## `UserDataSyncWorker` — real since M8

The milestone list said M4 delivers "local-first writes + EventBus; **sync worker stubbed**". M8
filled in the drain; everything around the worker was already real and is unchanged —
`NetworkType.CONNECTED`, exponential backoff from 30 s, `enqueueUniqueWork(KEEP)` under the name
`user-data-sync` for a failed run (the worker drains whatever is pending when it runs, so a burst of
failed toggles must not push the one scheduled run further out), and `UserDataDao.getPendingSync(serverId, userId)`
for the identity the worker was handed by `SessionGate.activeIdentity()`. A drain stops, leaving the
row untouched, the moment the client is no longer signed in as that identity.

`UserDataSyncTrigger`'s drains (app start, back online, account switch while online) are a second unique work,
`user-data-sync-trigger` (`Drain.TRIGGERED`, `REPLACE`, network constraint), so a backoff drain parked by an
earlier outage never holds them up: each trigger starts a fresh drain with a fresh backoff, replacing a triggered
one still waiting. Both are the same `UserDataSyncWorker` running the same `sync()`, whose mutex makes two at
once safe.

The worker itself is a two-way mapping, the same for both drains: a drained or empty queue, or a session switch
(`IDENTITY_CHANGED`: the switch's own trigger drains the account now signed in) → `Result.success()`; a failed
run (`RETRY`, no session yet, or an unexpected throwable) → `Result.retry()`, with that drain's own exponential
backoff from 30 s. No session retries rather than succeeding: `SessionGate.activeIdentity()` has already tried to
restore it, so what is left is a restore that failed, perhaps for a moment, and the trigger does not fire again
for the same session. Never `Result.failure()`. The rule lives in **`UserDataSyncer`**, which runs on the JVM and is where
most-recent-wins is actually decided.

### One sender

`UserDataSyncer` (`@Singleton`) is the only code that sends user data to a server. It has two entry
points and one `Mutex` around both:

- `requestSync()`, called by every write: online, it starts a run on the application scope (injected IO
  dispatcher), or — when a run is already going — marks it to run once more when it finishes. A burst of
  writes is one run plus at most one more, never a queue of pushes each holding its own snapshot.
- `sync(identity)`, called by `UserDataSyncWorker` for the offline, background and retry cases.

The worker and an in-app run therefore never send at the same time, and a write landing while a run is
out is picked up by the next one, read fresh. A run that stops on a failure, or because the session moved,
schedules the worker (`KEEP`, exponential backoff); so does a write made for an account the client is not
signed in as (a session not restored yet), since the worker waits for the session it drains.

### Most-recent-wins, per pending row

The server's `userData` is fetched (`GET /Users/{userId}/Items/{itemId}`) and compared against the
row. The decision is **per field** for a row that records what it changed (`dirtyFields`, schema v17):

| Field the row changed | Decision |
|---|---|
| favourite | **push**, whatever the server's `lastPlayedDate` says — that timestamp stamps playing, never favouriting |
| played / position, written here **after** the server's `lastPlayedDate` | **push** |
| played / position, written here **at or before** it (a tie goes to the server) | **adopt** the server's |
| played / position, server has no `lastPlayedDate` or no `userData` | **push** — a server that never played it cannot outrank a local change |
| anything the row did not change | **adopt** the server's |

"Written here" is the field's own write stamp: `playedChangedAt` (schema v19) for the played state,
`playStateChangedAt` (schema v18: any played or position write) for the position. Not `updatedAt`, which a
heart moves too — a heart tapped after a newer play on the web would make this device's older position look
newer and push it back over the web's — and not the local `lastPlayedDate`, which marking unwatched leaves
alone and a seed copies from the server. A row from before a stamp falls back to the next-best one, then to
`updatedAt`. When nothing the row changed wins, nothing is pushed and the server's values are written back
by the same settle as below.

A row written **before v17** (mask `0`) is decided whole, on its `updatedAt` against the server's
`lastPlayedDate`: **adopt** when the server's is at or after it, **push** otherwise. Both instants go through
`SdkDateTime`. A transport failure **keeps the flag** (the drain returns `Result.retry()`); a `404`
**abandons** the row (flag cleared, logged: the item is gone from the server).

A push sends the fields that won. Only those go through `markPlayedItem`/`markUnplayedItem` and the favourite
endpoints; then `updateItemUserData` carries the full state with the server's just-fetched values for every
other field (`mergedOver`), in that order (`markPlayedItem` clears the server's resume position, so the
position has to be asserted after it).

**The settle** is one statement, `UserDataDao.settleSent` (`UserDataSql.SETTLE_SENT`), given the row's mask
and stamps as the sender read them and the server's values. Per field: if its stamp is still the one read,
its bit leaves the mask, and when the server won it (or the row never changed it) the server's value is
written over it, `lastPlayedDate` travelling with the play state. A field whose stamp moved — written while
the request was out — keeps its newer value and stays owed, for the next run; the flag clears when the mask
reaches `0`. Nothing the server never received is ever marked sent: the stamps, not the values, say what
was read, so a heart, an unheart and a heart again while the first push is out stays owed though it is back
to the value sent. The screens are told only when a server value actually landed over a local one. A pre-v17
row is pushed whole and cleared with `clearPendingSync` (guarded on `updatedAt`), as every row was before.

**Request volume.** The server's state is fetched for a row unless every field it owes was written by its own
identity, online, while that identity was the active session, inside the current stretch, and no run has failed
on it (`OnlineStretch`). The stretch starts on each `OFFLINE → ONLINE` edge, on the first `ONLINE` a process
sees, on every change of the active session (another account, or the same one signed in again) and on any
transport failure; it belongs to the identity active when it started. A field written online moments before its
push can lose only to a play made elsewhere in that window, the old immediate push's blind spot. Anything
written offline, before the process started, before a failure, or for another account (a download owner's
write while someone else is signed in) is fetched first, so it never goes out blind over a later change made
elsewhere. An unfetched row never sends a field it does not owe: a heart is `markFavoriteItem`, a watched tap
`markPlayedItem` (which clears the server's resume position itself), and a position is an `UpdateItemUserData`
body carrying only `PlaybackPositionTicks` and `LastPlayedDate`. That relies on the stock server applying only
the fields a body carries (`UserDataManager.SaveUserData(User, BaseItem, UpdateUserItemDataDto, …)`, every
field behind `HasValue`, since 10.9) and on the SDK leaving null fields out of the body (`explicitNulls = false`,
pinned by `UserDataPushBodyTest`). A fetched row sends the full state, every field it did not win carrying the
server's own value. Steady playback is one request per tick, a heart or watched tap one request, a 40-item batch
marked watched 40.

**Failures** are classified.

| Failure | Effect |
|---|---|
| Transport (IO, timeout, refused connection), `401`, `502`, `503`, `504` (the server not there, as `DelegatingJellyfinRepository` also reads them), and `408`, `429` (this sender's own choice: a timed-out or throttled request says nothing about its item) | **stops the run**, every row kept, nothing counted; the online stretch starts again and the worker retries with backoff |
| `403` | counted against its row once another row of the same run went through. A run that ends with `403`s no accepted row vouched for (two in a row end it, or a lone `403` row) asks `GET /Users/Me`: allowed, they count; refused (`401`/`403`) or unanswered, nothing counts and the run stops. Refused rows go to the back of this process's later runs |
| Any other status (`500`, `400`, …), or an error outside the taxonomy | counted against its row (`user_data.syncFailures`, `syncFailingSince`), and the run **goes on**, ending `RETRY` |
| `404` | **abandons** the row (flag cleared, logged: the item is gone) |

A row rests only after three counted runs in a row **spanning at least 30 minutes** (`syncFailingSince`, schema
v21): runs then leave it, logged, until six hours have passed (`syncRetryAfter`) or it is written again (a write
starts the count afresh, as a settle does). Failures crowded into a short outage never park it. It is never
dropped: the change stays pending and on screen. A `404` abandons only for the identity the client is signed in
as, since the session is re-checked under the mutex before every request and again before acting on its answer. A cancellation
propagates, leaving the row owed. Only the signed-in identity's rows are sent; another
account's — a foreign download's owner — wait for that account's own session.

### When it runs

| Trigger | Owner |
|---|---|
| Every local write while **online** — sent at once, in-app | `UserDataSyncer.requestSync`, signalled by `UserDataRepositoryImpl` |
| An in-app run that failed or was cut short by a session change | `UserDataSyncer` schedules the worker |
| App start, when rows are already pending | `UserDataSyncTrigger` (M8) |
| Every transition back to `ConnectionState.ONLINE` | `UserDataSyncTrigger` (M8) |

The last two are what deliver M8's definition of done: on an airplane-mode session there is no failed
push to enqueue anything, and `NetworkType.CONNECTED` only re-runs work that was enqueued in the
first place. `UserDataSyncTrigger` collects `ConnectionStateProvider.state` on the application scope
— started from `JellyboostApplication.onCreate`, so it works with no screen showing — and guards
the enqueue on `countPendingSync() > 0`.

`WorkManagerUserDataSyncScheduler` swallows and logs an enqueue failure: losing the scheduled retry
must never break the run that triggered it — the row keeps `toBeSynced = true` and the next
successful run clears it.

The `:app` integration the worker needs (`HiltWorkerFactory` in a `Configuration.Provider`, the
WorkManager work-runtime and hilt-work dependencies, the default initialiser removed from the
manifest) has been in place since M0.

## Key classes

| Class | Module | Responsibility |
|---|---|---|
| `UserDataRepository` / `UserDataRepositoryImpl` | `:data` | The local-first write path; never sends |
| `UserDataEventBus` / `UserDataChange` | `:data` | App-wide broadcast of local changes |
| `UserDataSyncScheduler` / `WorkManagerUserDataSyncScheduler` | `:data` | Retry scheduling |
| `UserDataSyncWorker` | `:data` | Maps a drain onto a WorkManager result |
| `UserDataSyncer` / `SyncOutcome` | `:data` | The one sender: most-recent-wins per field, push, settle (M8; sole sender since 2026-12-14) |
| `UserDataSyncTrigger` | `:data` | Enqueues on app start and on reconnection (M8) |
| `UserDataEntity` / `UserDataDao` | `:core:database` | The `user_data` table |
| `InstantConverter` | `:core:database` | `Instant` ↔ epoch millis |
| `BrowseCacheWriter` | `:data` | Refreshes non-pending rows from every server read |

## Offline behaviour

The write path never requires a network. With no connectivity the Room row is written, the UI
patches, the sender sends nothing (M9 — see "The offline push gate"), the flag stays set, and the
drain runs on the next return to `ONLINE`. See
[`docs/features/offline-playback.md`](offline-playback.md) for the playback half of that loop.

## Verification

M4 DoD walked on the test tablet (2026-07-28): mark-watched sent
`POST /UserPlayedItems/{id}`, jellyfin-web-visible (`Played=True` server-side), and the
home card patched via the event bus with zero network requests; favorite toggle
round-tripped `POST`/`DELETE /UserFavoriteItems/{id}` with server state confirmed both
ways. All test toggles were reverted.
