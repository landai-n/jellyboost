# Play Store Listing Copy

Draft for review. Facts are grounded in `README.md`, `STATUS.md`, and the app/player/downloads
manifests — see each section for what backs it. Submitted to Play Console on 2026-12-15 (default
listing, en-US: the title, short description and full description below, the icon, the feature
graphic and the phone/7-inch/10-inch screenshot sets); see `console-declarations.md` for the forms.

## App title

Play Store titles are capped at **30 characters**.

| Candidate | Chars | Fits 30? |
|---|---:|:---:|
| `Jellyboost - A Jellyfin client` | 30 | **Yes — user's pick** |
| `Jellyboost for Jellyfin` | 23 | Yes |
| `Jellyboost: Jellyfin Client` | 27 | Yes |
| `Jellyboost — a client for Jellyfin` | 34 | No |

**Title: `Jellyboost - A Jellyfin client`** (user decision 2026-08-26) — exactly 30 characters,
so it fits the cap with nothing to spare; re-count before any edit. App name first, relationship
to Jellyfin stated plainly (helps with Play's unauthorized-content review, see below).
`Jellyboost for Jellyfin` (23) stays as the fallback if the cap or policy ever forces a change.
The name itself is settled (user decision 2026-08-26): of Jellyfin's two live branding pages,
the current one — jellyfin.org/docs/project/branding/ — expressly permits subcomponent names
("Jelly"/"fin" + another word, e.g. "Jellyseer", "Audiofin"), and it is treated as the truth
over the older page that discouraged the pattern.

## Privacy policy URL

`https://landai-n.github.io/jellyboost/privacy-policy.html` — live (GitHub Pages), goes in
the Console's store-listing privacy-policy field.

## Short description

Play caps the short description at **80 characters**. Three candidates:

| Candidate | Chars |
|---|---:|
| `A 100% native Jellyfin client with offline downloads and SyncPlay.` | 66 |
| `Native Jellyfin client: seamless streaming, offline downloads, SyncPlay.` | 72 |
| `Stream or download from your own Jellyfin server. SyncPlay. Cast. Open source.` | 78 |

All three fit under 80. Recommendation: the first — it's the shortest, leads with "native" (the
key differentiator vs. the handful of WebView-based clients), and names the two features that
most distinguish Jellyboost (offline downloads, SyncPlay) without crowding in everything.

## Full description

Character budget: **4000**. Draft below is **3615 characters** (counted with `wc -m`). The
features list (refreshed 2026-12-14) names only what works against a stock Jellyfin server —
nothing that needs a Jellyboost server.

Written defensively against Play's unauthorized-content / impersonation policy: the first
sentence states plainly that this is an unofficial, unaffiliated client that connects to a
server the user runs themselves, and that the app ships no content of its own. No language in
the draft implies free or unlimited access to commercial content — every mention of "your"
media, library, or server is deliberate.

