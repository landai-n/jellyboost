# M15 wave 4 — Better version, missing seasons/episodes, Out of sync: contract and rules

The server contract (Jellyboost 12.4 server and web, branch `port/12.4`) and the client rules wave 4 is built
from. Approved design: the Claude Design canvas of 2026-12-14 (Main, States, Series, Season, Player, PlayBuild,
Tablet boards); departures are in `DECISIONS.md` 2026-12-14 *M15 wave 4*.

## Common
- `Authorization` header as the seam sends it; `Accept: application/json; profile="CamelCase"`.
- Releases error body `{reason, message}`; reasons: `not-configured`, `unreachable`, `unauthorized`, `not-found`,
  `bad-request`, `already-best`, `no-files`, `nothing-to-undo`, `conflict`. Missing errors `{message}`.
- Failure classes: no answer, 5xx (502/503 included) are transient (copy says try later, nothing permanent is
  recorded); 403/404/409 are permanent (honest copy, the state is read again).

## Releases (`[Authorize]`; `Allowed()` = administrator or `CanRequest`, else 403 without a body)
| Call | Answers |
|---|---|
| `GET /Jellyboost/Releases/{itemId}` | 200 ReleasesItem; 403; 404 unknown, or not Movie/Series/Season/Episode; 503 grab not configured or down |
| `POST …/{itemId}/Search` | 200 `{started, alreadyRunning, nothingBetter, item}`; 403; 404; 409 `no-files` / `already-best`; 503 |
| `DELETE …/{itemId}/Search` | 200 `{cancelled}`; 403; 404; 503 |
| `POST …/{itemId}/OutOfSync[?kind=subs\|dub]` | no `Allowed()` (any signed-in user); 200 `{reverted:[{kind: subs\|dub\|file, language, status: reverted\|reverting\|dry-run}]}`; 404 `nothing-to-undo` or unknown item; 503 |

ReleasesItem:
```
{ itemId, fileCount, archivedCount, source: live|snapshot|measured|none, ladder: standard|french|<iso639-1>,
  ladderLanguage?, dubLanguages?, subLanguages?, betterTiers: [int, best first],
  summary: {known, unknown, worstTier, canImprove, activeWalks, byTier: {"1": n, …}},
  preparing?: {phase: restoring|waiting-for-grab, files, filesReady},
  items: [{kind: movie|series, title, tier, effectiveTier, dubStatus: yes|none|unknown, fromSnapshot, snapshotAt,
           measured, walk: {id, status, active, startTier, currentTier, attempts, progress: 0-100, message} | null}] }
```
Walk status: queued, searching, downloading, verifying, importing, done, exhausted, cancelled; anything else failed.

## Missing (`[Authorize]`, `Jellyboost/Discover/Missing`; anyone may GET)
- `GET /{itemId}` (Series or Season) → 200 `{canRequest, episodesKnown, seasons: [{seasonNumber, name, episodeCount,
  missingCount, state, progress: 0..1, episodes: [{season, episode, name, airDate: YYYY-MM-DD, state, progress}] | null}]}`;
  a Season item answers its own season only, with episodes only when `episodesKnown`; 401/404 ⇒ show nothing;
  502/503 and no answer ⇒ keep what is shown and read again later.
- States: available, partial, missing, upcoming, requested, downloading. An unknown state reads as available.
- `POST /{itemId}/Request` body `{seasons: [int], episodes: [{season, episode}]}` (camelCase: the server's own
  property names) → 200 `{message: "ok"}`; 400; 403 "You are not allowed to request titles: ask an administrator.";
  404; 409 with a sentence (shown as it is); 502.

## Offer rule (ported from web `src/jellyboost/releases/{ladder,forYou,format,tracks}.ts`)
- Hidden entirely when `!hasTiers` (fileCount 0, or not preparing and (source none or no items)), and when
  `!canImprove && !running && !found`.
- `canImprove = summary.canImprove && could != null`; `could` is null when the better version brings this person
  nothing. Person languages: first non-empty of "Languages I understand", AudioLanguagePreference,
  SubtitleLanguagePreference, metadata language. One file with known tracks: `betterFor()` (tier contents missing
  ∩ person languages; "original" when that is all a standard tier adds); else per-file `tierGainsFor` merged; empty
  ⇒ null. Person languages unknown ⇒ the file's missing tracks, else the best tier's own languages ("Find a better
  version").
- Ladder: `subs` = subLanguages (default en, fr); `dubs` = subs given ? dubLanguages : [fr]; `original` = null on the
  standard ladder, else the code of `ladderLanguage ?? ladder`; `dubNone` = no original and every file `dubStatus`
  none; wants = audio for each dub except the original, then subtitles for `subs[1:]` (all subs with an original);
  `lastTier = 2^len(wants) + 1`; tier contents from the missing bitmask `tier - 1` (first want weighs most); the
  last tier is audio in `subs[0]` without its subtitles; tiers ≥ last or < 1 ⇒ none; `dubNone` drops audio wants.
- Languages: lowercase, ISO 639-2 and names → 639-1, und/unknown/mul/zxx ⇒ none, the part before `-`/`_`, in → id.
  Forced subtitles (`IsForced`, or a title matching /forc/i) do not count.
- A Releases read answering 401/403/404 means no offer; 502/503 and no answer keep what is shown (a running
  search keeps its status and its poll).
- A search's answer is shown at once, then read again. Polling every 3 s only while running (`activeWalks > 0`,
  preparing, or the POST in flight) **and** the page resumed.

## Client rules
- "Audio and subtitles" section (Movie/Episode: the item's first media source; Season: its episodes' tracks
  together; Series: offer only) is stock data — any server, both flavors, offline from the cached item.
- `play`: no Releases GET at all, no dashed tags, no pill; Missing placeholders and badges kept, no Request,
  requested/downloading read Missing.
- Missing refreshes every 15 s while something is requested or downloading and the page is resumed. Specials
  (season 0) are never shown as missing.
- Out of sync: Movie/Episode video, Jellyboost server, not local-file playback, not casting, not in a SyncPlay group,
  not during an intro; both flavors.
