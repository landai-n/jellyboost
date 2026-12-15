# M15 wave 5 — Discover: approved design and server contract

The server contract (Jellyboost 12.4 server and web, branch `port/12.4`) and the client rules wave 5 is built
from. Departures are in `DECISIONS.md` 2026-12-15 *M15 wave 5*.

Canvas (owner approved 2026-12-14): artifact slug `6fd459cd-d784-429e-81df-0496211f6ae6`
(boards Main, Service, TitleMovie, TitleSeries, States, HomeSearch, Tablet; notes in canvas.json).

## Android decisions on the canvas
- Discover = top-nav destination (compass icon after Search), only when `GET Jellyboost/Discover/Rows` = 200; 404 or 503 ⇒ absent. Offline ⇒ hidden.
- Title opens as a full-screen sheet on phone, centred dialog (up to 640dp wide, kept 24dp inside the system bars) on tablet — was a 440dp side sheet, changed after the device walk (DECISIONS 2026-12-15).
- No hover previews/trailers, no "Open on TMDB"; long-press a card ⇒ Play on Jellyfin / Details.
- Live status: poll `GET Live` every 30 s while the tab is resumed (no websocket — deferred).
- oss flavor only, as a separate module `:feature:discover` reached via `ossImplementation` (the classpath gate already lists it). Play: no destination, no Recommended for you, no Home tiles, no Search rows.
- canRequest=false ⇒ browse everything; Request/Search again replaced by "Ask an admin to allow requests."

