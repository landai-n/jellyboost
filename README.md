# Jellyboost

**Jellyboost** is a 100% native Android client for [Jellyfin](https://jellyfin.org) — no
WebView anywhere. Every screen is Jetpack Compose and Material 3, carrying Jellyboost's own dark
design language, built on a multi-module architecture (Hilt, Room, Media3/ExoPlayer with the
Jellyfin ffmpeg decoder, jellyfin-sdk-kotlin, WorkManager, OkHttp). Current scope: movies, TV
shows, and music.

What sets Jellyboost apart is that **your library is one library, online or offline**. Downloaded
movies, episodes and albums live in the same Home, Library, Search and Detail screens as streamed
content — marked with a badge, played from disk automatically, and kept honest by
most-recent-wins watch-state sync when the server comes back. There is no separate "downloads
app" hiding inside the app.

The approved architecture and milestone plan lives in [`docs/PLAN.md`](docs/PLAN.md); every
divergence from it is recorded in [`DECISIONS.md`](DECISIONS.md), and the current state of work is
in [`STATUS.md`](STATUS.md).

## Highlights

Everything below works against an unmodified Jellyfin server.

- **Everything plays.** A full playback ladder — direct play, direct stream, then server
  transcode — backed by a real device capability profile, the Jellyfin ffmpeg decoder, and
  automatic decoder-failure fallback. If your server can serve it, Jellyboost plays it, and the
  player tells you which method it's using. Auto quality measures the actual link to the server
  and caps the stream to fit it.
- **Tracks in plain language.** Playback starts from the server's default audio and subtitle
  tracks, and the pickers list one row per language, with dialects named and forced tracks folded
  into "Off". Subtitles you turned off stay off through a quality change, an audio switch or a
  cast handoff. Styled ASS/SSA subtitles render through libass when you turn them on.
- **Downloads with a quality setting.** Choose what downloads fetch — the exact original file, or
  a smaller server-side re-encode on the same High/Medium/Low steps as the streaming quality
  picker — so a season that would not fit on the device at full quality still can. The queue has
  pause, resume, reorder, per-item progress with speed and ETA, and storage management down to
  the volume. Forced subtitles and the server's default audio come down with the file.
- **Offline that behaves like online.** Resume positions, next-up, search, trickplay scrubbing,
  subtitles and multiple audio languages all work from disk exactly as they do streaming — and
  your watch state syncs back field by field, most recent change winning, with retries that
  ride out a server outage instead of dropping what you watched.
- **Several servers, several accounts.** Save servers and accounts and switch between them in
  about a second, without signing out. Anything playing is stopped and reported under the account
  it belongs to. Downloads from every server live side by side, each opening its own page with the
  artwork it was saved with.
- **SyncPlay (watch-together).** Join or create Jellyfin SyncPlay groups for synchronized playback
  with other Jellyfin clients: play, pause, seek and the queue itself are the group's, coordinated
  by the server, with drift correction keeping every member in lockstep. And uniquely: **an
  episode you've already downloaded plays from local storage while staying in the group** —
  zero streaming bandwidth, full membership.
- **Chromecast.** Cast with the controls that matter: play/pause/seek, audio and subtitle
  selection, the quality picker, resume, local↔cast handoff in both directions, and progress
  reporting, all orchestrated from the phone. 4K and HEVC go to receivers that can play them.
- **Music, properly.** Artists, albums and playlists; background playback with lock-screen
  controls; a queue with shuffle and repeat; Instant Mix; synced lyrics; and album downloads that
  play offline like everything else.
- **A player with the details right.** Skip-intro/credits with per-type auto-skip, an Up Next
  card, trickplay seek thumbnails (online *and* offline), Picture-in-Picture, brightness/volume
  gestures, playback speed, and next-episode auto-advance. When the server has an intro provider,
  its cinema intros play ahead of the film in one stream, with a "Skip to the film" pill.
- **Dark, light or Material You.** A dark and a full light theme, plus dynamic color on Android
  12 and later; layouts made for tablets as well as phones.
- **Built to be dependable.** ~4,100 unit tests densest on the download and sync pipeline, an
  instrumented TalkBack accessibility suite, 69 languages, baseline profiles compiled into the
  release build, and a public decision log for every architectural divergence.

## Building

Requirements: JDK 21 and the Android SDK (compileSdk 37.1, minSdk 26).

```bash
# Sets JAVA_HOME (openjdk@21) and ANDROID_HOME
source ../env.sh

./gradlew assembleOssDebug       # build the open-source debug APK (no Google Play services)
./gradlew assemblePlayDebug      # build the Play Store flavor's debug APK (with Chromecast)
./gradlew assembleFullDebug      # build every feature (Chromecast + acquisition); never the Play Store
./gradlew installOssDebug        # install onto a connected device/emulator
./gradlew ktlintCheck detekt     # formatting + static analysis
./gradlew testDebugUnitTest      # unit tests (JUnit 5), every flavor
```

There are three distribution flavors. `oss` contains no Google Play services code at all, so it
has no Chromecast support; `play` is the Play Store build and adds Chromecast; `full` has
Chromecast plus everything `oss` has, and is for sideloading, never the Play Store. All three share
one application id, so installing one replaces another.

This repository builds with plain `./gradlew` as above. Project tooling instead invokes
`gradlew-remote`, a thin local wrapper (kept outside the repo) that adds the environment
setup and optional delegation of the build to another machine — outside contributors
don't need it.

The debug build uses the application id `dev.jellyboost.app.debug`, so it can be installed
alongside a release build.

## Module layout

| Module | Responsibility |
|---|---|
| `:app` | Application, MainActivity, NavHost, app scaffold |
| `:core:common` | Pure Kotlin domain models, `AppResult`/`AppError`, type-safe nav routes |
| `:core:ui` | Theme and the shared Compose design system |
| `:core:network` | Jellyfin SDK wiring, OkHttp, connectivity/reachability |
| `:core:database` | Room database, entities, DAOs |
| `:core:datastore` | Preferences (DataStore) and the encrypted credential store |
| `:data` | Jellyfin repositories (online/offline/delegating), mappers, user-data sync |
| `:data:downloads` | Download queue, worker, file downloader, storage |
| `:player` | Device profile, playback resolution, ExoPlayer, playback service |
| `:feature:*` | `auth`, `home`, `library`, `detail`, `search`, `downloads`, `music`, `settings` screens |

Build conventions are shared through the `build-logic` included build
(`jellyboost.android.application`, `.android.library`, `.android.library.compose`,
`.android.feature`, `.android.hilt`, `.android.room`, `.kotlin.library`).

## Development

Jellyboost is being built with AI-assisted development. Contributions are welcome — issues and
pull requests are appreciated.
