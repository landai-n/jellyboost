# M15 — Jellyboost parity: catch-up with the server and web forks

## Context
The owner now runs a Jellyfin server fork (`environments/jellyboost-server/server`, base
10.11.11, ~50 new `/Jellyboost/*` routes) and a web fork (`…/jellyboost-server/web`, ~12
user-facing features). The Android app calls none of it: everything goes through the stock
Kotlin SDK 1.8.12, there is no seam for custom endpoints, and the server version is only a
login label. This plan brings the app to viewer-side parity.

## Decisions already taken (user, 2026-12-11)
- **Stock Jellyfin compatibility is a gate** (governance rule 7). Every Jellyboost-only
  feature is capability-gated and absent (not broken) on a stock server.
  `scripts/check_stock_compat.py` — wired into `/verify`, the pre-commit hook and CI —
  fails on a fork-only route outside the seam package, a UI-layer import of the seam, or a
  route area with no `*StockServerTest.kt`. Each wave's device walk also runs on a stock
  server.
- **Backlog first.** No catch-up code lands until M11–M14 are closed and tagged.
- **Scope in:** Discover tab + home/search rows, Leaving soon / Keep it / Keep forever,
  Better version panel, Out of sync, per-user languages, missing seasons/episodes with
  Request, plain-language track pickers, seamless intro, trailer previews on touch.
- **Scope out:** all admin pages (grab queue, archive, prune/discover settings, services),
  login redesign, web themes/nav/service worker.
- **Request / Find it buttons mirror the server** (`canRequest`, 403 → hidden), like the web.

## Phase 0 — close the backlog (gate for everything below)
1. M11 SyncPlay: owed device DoD → tag `m11`.
2. M12 Chromecast: walks 1–9 → tag `m12`.
3. M13 Music: `docs/notes/music-m13-dod-walk.md`, incl. the never-verified audio
   `/Items/{id}/Download` → tag `m13`.
4. M14: build the unstarted tracks — 1 multi-server (server-scoping backend first),
   2 BoxSets, 3 chapter UI, 5 pinch-zoom/swipe-seek — plus track 6's three owed checks →
   tag `m14`. Track 1's server+user scoping is also what M15's per-user caches need.
   **Amended 2026-12-12 (DECISIONS):** track 1 is merged and walked; tracks 2, 3, 5 and
   track 6's checks move to after M15, and `m14` is tagged then. M15 starts now.
