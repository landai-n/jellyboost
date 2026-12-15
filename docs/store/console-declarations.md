# Play Console declarations (proposed answers)

Answers for Play Console's "App content" and store-settings forms, derived from the app as
built (manifests, dependencies) and from `privacy-policy.md`, `app-access.md` and
`fgs-declarations.md`. Each one is a statement made in the developer account's name: it is
submitted only after the owner approves it.

## Store settings

| Field | Answer |
|---|---|
| App or game | App |
| Category | Video Players & Editors |
| Tags | Media player, Video player, Music player (pick from Play's list) |
| Contact email | *the owner's choice* (shown publicly on the listing) |
| Website | `https://github.com/landai-n/jellyboost` |
| Privacy policy | `https://landai-n.github.io/jellyboost/privacy-policy.html` |

## App access

"All or some functionality is restricted" — every screen past the server picker needs a
Jellyfin sign-in. Instructions: `app-access.md` (public demo server
`https://demo.jellyfin.org/stable`, user `demo`, empty password; checked 2026-12-15: the server
runs 12.4.0, above the app's 12.0 minimum, and the sign-in answers 200).

## Ads

No, the app does not contain ads. (No ad SDK in any flavor; `play` adds only Cast.)

## Content rating (IARC questionnaire)

- Category: **All other app types** (not a game, not a social/communication app).
- Violence, fear, sexuality, nudity, crude humour, language, drugs/alcohol/tobacco, gambling,
  simulated gambling: **No** to every question. The app ships no content; it plays the user's
  own library, like a general-purpose video player.
- Users interact or exchange content with each other: **No**. SyncPlay synchronises playback
  between the group's clients through the user's own server; there is no chat, messaging or
  user-generated content exchange.
- Shares the user's current location: **No**.
- Digital purchases: **No**.
- Unrestricted internet / web browser: **No**. The app only talks to the Jellyfin server the
  user enters.

Expected result: Everyone / PEGI 3 or equivalent.

## Target audience and content

- Target age groups: **18 and over** only. Keeps the app out of the Families policy, which a
  client for arbitrary self-hosted libraries cannot honestly certify.
- Appeals to children: **No**.

## Data safety

- Does the app collect or share any of the required user data types? **No.**
  - Sign-in credentials, playback progress and library requests go only to the Jellyfin
    server the user configures and controls; nothing reaches a developer-operated service or
    a third party (there is none: no analytics, crash reporting or ads).
  - Downloads, tokens and preferences stay on the device.
- Account creation in the app: **No** (accounts live on the user's server).

## Other declarations

| Form | Answer |
|---|---|
| Advertising ID | No (no `AD_ID` permission in the merged `play` manifest) |
| Government app | No |
| Financial features | None |
| Health | No health features |
| News app | No |
| COVID-19 contact tracing / status | No |

## Foreground services

The app declares three types: `mediaPlayback` (playback), `dataSync` (downloads) and
`specialUse` (SyncPlay presence). Text and the demo-video shot lists are in
`fgs-declarations.md`; Play asks for a video link per type.
