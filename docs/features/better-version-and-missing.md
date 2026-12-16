# Audio and subtitles, Better version, missing seasons and episodes, Out of sync (M15 wave 4)

## What it does

- **"Audio and subtitles"** — a section under the overview of a movie, episode, season or series page (after the
  leaving panel). Two labelled rows, *Audio* and *Subtitles*, each a list of language tags taken from the item's
  first media source (forced subtitles left out; "None" when there are no subtitles). A season shows its
  episodes' languages together; a series has no tracks of its own and shows only the offer. This part is stock
  data: any server, every flavor, offline from the cached item.
- **Better version** (Jellyboost server, `oss` or `full` build, an account the server allows): dashed **+ French** tags for
  what a better copy would add *for this person* (their understood languages, else their audio/subtitle
  preferences, else the metadata language), and a tonal pill in the heading — "Find French", "Find French and
  Spanish", "Find the original" or "Find a better version". A season or series adds "3 of 10 episodes" after the
  dashed tags, and names the person's languages the server does not search ("Versions in Indonesian aren't
  searched for yet."). Tapping the pill starts the search ("Looking for a better version. You can keep watching
  meanwhile."); while it runs, the pill is replaced by a status ring — "Getting ready", "Searching", "42%",
  "Almost ready" — and **Stop**, the dashed tags lose their "+", and the page reads the server again every 3 s,
  only while it is in front. A search that found a better copy says "✓ Updated", fills the gained tags in, and
  reads the item again; one that found nothing says "No better version for now. Your copy is unchanged."; a
  failure (no answer, 5xx) says "That did not work. Your copy is unchanged; try again later." and keeps the pill.
- **Missing seasons and episodes** (Jellyboost server): on a series page, the Seasons row gains greyed
  placeholder cards for the seasons the library lacks, slotted by number, and badges on real seasons ("3
  missing", "Requested", "Upcoming", "Downloading 40%"). On a season page, greyed episode rows in the shape of
  the page's own, with a dashed thumbnail, the air date ("Airs …" when upcoming) and a **Request** button, a
  badge, or a thin download bar; a bar "3 episodes missing" with **Request all 3** (or "Request the missing
  episodes" when the server does not know the episodes). Snackbars: "Episode requested", "3 episodes requested",
  "Season 3 requested", the server's own sentence on refusal, else "The request could not be sent." The page
  reads the states again every 15 s while something is requested or downloading and it is in front. Specials are
  never shown as missing.
- **Out of sync** (player, Jellyboost server, every flavor): a chip after the others in the bottom bar, for a
  movie or episode streamed from the server — not for a downloaded file, while casting, in a SyncPlay group or
  during an intro. A confirmation ("Remove it") asks the server to take back the subtitles or dub it added; the
  snackbar says what happened ("Removed. Thanks for telling us.", "The previous file is being put back. It
  takes a few minutes.", "Jellyboost added nothing to this file.", "Could not undo it right now. Try again
  later.").

## The builds

- `oss` and `full`: everything above.
- `play`: no Releases request is ever sent; no dashed tags, no pill, no Stop. The missing placeholders and badges
  stay, without Request / Request all / "Tap to request"; requested and downloading read "Missing". Out of sync
  stays (it acquires nothing). The repositories refuse the search and request routes without sending when
  `DistributionFeatures.acquisition` is false.

## Where it lives

| Layer | Pieces |
|---|---|
| `:core:common` | `tracks/LanguageCodes` (shared normalisation), `releases/ReleasesRepository` + models, `missing/MissingRepository` + models, `JellyfinItem.audioLanguages` / `subtitleLanguages` |
| `:core:network` | seam calls in `jellyboost/JellyboostApi` (the only place the fork's routes are named), `releases/DefaultReleasesRepository`, `missing/DefaultMissingRepository` |
| `:data` | `ItemMapper.withTrackLanguages`; the season episode list asks for `MediaStreams` |
| `:feature:detail` | `releases/ReleasesLadder` (port of the web's ladder/forYou/format), `TracksSection`, `DetailTracks`, `AudioSubtitlesSection`; `missing/MissingPlacement` (port of `placeAmong`), `DetailMissing`, `MissingViews` |
| `:player` | `SheetChipId.OUT_OF_SYNC`, `PlayerPanel.OUT_OF_SYNC`, `OutOfSyncDialog`, `PlayerViewModel.reportOutOfSync` |

Contract and rules: `docs/notes/jellyboost-m15-wave4-spec.md`. Decisions: DECISIONS.md 2026-12-14, *M15 wave 4*.

## Tests

Stock server: `ReleasesRepositoryStockServerTest`, `ItemDetailTracksStockServerTest`, `PlayerOutOfSyncTest`.
Repositories: `ReleasesRepositoryTest`, `MissingRepositoryTest`. Ports: `ReleasesLadderTest` (the web's own
cases), `MissingPlacementTest` (`place.test.ts`). States: `TracksSectionTest`, `DetailTracksTest`,
`DetailMissingTest`; chips: `SheetChipSpecTest`. Instrumented (ATF): `AudioSubtitlesSectionA11yTest`,
`MissingA11yTest`, `OutOfSyncDialogA11yTest`.