## Screens (web behaviour + copy)
- Header "Discover", segmented Movies | Series (remembered; type change resets genre).
- Chip band: "Featured", then one chip per `services[]` (22dp logo tile on #141414 with 1px rgba(255,255,255,.12) inset, else first letter). Selected chip white-filled.
- Featured: "Downloading now" (Live.downloads by type, hidden empty), "Requested" (Live.requests), "Recommended for you" (`GET Recommendations?type=<t>&owned=false`, if rows.recommendations; no See all), configured rows of kind top10/new; none ⇒ "Nothing here yet." Skeletons until live+recs+first 3 rows answer (max 4 s).
- Service tab: all configured rows for provider+type, then "Full catalogue": genre chips ("All genres" + `GET Genres/{type}` sorted by name), sort menu Popular/Latest/Top rated (popular|recent|rated), grid `GET Catalog/{providerId}?type&sort&genre&page`, infinite, dedupe by mediaType:tmdbId.
- Row titles: top10 "Top 10 on {0}" + note "Week of {0}" (RowPage.week, day + long month); new "New on {0}"; recent "Just added to {0}"; popular "Popular on {0}". "See all" ⇒ grid of `GET Rows/{rowId}?page&type`. Empty/error row draws nothing.
- Card 112×168 phone (150×225 tablet), radius 12. Rank "#N" top-left (top10). Badge top-right 22dp: available #00a4dc circle black check (hidden on library recommendations and "Request other seasons"); partial dark scrim + #00a4dc check; requested dark scrim + white clock; downloading dark scrim + ring (#00a4dc arc over rgba(255,255,255,.22); queued/paused white .7 arc); stalled (download status warning|failed) #cf6679 circle dark warning glyph; missing no badge. Subtitle precedence: download ("Downloading · 42%" / "Queued" / "Paused"), request label, because ("Like {0}" / "Liked: {0}"), else "2024 · Movie|Series". Card a11y label "title, subtitle".
- Title sheet: hero backdrop (tmdb w1280) fading to bg, close X; poster overlapping; title; facts "2017 · Series · 4 seasons" / "2020 · Movie · 112 min"; first 3 genres; state line icon + label (available "In your library", partial "Partly in your library", requested "Requested", missing "Not on Jellyfin") + provider pills; DownloadPanel if download else RequestPanel if request; season checklist (series, when Request shown); error banner; actions: "Request" (movie: canRequest && status missing && !requestedYet) / "Request 1 season" / "Request {n} seasons", "Sending…" while pending; "Play on Jellyfin" (if jellyfinId; primary when no Request; opens the library detail page, does NOT play); hint "Ask an admin to allow requests."; overview. Details from `GET Details/{type}/{id}` laid over the card data; failure ⇒ stay with card data.
- Checklist: missing ticked, partial unticked opt-in, available/requested disabled; hint "{n} episodes" + status or "Downloading 42%". Empty selection disables the button. Snackbars: "Request sent", "Requested 1 season", "Requested {n} seasons". Local override status=requested for up to 60 s.
- RequestPanel: head = requestLabel ("Season 2 and season 3 · Not found yet"); "Requested by {0} on {1}" / "Requested on {0}"; notFound hint "No release found so far: the search goes on and the download will start as soon as one shows up."; unreleased hint "The download will start on its own once it is out."; "Search again" (canRequest && notFound; checklist of request.seasons when >1, all ticked) ⇒ snackbar "Searching again" / "Searching again for {0} seasons".
- DownloadPanel: "Downloading · 42%" (floored), 4dp bar, "1.2 GB of 2.8 GB · 12 min left, around 14:04"; entries each name ("Season 2, Season 3 · 12 episodes" or release title), bar, "status · percent · details". Entry statuses: downloading "Downloading", paused "Paused", queued|delay "Queued", completed "Importing", warning "Stalled", failed "Failed". ETA: "{0} min left" / "{h} h {mm} left" / "{n} days left" (≥48 h), "{left}, around {time}" (short weekday if not today), "almost done" when past. Sizes decimal units.
- Season labels: "Season 3"; "Season 2 and season 3"; contiguous ≥3 "Seasons 3 to 12"; else "Seasons 1, 3 and 5".
- Errors: "Could not load this row. The server did not answer." banner; empty "Nothing here yet."; loading spinner "Loading…".
- Home (oss): `rows.home {show, position, recommendations}`; extras = [Recommended for you (if recommendations)] + [Discover tiles (if show and services non-empty)] inserted at `position>=0 ? min(position+1, n) : n` within HomeLayoutRepository ordering. Recommended for you = `GET Recommendations?type=all&owned=true` ⇒ jellyfinIds fetched as normal library items, server order, normal home cards. Discover tiles: title "Discover" ›, 16:9 tiles with logo (w300) on a 135° #262a33→#14161b plate, name below; tap ⇒ Discover on that service.
- Search (oss): under library results when a query exists: `GET Search?query&type=movie` + `type=tv` page 1; rows "Not in your library" (status != available, by popularity desc, ≤20) and "Request other seasons" (series with status available, ≤20, available badge hidden). Tap ⇒ title sheet.

## API (all `[Authorize]`, camelCase, under `/Jellyboost/Discover`)
- GET `Rows` ⇒ `{rows:[{id,kind:"top10|new|recent|popular",providerId,providerName,mediaType:"all|movie|tv"}], services:[{providerId,name,logoPath}], home:{show,position,recommendations}, canRequest, recommendations, region}`
- GET `Rows/{rowId}?page=1&type=movie|tv` ⇒ RowPage; 404 unknown row.
- GET `Live` ⇒ `{downloads:[DiscoverItem], requests:[DiscoverItem], statuses:{available:["movie:1"], partial:[...], requested:[...]}}` (absent from all = missing).
- GET `Catalog/{providerId}?type&sort&genre&page` (page 1-500) ⇒ RowPage; GET `Search?query&type&page` (query ≤200) ⇒ RowPage; GET `Genres/{movie|tv}` ⇒ `[{id,name}]`; GET `Details/{type}/{tmdbId}` ⇒ `{item, tagline, genres:[..], runtime, providers:[..], seasons:[{seasonNumber,name,episodeCount,status}]}` (no season 0); GET `Recommendations?type=movie|tv|all&owned=bool` ⇒ RowPage (≤40, one page).
- POST `Request` / POST `Search` body `{mediaType:"movie|tv", tmdbId, seasons:[..]|null}` (null/empty = all) ⇒ `{message:"ok"}`; 400/403 ("You are not allowed to request titles: ask an administrator.")/409 (e.g. "This movie is already available.", "This title is not waiting for a download.", "Season {n} is not waiting for a download.")/503.
- RowPage `{items:[DiscoverItem], page, totalPages, week?}`; next page while page < totalPages.
- DiscoverItem `{tmdbId, mediaType, title, year, posterPath, backdropPath, overview, voteAverage, popularity, rank, status:"available|partial|requested|missing", jellyfinId, posterImageTag, download:{…DownloadEntry, entries:[DownloadEntry]}|null, request:{state:"unreleased|searching|notFound", requestedAt, requestedBy, seasons}|null, because, becauseFavorite}`
- DownloadEntry `{title, status:"queued|downloading|paused|delay|completed|warning|failed", progress:0..1, size, sizeLeft, eta, seasons, episodes}`
- Errors `{message}`; 401 no user; 403; 404; 409; 502 upstream; 503 not configured (treat as absent).
- Images: library title (jellyfinId+posterImageTag) ⇒ `/Items/{id}/Images/Primary?tag=..&maxWidth=400&quality=90` with normal auth; else `https://image.tmdb.org/t/p/w342{posterPath}`; backdrop w1280; logos w300. TMDB requests carry NO auth header (pinned by a test).
