# Trailer previews (Jellyboost)

A movie's or a series' trailer plays muted, once, in the picture at the top of its title page. Both flavors; only on
a Jellyboost server that has stored a trailer for the title in the person's language. On a stock Jellyfin server the
page is exactly as before. Contract: `docs/notes/jellyboost-m15-wave6-spec.md`; decisions: DECISIONS.md 2026-12-15,
*M15 wave 6*.

## What the user sees
- **Opening a movie or series page:** the backdrop as always. About a second later, once the video's first frame is
  ready, the trailer fades in over 400 ms under the same shade as the picture, centre-cropped, muted. It never loops.
- **While it plays:** a "TRAILER" chip at the top left of the picture and a round button (progress ring) at the top
  right on a phone, level with the title on a tablet. The button turns sound on and off (sound on lasts for this
  trailer only); a tap on the picture pauses, and the button then resumes. Scrolling the picture away pauses; coming
  back leaves it paused.
- **When it ends:** back to the backdrop, with "Replay trailer" (muted) where the button was.
- **Not on its own:** on mobile data (unless "Also on mobile data" is on), with Remove animations, or with battery
  saver, a "Trailer" button plays it instead.
- **Nothing at all:** setting off, no trailer, a stock server, offline, another server's download, episodes, seasons,
  music, or while something else plays (a film, a cast session, a music queue that is playing). A load error or no
  first frame within 3 s leaves the picture as it is; the next visit tries again.
- **Settings › Playback › Trailer previews:** "Play trailers on title pages" (on by default) and "Also on mobile data"
  (off by default; disabled while the first is off). App-wide, not per server.
- **TalkBack:** the round button says the state and position ("Trailer muted, 0:41 of 2:10. Turn sound on"), with a
  "Pause the trailer" action while it plays; the pills say "Play the trailer, muted" / "Replay the trailer, muted";
  the chip and the video are silent and not focusable. A tapped pill stays in place, disabled and "Loading trailer",
  until the trailer shows, so focus is not dropped. A polite live region says "Trailer playing, muted", "Trailer
  finished", and "The trailer could not play" when a load the user asked for fails (it returns to its pill); an
  autoplay failure stays silent. On the wide stage the button comes first in TalkBack's order after the top nav.

## How it works
- **Availability:** `TrailerRepository.lookup` (`:core:common`, implemented by `:core:network`
  `trailers/DefaultTrailerRepository`) sends one `HEAD /Jellyboost/Trailers/{id}` through the seam, only when the
  capability gate says Jellyboost. 200/206 → `Available(TrailerSource)`; 404 and other 4xx → `None`; no answer, 5xx,
  408, 429 → `Unavailable`. Never retried; the page asks once and keeps the answer.
- **Decision:** `trailerMode` (`:feature:detail` `trailer/TrailerDecision.kt`) over the spec's six conditions:
  `AUTOPLAY`, `PILL` or `NONE`.
- **Controller:** `DetailTrailer`, owned by `ItemDetailViewModel`; the screen reports the page's start/stop and
  resume/pause and whether half of the hero's picture is on screen. The player is created on decision and released
  on stop, end, error, another playback starting, and `onCleared`. It autoplays at most once per page.
- **Player:** `TrailerPreviewPlayer` is a port in `:core:ui`; `:player`'s `ExoTrailerPreviewPlayer` uses its own
  `ExoPlayer` (not the shared one: no handover, media session or notification) over the player's media data source,
  whose OkHttp client adds the `Authorization` header to same-origin requests — the URL carries no token
  (`TrailerSource.toString()` redacts it). Muted, it takes no audio focus; sound on asks for a transient grant
  (`TrailerSound`), stays muted when refused, and on muting, any loss (transient and ducking included) or release
  abandons the request, so the app it interrupted gets focus back. Pausing gives the grant back too and keeps the
  sound-on choice; resuming asks again and resumes muted when refused.
- **Other playback:** `PlaybackActivity.busy` (`:core:common`, `:player`'s `HandoverPlaybackActivity`).
- **Drawing:** `BackdropHeader`'s `media` slot puts the video (a `TextureView` via `AndroidEmbeddedExternalSurface`)
  between the picture and its scrim; `TrailerEyebrow` and `TrailerButton` are placed by `ItemDetailHeader`. While
  it plays it keeps the screen on, like any video (`TrailerUi.keepsScreenOn`).
- **Wide stage shade** (owner request after the device walk): while the trailer shows, the stage's shade and halo
  fade to `JellyfinGradients.stageMediaScrim`. It leaves the picture clear down to 20% of the backdrop above the
  facts column, then holds the page colour at 85% from the column's top to the foot, so the title and facts keep
  4.5:1 over any frame (`ContrastRatioTest`, `StageMediaScrimTest`). The backdrop alone and the compact hero keep
  today's shade.
- **Device conditions:** `PreviewEnvironment` (`:core:network` `AndroidPreviewEnvironment`): metered from
  `ConnectivityMonitor`, online from `ConnectionStateProvider`, Remove animations from the animator duration scale,
  battery saver from `PowerManager`.

## Tests
`:core:network` `TrailerRepositoryTest`, `TrailersStockServerTest`, `DiscoverRepositoryTest` (trailer id);
`:core:datastore` `DataStoreAppPreferencesTest`; `:player` `TrailerSoundTest`, `HandoverPlaybackActivityTest`;
`:feature:detail` `TrailerDecisionTest`, `DetailTrailerTest` (states 1–8, lifetimes), `ItemDetailTrailerStockServerTest`,
`TrailerControlsA11yTest` (device); `:feature:settings` `SettingsViewModelTest`, `TrailerSettingsA11yTest` (device);
`:feature:discover` `TitleSheetControllerTest`, `DiscoverA11yTest` (device).

## Known gaps
- The `ExoPlayer` wiring itself (first frame while paused, crop, fade) is verified only on a device walk.
- On the test tablet, the first touch after the display dims is spent waking it and never reaches the app. With a
  60 s screen timeout the display dims 42 s after the last touch, on any screen. So "Replay trailer" after a trailer
  that ran to its end with no touch can need a second tap. The app can't change this.
