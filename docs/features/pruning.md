# Leaving soon, Keep it, Keep forever (M15 wave 3)

## What it does

A Jellyboost server can delete watched or forgotten titles on a schedule (the fork's *Prune* plugin). Before it
deletes one it posts a **notice**: a movie or a season, with the time it will go. The app shows those notices
and lets the people the server allows keep a title, once or for good.

- **Home — "Leaving Jellyboost soon".** The first row under the hero (the top of the page when there is
  nothing to resume), drawn only while at least one notice is pending, soonest first, then by title. Each poster
  card has a countdown pill at its bottom left ("Leaves today", "Leaves tomorrow", "Leaves in N days"), the
  title, and a second line that is always drawn so the buttons line up: the season ("Specials" for season 0,
  never "Season 0") or the production year. Under it, an outlined **Keep it** pill and a bare **∞** button
  (*Keep forever*), each only when the notice and the account allow it. A season card shows the series' poster
  when the season has none. Tapping a card opens the title.
  - *Keep it*: the card leaves the row, and "{title} will stay." offers **Undo** for 10 seconds (longer when
    the system's accessibility timeout asks for it).
  - *∞*: "{title} will never be removed." with **Undo**, which lets the title go again.
- **Detail — the ∞ toggle.** On a movie, series or season page, next to Watched (compact: in the
  Play/Download/Watched row; wide: after the heart and Watched). Lit like the heart when kept. Someone who may
  not change it sees a quiet "Kept forever" mark under the action row, only when the title is kept; a season
  kept through its series reads "Kept forever with its series" for everybody, since it goes with the series.
  Shown even when pruning is switched off on the server.
- **Detail — the leaving panel**, directly under the action row:
  - a movie: one line, clock + countdown + *Keep it* (no ∞: the toggle is just above);
  - a series: one line per leaving season, soonest first — clock | season name with the countdown on a
    smaller line under it (ellipsized, never wrapped) | *Keep it* | ∞;
  - an episode: its season's line.
  Under the lines, one of two help sentences, depending on whether any line can be kept.
- **Batch selection (library grid).** The selection bar gains a "More actions" menu with **Keep forever** and
  **Stop keeping forever**, each only when it would change at least one selected title (titles kept through a
  series, and kinds that cannot be kept, are skipped). The report counts what changed and what failed.
- **While a keep runs** the button reads "Keeping…" and is disabled; the ∞ shows a spinner.

### Failures

| Answer | Copy | Retry |
|---|---|---|
| Keep it: 409 or 404 (the notice is gone) | "The title is no longer leaving." — the notices are read again | no |
| Keep it: network, 5xx, 408, 429 | "Could not keep this title. Please try again." | yes |
| Keep forever: failure | "Could not keep this title forever. Please try again." | only when transient |
| Stop keeping forever: failure | "Could not let this title go. Please try again." | only when transient |
| 401/403 on any change | "You cannot keep titles on this server." | no |
| Undo after the server's 409 | "It is too late to undo: the title stays." | no |

### Offline

The row and the panel keep the notices read earlier in the session (in memory only) and their countdowns,
computed on the device from the notice's time with the server's rule: whole days left, rounding any part of a
day up, after one minute of slack. *Keep it* and ∞ are dimmed; a tap says "Connect to keep this title." or
"Connect to keep titles forever." and sends nothing. The batch menu offers neither entry offline.

### Stock servers

On an unmodified Jellyfin server none of it exists: no row, no panel, no toggle, no mark, no menu entry, no
error. Nothing is sent: the repository answers from the capability gate before any request.

## Key classes

| Class | Path | Role |
|---|---|---|
| `PruneRepository`, models, `PruneRules` | `core/common/.../prune/` | The public contract: `leaving: StateFlow<LeavingState>` (`Unknown` / `Absent` / `Available`), keep/undo, keep-forever reads and changes; the countdown, notice-for-item, keep-forever view and failure-classification rules. |
| `DefaultPruneRepository`, `PruneModule` | `core/network/.../prune/DefaultPruneRepository.kt` | `internal` implementation over the seam, bound by Hilt. Gated, session-scoped, backoff on transient failures; changes run on the application's scope. |
| `JellyboostApi` prune calls, `JellyboostPrune*Dto` | `core/network/.../jellyboost/` | The `/Jellyboost/Prune/*` requests. |
| `LeavingActions`, `PruneMessage` | `core/ui/.../prune/` | Shared tap handling for the three screens: one change per title at a time, offline answers, failure classification, Undo/Retry. |
| `LeavingCard`, `LeavingPanel`, `KeepForeverToggle`, `KeepForeverMark` | `core/ui/.../component/Leaving.kt` | The drawn surfaces. |
| `rememberActionSnackbar` | `core/ui/.../component/JellyboostSnackbarHost.kt` | A snackbar with an Undo/Retry button. |
| `HomeLeaving` / `DetailLeaving` / `LibraryKeepForever` | the three feature modules | Per-screen state, kept out of each screen's main UI state so countdowns and keeps do not recompose it. |

## Server endpoints used

All fork only, under `/Jellyboost/Prune`:

- `GET Notices` → `{canKeep, notices}`. A 404 means the routes are gone: the surface is absent for the session.
- `POST Notices/{id}/Keep` → `{kept, replacements}`; 403, 404, 409 "The title is no longer leaving."
- `DELETE Notices/{id}/Keep` (Undo) → the notice again; 409 when it is too late.
- `GET KeepForever/{itemId}` → `{itemId, enabled, kept, inherited, canChange}`; 404 for a title the user cannot
  see or a kind that cannot be kept (hides the toggle for that title only).
- `POST` / `DELETE KeepForever/{itemId}` → the new state; 403, and 409 for a kept-through-series title.
- `POST KeepForever/States` with `{ItemIds}` (at most 500; the app sends chunks of 500) →
  `{canChange, enabled, kept: {id: {kept, inherited}}}`.

## Accessibility

A card is one stop that says the title, the season or year, and the countdown; *Keep it* and ∞ are their own
stops. The detail ∞ is a switch with "Kept forever" / "Not kept forever" as its state, in a polite live region.
A panel line says its season and countdown, also politely announced when it changes. Snackbars are announced
by the host. `LeavingA11yTest` (instrumented, ATF) pins all three.

## Test coverage

- `core/common`: `PruneRulesTest` (countdown table, notice-for-item, sorting, keep-forever view, batch options
  and targets, failure classes).
- `core/network`: `PruneRepositoryTest` (reads, UTC dates, dropped notices, retry vs refusal, offline, keep and
  replacements, 409 re-read, cancellation, account switch, undo, keep-forever reads and changes, 500-id
  chunks); `PruneRepositoryStockServerTest` (the `Prune` area's stock proof: `Absent`, nothing sent).
- `core/ui`: `LeavingActionsTest`; instrumented `LeavingA11yTest` (compiled, not run).
- Features: `HomeLeavingTest` / `HomeLeavingStockServerTest`, `ItemDetailLeavingTest` /
  `ItemDetailLeavingStockServerTest`, `LibraryKeepForeverTest` / `LibraryKeepForeverStockServerTest`.

## Decisions

DECISIONS.md 2026-12-13, *M15 wave 3*.
