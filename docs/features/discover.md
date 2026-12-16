# Discover (Jellyboost, `oss` and `full` only)

Browse what the streaming services carry, see what the Jellyfin library already has, and ask for the rest.
Present only in the `oss` and `full` builds, on a Jellyboost server, online. Contract: `docs/notes/jellyboost-m15-wave5-spec.md`;
decisions: DECISIONS.md 2026-12-15, *M15 wave 5*.

## What the user sees
- **A Discover tab** after Search (compass icon), shown while the session has Discover.
- **Movies | Series** (remembered), then a chip band: *Featured* and one chip per service.
- **Featured:** Downloading now, Requested, Recommended for you (titles not in the library), then the configured
  Top 10 / New / Just added / Popular rows of every service for the media type. Placeholder rows stand in until the
  first rows answered (or 4 s), so nothing pushes the page down afterwards. No configured row: "Nothing here yet."
- **A service:** its own rows, then its full catalogue (Popular / Latest / Top rated, a genre filter) as a paged
  grid. Every row has *See all* (a paged grid; a Top 10 says its week).
- **Cards:** poster (the library's own when the title is there), Top 10 rank, one badge (in the library, partly,
  requested, downloading with a ring, stalled), title and one fact. Tap: the title sheet. Long press: Play on
  Jellyfin (titles in the library; opens the detail page) and Details.
- **The title sheet** (full screen on a phone, a centred dialog on a tablet): facts, genres, where it stands and where it
  streams, a download to the server with progress, size and time left, a request's state with Search again, the
  season checklist (missing seasons ticked, partial ones opt-in, available and requested ones locked), Request /
  Request N seasons, Play on Jellyfin, a **Trailer** button (when the server knows the title's YouTube trailer; it
  opens YouTube's app or the browser, nothing plays inside the app), and the overview. A request shows "Requested"
  at once and keeps it for a minute while the server catches up.
- **Home:** "Recommended for you" (library titles, normal cards) and the Discover service tiles, after the slot the
  admin chose (`home.position`), each only when the server turned it on.
- **Search:** after the library's results, "Not in your library" and "Request other seasons".

## How it works
- `DiscoverRepository` (`:core:common`) is implemented in `:core:network` (`discover/DefaultDiscoverRepository`) over
  the seam (`jellyboost/JellyboostApi`). `meta` is the Rows answer, read once per session; it stays `null` in `play`,
  on a stock server and offline, and every call is refused unsent there.
- `:feature:discover` holds the screen, the sheet, the cards and the view models; `:app`'s `FlavorDiscover` (`oss`, also compiled by `full`)
  registers `Routes.Discover`, shows the tab, and provides `LocalDiscoverSlots` for Home and Search. `play`'s
  `FlavorDiscover` registers nothing and provides `NoDiscoverSlots`.
- Live status: `DiscoverLiveFeed` reads `/Live` every 30 s while the screen is resumed and lays its statuses over every
  row, the sheet and the grids.
- The trailer id comes from `GET Discover/Trailer/{movie|tv}/{tmdbId}`, asked alongside the details when a sheet
  opens; `{}`, a failure or an id not shaped like a YouTube id leaves the button out (wave 6,
  `docs/features/trailer-previews.md`).
- TMDB artwork loads from `image.tmdb.org` with no Jellyfin header (`JellyboostAuthInterceptorTest`).

## Tests
`:core:network` `DiscoverRepositoryTest`, `DiscoverRepositoryStockServerTest`; `:feature:discover`
`DiscoverViewModelTest`, `TitleSheetControllerTest`, `SearchDiscoverViewModelTest`, `DiscoverFormatTest`,
`LiveOverlayTest`, and the instrumented `DiscoverA11yTest`; `:data` `HomeLayoutTest`; `:feature:home`
`HomeViewModelTest` (Discover cases); `:app` `FlavorDiscoverPlayTest` / `FlavorDiscoverOssTest`.
