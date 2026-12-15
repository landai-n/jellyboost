# M15 wave 6 — trailer previews (spec, owner-approved design A, 2026-12-15)

Canvas: "Jellyboost M15 Wave 6 — Trailer previews" (Claude Design), boards Main, Options, States,
Tablet, Settings, Discover. Option A approved: autoplay with B (tap) as the fallback.

## Server surface (probed on the dev server 2026-12-15)
- `GET|HEAD /Jellyboost/Trailers/{itemId}` (movie or series id): 200/206 `video/mp4`, byte ranges,
  `Cache-Control: private, no-cache`; 7–22 MB per file, 576p. 404 = no stored trailer for this
  person's language (server fetches it next) or item not visible. Auth in the `Authorization`
  header (never `?ApiKey=`, unlike the web).
- `GET /Jellyboost/Discover/Trailer/{movie|tv}/{tmdbId}` → `{"youTubeId":"zrHUXEctQTc"}`, or `{}`
  when none (200 both ways).
- Stock Jellyfin: both 404 → feature absent, nothing changes.

## Library title page (both flavors; Movie and Series detail only — not episodes, seasons, music)
Plays only when ALL hold:
1. server kind is Jellyboost for the session (capability gate) and the trailer request answered 200/206;
2. Settings "Play trailers on title pages" on (default ON);
3. on an unmetered network, or "Also on mobile data" on (default OFF);
4. system Remove animations off (animator duration scale ≠ 0) and battery saver off;
5. nothing else is playing: no local player session, no cast session, no music playback;
6. the page is resumed, the hero is on screen, app in foreground; online (not a downloaded/offline view).

When 1 holds but 3/4 don't → show the "Trailer" pill (option B) instead of autoplay; a tap plays it
the same way (muted). When 2 is off → nothing at all (state 7). 5 failing → nothing (no pill).

Behaviour (States board):
1. Opening: page shows the backdrop as today; trailer prepares behind it, no loading indicator.
2. ~1 s after the page opens (and once the first frame is ready), the video fades in over 400 ms
   under the SAME scrim/shade as the backdrop. Muted. Plays ONCE, never loops. Cropped to fill
   the hero (centre crop), like the backdrop.
   - "TRAILER" eyebrow chip (dot + label) top-left of the hero, and a round 48 dp sound button
     top-right of the hero (compact: on the hero row below the top nav, above the title lockup;
     wide: right side, level with the lockup's top), black 38% fill, with a progress ring
     (track white 22%, progress white) that fills as the trailer plays.
3. Tap the sound button: sound on (icon volume_up). Sound on lasts for this trailer only; the next
   page starts muted.
4. Tap anywhere else on the hero picture: pause (button icon becomes play; tap it to resume).
   Scrolling the hero out of view pauses; scrolling back does NOT auto-resume (button stays play).
5. Finished: fades back to the backdrop; a "Replay trailer" pill (replay icon) at the button's
   place replays it muted. No loop.
6. Not-on-its-own (metered/reduced motion/battery saver): "Trailer" pill (play icon) at the
   button's place; tap → state 2 (muted).
7. No trailer / setting off / stock server: exactly today's page.
8. Load error, stall > 3 s before first frame, offline: stay on the backdrop silently; the next
   visit tries again.
Leaving the page, app background, or another playback starting: stop and release the player.
Audio focus: muted preview must NOT take audio focus; sound-on requests transient focus and
mutes again on loss.

Accessibility: sound button content description states the state and position ("Trailer muted,
0:41 of 2:10. Turn sound on" / "Trailer sound on…Turn sound off" / "Trailer paused at 1:12.
Resume"); pills are real buttons ("Play the trailer, muted", "Replay the trailer, muted");
eyebrow is decorative to TalkBack; the video surface is not focusable; touch targets ≥ 48 dp.
The hero's existing TalkBack order is unchanged apart from the new button after the top nav.

## Settings (feature/settings, Playback screen)
Section "Trailer previews":
- switch "Play trailers on title pages" — "Muted, once, in the picture at the top of a movie or
  series page." (default on)
- sub-switch "Also on mobile data" — "Usually 10 to 20 MB per trailer." (default off; disabled
  while the first is off)
- help line: "Trailers never start on their own while Remove animations or battery saver is on; a
  Trailer button plays them instead. They come from your server: if it has none for a title, the
  picture stays as it is."
Persisted in the app preferences (DataStore), app-wide (not per server).

## Discover title sheet (oss only, inside :feature:discover)
Ghost button "Trailer" (play icon + trailing open-in-new icon), below Request/Play on Jellyfin,
shown only when `Discover/Trailer` returns a youTubeId; opens
`https://www.youtube.com/watch?v=<id>` with ACTION_VIEW (YouTube app if installed, else browser).
Content description "Watch the trailer on YouTube, opens outside the app". Fetched with the
details, lazily; failure or `{}` → no button. No inline player.

## Out of scope
Episodes, seasons, music, home cards, hover-like previews on cards, inline YouTube, trailer
language selection (server decides).