5. Other owed walks listed in STATUS (Up Next, episode rows, subtitle drift, cast caps,
   auto quality, batch selection) and doc drift (ARCHITECTURE M14 section, stale "Current
   milestone" headings, `/milestone` skill range, the `jellyboost-server` path wording).

**Device walks are mine** (user directive, 2026-12-11): I drive the adb-connected test
tablet myself — `installPlayDebug` (walks use the `play` flavor; the `oss` acquisition surfaces
need `installOssDebug`), check `lastUpdateTime` before diagnosing, wake the screen
for installs, verify gestures by `dumpsys` state rather than pixels, logcat + flinger/codec
counters for playback checks. Each walk ends with a pass/fail table in STATUS.
- SyncPlay's second client is jellyfin-web in the browser, driven by me.
- Walks that need hardware I cannot drive (a physical Cast receiver in the room) are
  reported as blocked with the exact remaining step, not skipped silently.

**M14 designs already exist on Claude Design** (multi-server and the other open tracks):
pull the saved canvases with DesignSync before implementing and build to them; no new
design round for M14.

Allowed in parallel with Phase 0 because it is not code: the M15 PLAN/DECISIONS entry and
the M15 Claude Design canvases (below).

## M15 governance
- `/diverge` entry "M15 Jellyboost parity approved (beyond plan v1 scope)"; M15 bullet in
  `docs/PLAN.md` (same shape as M11–M14: scope, gating, deferred list, DoD);
  detailed plan in `docs/notes/jellyboost-m15-plan.md`.
- New UI goes through Claude Design first (`/design`): Discover tab + title sheet,
  Leaving-soon row/panel + Keep forever, Better version panel, missing-episode rows,
  Languages settings, trailer preview. Compact and tablet/landscape variants each.
- Per wave: worktree subagents (opus for seam/player/Discover, sonnet for DTOs, mappers,
  tests), `/verify`, `/checkpoint`, `/adversarial-review`, `/document-feature`.

## Wave 0 — seam and capability gate (`:core:network`, `:data`)
- **`JellyboostApi` seam**: raw authenticated calls on a shared OkHttp client with
  `JellyfinAuthInterceptor` (pattern at `player/.../PlayerModule.kt:111`), URLs from
  `apiClient.createUrl` (as `SdkStreamUrlFactory.absoluteUrl`), kotlinx.serialization DTOs,
  `Accept: application/json; profile="CamelCase"` (what the web sends), errors through
  `runCatchingApi`/`toAppError` (`core/network/ApiCalls.kt`) extended with the fork's
  `{reason, message}` body. SDK stays at 1.8.12.
- **`ServerCapabilities`**: authenticated probe `GET /Jellyboost/Languages/Users/{self}`
  (200 = Jellyboost, 404 = stock); per-feature flags learned from each feature's own first
  call (404 absent, 503 grab not configured, `Prune…States.Enabled`). Classified failures:
  404 is a permanent "stock" for the session; network/5xx is "unknown", retried with
  backoff, never cached as stock. Last known value persisted per server + user for offline.
  Exposed as a `StateFlow` on the session; features observe it, none probes on its own.
- **Tests**: a `StockServerFake` (every `/Jellyboost/*` → 404) and a `JellyboostServerFake`;
  each gated ViewModel has a "stock server: surface absent, no error" test.
- Auth stays in headers (trailer MP4 too, unlike the web's `?ApiKey=`); the auth
  interceptor must never attach the token to `image.tmdb.org` requests — pinned by a test.

## Wave 1 — wins that also work on stock servers
- **Server-chosen tracks**: start from `DefaultAudioStreamIndex`/`DefaultSubtitleStreamIndex`
  and respect `MediaStream.IsForced`; audit where the app overrides them.
- **Plain-language pickers**: port `web/src/jellyboost/playback/trackMenu.ts` (one entry per
  language, forced tracks hidden, "Off" plays the matching forced track, audio switch
  re-picks forced). Siblings: online sheet, offline player, cast track handle, download
  track selection.
- **Translated images**: every image URL builder passes the DTO's tag (incl. series/parent
  tags). Siblings: cast metadata, download artwork, media notification.
- **Per-user cache keys**: Room/offline rows and image cache keyed by server + user.
- **Seamless intro**: fetch `GET /Items/{id}/Intros`, queue intros ahead of the feature in
  the same Media3 playlist with the feature's PlaybackInfo resolved early; position
  reporting must verify the item identity so the intro never writes progress to the movie.

## Wave 2 — per-user languages (`feature/settings`)
Language section: metadata language ("Library default" first), "Languages I understand";
after save, offer to copy into empty audio/subtitle preferences (stock
`updateUserConfiguration`, new to the app), then invalidate cached browse data.
`GET/POST /Jellyboost/Languages/Users/{id}`. Hidden on stock. Downloaded items keep the text
they were saved with — stated in the copy.

## Wave 3 — pruning, user side (`feature/home`, `feature/detail`, batch selection)
- "Leaving soon" first home row; detail panel with countdown and "Keep it" + undo snackbar
  (`/Jellyboost/Prune/Notices[/{id}/Keep]`; 409 = no longer leaving / too late, honest copy).
- Keep forever toggle beside the favourite on movie/series/season detail, in item menus and
  in batch selection (`…/KeepForever/{id}`, `…/KeepForever/States`, max 500 per call).
  Online-only; disabled with a reason when offline.

## Distribution rule for waves 4–5 (owner decision, 2026-12-14; DECISIONS.md)
The app builds `oss` (no Google Play services, no Chromecast) and `play` (Play Store,
Chromecast), plus since 2026-12-16 `full` (Chromecast and acquisition, never the Play Store;
DECISIONS 2026-12-16). **The acquisition features ship in `oss` and `full`, never in `play`:**
the Discover tab and its home/search rows (wave 5), the Request button on missing
seasons/episodes, and the Better version panel's Find it / Stop (wave 4). The Play build may
keep the read-only part of Better version and the greyed missing rows, without the buttons.
Both waves plug into the gate that already exists, empty:
- **Discover is an `oss`-only module.** `:feature:discover` is added to `:app` with
  `ossImplementation(projects.feature.discover)` only, so its code is absent from the Play
  APK; `:app:checkDistributionClasspaths` (in `/verify` and CI) already fails if a `play`
  runtime classpath reaches it. Its route, its home tiles and its search row are reached
  through a seam whose `play` binding is empty — nothing in a shared module names it.
- **Buttons on shared screens** (Request on the missing rows, Find it / Stop on Better
  version) read `DistributionFeatures.acquisition` (`:core:common`, bound per flavor in
  `:app`) and draw nothing, register nothing and poll nothing when it is `false`. Prefer
  putting their logic in an `oss`-only module behind the same kind of seam where it has any
  weight; add every new acquisition module to `ACQUISITION_PROJECTS` in the distribution
  convention plugin.
- Each wave's walk covers both flavors: `oss` against a Jellyboost server (feature works),
  `play` against the same server (acquisition surfaces absent, read-only parts present).

## Wave 4 — detail and player panels
- **Better version** panel on movie/episode/season/series (`/Jellyboost/Releases/{id}`,
  `…/Search` POST/DELETE): copy languages, "For you" line, Find it / Stop, 3 s polling only
  while a search is active and the screen is resumed.
- **Out of sync** in the player menu (`…/OutOfSync?kind=`). Siblings: local, cast; hidden
  for offline playback.
- **Missing seasons/episodes** greyed cards/rows with Request
  (`/Jellyboost/Discover/Missing/{id}[/Request]`), 15 s refresh while something is moving.

## Wave 5 — Discover (new `:feature:discover`)
- Top-level destination via `core/common/.../Routes.kt`, present only when capable.
- Movies/Series toggle, Featured + per-service tabs, rows, "See all", catalogue with sort and
  genre (Paging 3), title sheet with status, season checklist, Request / Search again,
  "Play on Jellyfin" into existing detail.
- Live status: poll `/Jellyboost/Discover/Live` every 30 s while visible (the web's own
  fallback); websocket push is a deferred follow-up.
- Search screen gets a Discover results row; home gets "Recommended for you" and Discover
  tiles at the admin's `home.position`, inside the existing `HomeLayoutRepository` ordering.
- TMDB posters load straight from `image.tmdb.org` (third-party host, no auth header);
  library image used when the title is owned.

## Wave 6 — trailer previews on touch
Muted preview on the detail hero from `GET /Jellyboost/Trailers/{id}` (576p MP4, 404 = not
ready → no preview). Off on metered data by default, respects reduced motion, a Settings
switch. Discover titles only have a YouTube id — open externally, no inline preview.

## Deferred (logged in the M15 bullet)
Admin pages, Discover websocket push, inline YouTube previews, login redesign.

## Verification
- `/verify` per checkpoint; unit tests with both fakes for every gated repository/ViewModel;
  redacting-`toString()` test for any DTO carrying a URL or token.
- Two-server device walk per wave on the test tablet, driven by me over adb: the dev Jellyboost server (feature
  works) and a **stock Jellyfin 10.11 instance** (feature absent, nothing regressed).
  A stock instance has to be stood up for this (local Docker is enough) — prerequisite.
- Fork contract check: DTO fixtures captured from the dev server with the test account, so a
  server-side shape change fails a test rather than a screen.
- `/milestone finish M15` → tag `m15`, only after `m11`–`m14` exist.