```
Jellyboost is an unofficial, community-built client for Jellyfin, the free and open-source media server — it is not affiliated with, endorsed by, or sponsored by the Jellyfin project. Jellyboost connects to a Jellyfin server that you (or someone you trust) run yourselves, to play your own media library. The app ships with no content, no catalogue, and no media of its own: everything you see and play comes from the Jellyfin server you point it at.

WHY JELLYBOOST

Jellyboost is a 100% native Android app — Kotlin and Jetpack Compose from top to bottom, no WebView anywhere — built to feel like a first-class Android app rather than a wrapped web page.

Its defining feature is seamless online/offline integration in a single UI. Most Jellyfin clients treat "downloaded for offline" as a separate mode or a separate screen. Jellyboost doesn't: downloaded movies and episodes appear right alongside streamed content in the same Home, Library, Detail, and Search screens. Play what's on the server when you have a connection, play what's on the device when you don't, and never think about which is which.

FEATURES

• Unified streaming + offline UI — one Home, one Library, one Search, whether an item is streamed live or already downloaded to the device.

• Downloads with a quality setting — the original file, or a smaller server-side re-encode, so a full season still fits when the original wouldn't. An in-app queue with pause, resume, reorder, speed and time left, plus storage-location choice and easy deletion.

• Watch state that stays in sync — what you watch offline goes back to your server when you reconnect, the most recent change winning, without losing anything to an outage.

• Several servers and accounts — save them and switch in about a second, without signing out. Downloads from each server live side by side.

• Plays your library — direct play, direct stream or server transcode, chosen for your device, with Auto quality that measures your connection. Audio and subtitle menus list one row per language, and styled ASS/SSA subtitles are available.

• A player with the details right — skip intro and credits, Up Next, seek thumbnails online and offline, Picture-in-Picture, brightness and volume gestures, playback speed.

• SyncPlay (watch-together) — join or start a Jellyfin SyncPlay group and watch in lockstep with other Jellyfin clients. A movie or episode you've already downloaded can take part from local storage.

• Chromecast support — play/pause/seek, audio and subtitle selection, the quality picker and resume, with handoff between your device and the TV in both directions.

• A full music experience — artists, albums and playlists, shuffle and repeat, Instant Mix, synced lyrics, and albums downloaded for offline listening.

• Dark, light or Material You — dynamic color on Android 12 and later, and layouts made for tablets as well as phones.

• 69 languages, and built and tested with TalkBack.

• No analytics, no ads, no tracking, no Jellyboost accounts — the app talks only to the Jellyfin server you configure. See the privacy policy for details.

OPEN SOURCE

Jellyboost is free and open-source software, licensed under the GNU General Public License v3.0 (GPL-3.0). The full source is available at github.com/landai-n/jellyboost — contributions, issue reports, and forks are welcome.

WHAT YOU NEED

A Jellyfin server (self-hosted or otherwise) that you have an account on. Jellyboost does not provide, host, or bundle any media, and cannot connect to anything other than a Jellyfin server you point it at.
```

## Screenshots

`docs/store/assets/phone/` and `docs/store/assets/tablet/`, upload order = file order. Every
work on screen is openly licensed (CC-BY, CC-BY-SA, CC0) and credited in
`docs/store/assets/ATTRIBUTION.md`; regenerate with `scripts/store-screenshots/` (see its
README). The phone set is 1080×1920, the tablet set 2560×1530, both players full-screen
landscape; every file keeps Play's long-side ≤ 2× short-side rule.

| # | Screen | Caption idea |
|---|---|---|
| 01 | Home, *Sprite Fright* hero, Continue Watching | Your whole library, one home |
| 02 | Movies poster grid | Browse it all, downloaded or not |
| 03 | *Sprite Fright* detail | Resume, download, mark watched |
| 04 | Season page (ESOcast Light / Hubblecast) | Shows, seasons and next up |
| 05 | Downloads queue, one item mid-download | Take it offline |
| 06 | *Sintel* player (subtitle menu on phone, subtitles on screen on tablet) | Direct play, subtitles, speed |
| 07 | Now Playing (Josh Woodward, *Ashes*) | Music with a real queue |
| 08 | Music grid, light theme | Light and dark themes |

## Grounding notes

- 100% native / no WebView, Compose + M3, Hilt/Room/Media3 architecture: `README.md`.
- Unified online/offline UI as the differentiator, download quality setting and queue, watch-state
  sync, multiple servers and accounts, playback ladder and Auto quality, track menus and styled
  ASS/SSA, player details, SyncPlay (incl. with downloaded media), Chromecast handoff, themes:
  `README.md` "Highlights" section (refreshed 2026-12-14 from `STATUS.md` M11–M15 entries; every
  item there works against a stock Jellyfin server).
- Music (browse, queue, shuffle/repeat, Instant Mix, synced lyrics, offline downloads):
  `STATUS.md` M13 milestone entries.
- TalkBack: the instrumented accessibility suites under each module's `src/androidTest`.
- 69 locales: counted from `app/src/main/res/values-*` directories (69 translated locales beyond
  base `values/`).
- GPL-3.0: `LICENSE`.
- No analytics/ads/tracking/accounts, credentials on-device only, traffic only to the user's own
  server: no analytics/ads SDKs or third-party endpoints anywhere in the manifests or
  dependencies; `core/datastore`'s `EncryptedSecureCredentialStore.kt` is the only credential
  store, backed by `androidx.security.crypto`.
