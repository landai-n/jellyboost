# DECISIONS.md — divergence & decision log

Governance rule (see `docs/PLAN.md`): every non-trivial implementation decision is checked
against the plan. Any divergence is recorded here **before or with** the diverging change.

## Entry template

```
## YYYY-MM-DD — <short title>
- **Scope:** <files/feature affected>
- **Plan said:** <what docs/PLAN.md specifies>
- **Done instead:** <what was actually done>
- **Reason:** <why>
```

---

## 2026-07-28 — compileSdk 37 (targetSdk stays 36)
- **Scope:** `gradle/libs.versions.toml`, `build-logic/convention` (all Android modules)
- **Plan said:** "minSdk 26, compile/targetSdk 36".
- **Done instead:** `compileSdk = 37` (SDK platform `android-37.1` installed via `sdkmanager`); `targetSdk` and `minSdk` unchanged at 36 / 26.
- **Reason:** The current AndroidX stack pinned for M0 (Compose BOM 2026.06.01, `androidx.core` ≥ 1.18, `lifecycle` ≥ 2.11, `androidx.hilt` 1.4.0) publishes AAR metadata requiring `compileSdk ≥ 37`; building against 36 fails `checkDebugAarMetadata`. Holding compileSdk at 36 would have meant pinning Compose/lifecycle/core roughly a year back on day one. `compileSdk` only selects the compile-time `android.jar`, it does not change runtime behaviour — the behavioural contract (`targetSdk 36`) and device reach (`minSdk 26`) are exactly as planned.

## 2026-07-28 — androidx.hilt 1.4.0 and androidx.lifecycle 2.11.0
- **Scope:** `gradle/libs.versions.toml`
- **Plan said:** M0 brief pinned `androidx.hilt 1.3.0` ("verify latest 1.x on Google Maven") and `lifecycle 2.9.4`.
- **Done instead:** `androidx.hilt 1.4.0` and `androidx.lifecycle 2.11.0`.
- **Reason:** 1.4.0 is the current stable `androidx.hilt` on Google Maven (checked 2026-07-28). Lifecycle: Compose BOM 2026.06.01 constrains `lifecycle-runtime-compose` / `lifecycle-viewmodel-compose` to 2.11.0, which drags the whole lifecycle group up; the catalog now declares what actually resolves instead of leaving a silently-overridden 2.9.4. All other pinned versions (Media3 1.9.0 + ffmpeg-decoder 1.9.0+1, jellyfin-sdk 1.8.12, Hilt 2.60.1, Room 2.8.4, Coil 3.4.0, coroutines 1.11.0, serialization 1.11.0, work 2.10.5, activity 1.11.0, Timber 5.0.1, desugar 2.1.5) resolve exactly as pinned.

## 2026-07-28 — AGP 9 built-in Kotlin: no `org.jetbrains.kotlin.android` plugin
- **Scope:** `build-logic/convention` (`AndroidApplicationConventionPlugin`, `AndroidLibraryConventionPlugin`)
- **Plan said:** Standard Kotlin Android module setup (implied `kotlin-android` plugin per module).
- **Done instead:** Android modules apply only `com.android.application` / `com.android.library`; Kotlin support comes from AGP 9's built-in Kotlin. AGP 9.3.1 hard-fails if `org.jetbrains.kotlin.android` is also applied. Pure-JVM `:core:common` still uses `org.jetbrains.kotlin.jvm`.
- **Reason:** Forced by AGP 9. Same arrangement the reference app (jellyfin-android) uses on AGP 9.3.1.

## 2026-07-28 — Media3 pinned to 1.9.0 (ffmpeg-decoder pairing)
- **Scope:** `gradle/libs.versions.toml`, `:player`
- **Plan said:** Media3 1.10.1 **iff** `org.jellyfin.media3:media3-ffmpeg-decoder` has a matching build, otherwise pin down to the newest version with a matching decoder.
- **Done instead:** Media3 `1.9.0` + `media3-ffmpeg-decoder 1.9.0+1` (latest published decoder; verified on Maven Central 2026-07-28; 1.9.4 exists for Media3 but has no decoder build). Not pairing decoder 1.9.0+1 with Media3 1.9.4 because the decoder links against Media3-internal APIs that are not guaranteed patch-stable.
- **Reason:** This is the plan's own prescribed fallback; recorded here because the concrete version differs from the number written in the plan.

## 2026-07-28 — M2: `HomeViewModel` is not `@HiltViewModel` yet
- **Scope:** `feature/home/.../HomeViewModel.kt`
- **Plan said:** M2 delivers the Home screen + ViewModel; ViewModels are Hilt-injected throughout.
- **Done instead:** `HomeViewModel` has an `@Inject` constructor but deliberately *no* `@HiltViewModel` annotation. `HomeScreen` takes the ViewModel as a parameter instead of calling `hiltViewModel()`.
- **Reason:** M2 was built on a worktree branch in parallel with M1. `@HiltViewModel` makes the ViewModel reachable from the `:app` Hilt component, which then requires the `org.jellyfin.sdk.api.client.ApiClient` binding that lives in `:core:network` — M1's scope, absent on this branch. Verified empirically: adding the annotation fails `assembleDebug` with `[Dagger/MissingBinding] org.jellyfin.sdk.api.client.ApiClient cannot be provided`. Providing a second `ApiClient` binding from `:data` would collide with M1's at integration, so the annotation is deferred. **Integration step:** once `:core:network` provides `ApiClient`, add `@HiltViewModel` to `HomeViewModel` and wire `HomeScreen(viewModel = hiltViewModel(), …)` into the `:app` NavHost. The `@Binds JellyfinRepository → OnlineJellyfinRepository` module in `:data` is already in place and is inert until something requests it.

## 2026-07-28 — M2: `testDebugUnitTest` alias in `:core:common`
- **Scope:** `core/common/build.gradle.kts`
- **Plan said:** `/verify` runs `./gradlew ktlintCheck detekt testDebugUnitTest assembleDebug`; unit tests accompany every repository/ViewModel/mapper.
- **Done instead:** `:core:common` registers a `testDebugUnitTest` task that simply depends on `test`.
- **Reason:** `testDebugUnitTest` is an Android-variant task. `:core:common` is a pure-JVM module whose test task is `test`, so its tests were silently excluded from the quality gate — a test that never runs is worse than no test. The alias makes the existing gate command cover the module without changing the command or the convention plugins.

## 2026-07-28 — M2: home-scope repository only, no Room write-through
- **Scope:** `data/.../JellyfinRepository.kt`, `OnlineJellyfinRepository.kt`
- **Plan said:** `OnlineJellyfinRepository` — SDK calls, write-through to Room (`source=BROWSE_CACHE`).
- **Done instead:** M2 implements the four home-screen calls (`getUserViews`, `getResumeItems`, `getNextUp`, `getLatestMedia`) as pure network reads, with the missing write-through documented in the class KDoc.
- **Reason:** The Room browse cache, `OfflineJellyfinRepository` and `DelegatingJellyfinRepository` are M6 deliverables; adding a half-built cache in M2 would have to be rewritten there. No behaviour is lost — M2 is the online-only milestone.

## 2026-07-28 — Pre-approved design choices (marked [D] in the plan)
Seeded from the approved plan; listed for traceability, no divergence:
- minSdk 26 (not 21).
- Single `ItemEntity` table with structured columns + `BaseItemDto` JSON blob (not Findroid's 4 typed tables).
- `DownloadEntity` primary key = itemId (one download per item).
- Download pipeline: OkHttp + WorkManager + Room (not system `DownloadManager`).
- Default download storage: app-private `getExternalFilesDir(null)/downloads`; SAF/SD optional; storage-location change only when no downloads exist (MoveStorageWorker deferred).
- Hardware-probed DeviceProfile (jellyfin-android style), NOT Findroid's permissive "direct play all" profile; external-player and web-codec code paths dropped.
- Offline browse scope: downloaded items only (cached parents of downloaded items still open).
- User-data sync conflict: most-recent-wins (compare `lastPlayedDate`/`updatedAt`).
- Navigation: bottom nav bar (Home / Libraries / Search / Downloads), Settings behind avatar.

## 2026-07-28 — no `getCurrentUser` round-trip after authentication
- **Scope:** `:core:network` (`AuthRepository.loginWithPassword` / `loginWithQuickConnect`)
- **Plan said:** Login screen: "password: `authenticateUserByName`; Quick Connect: … `authenticateWithQuickConnect`; **then `getCurrentUser`**".
- **Done instead:** The user is taken straight from `AuthenticationResult.user` (a full `UserDto`, including `policy`); `getCurrentUser` is not called.
- **Reason:** In SDK 1.8.12 `AuthenticationResult` already carries the complete `UserDto` — id, name, `primaryImageTag` and `policy.enableContentDownloading`, which is the one field M1's DoD needs (risk #4). A second call would return the same object at the cost of a round-trip on the slowest screen in the app (first contact with a possibly-remote server). `getCurrentUser` stays available for later refreshes (e.g. re-checking policy at session restore).

## 2026-07-28 — sign-out keeps server/user rows in Room
- **Scope:** `:core:network` (`SessionRepository.signOut`)
- **Plan said:** Settings: "sign out (clears SecureCredentialStore, optional delete downloads)".
- **Done instead:** Sign-out reports the session ended to the server (best effort), clears `SecureCredentialStore`, drops the token from the `ApiClient` and sets `SessionState.LoggedOut`. `ServerEntity` / `ServerAddressEntity` / `UserEntity` rows are left in place.
- **Reason:** The plan only mandates clearing the credential store, and those rows hold no secrets (`UserEntity` has no token column by design). Keeping them means re-signing-in on the same server skips discovery entirely, and keeps any `DOWNLOAD`-sourced item rows' foreign keys intact for the "optional delete downloads" path. Session restore treats a stored token whose rows are missing as inconsistent and discards the token, so the reverse case is still safe.

## 2026-07-28 — the resolved server travels between auth screens in a holder, not in the route
- **Scope:** `:feature:auth` (`PendingServerStore`, `ServerSetupViewModel`, `LoginViewModel`), `:core:common` (`Routes.Login` left argument-free)
- **Plan said:** "Screens (type-safe Navigation Compose routes in `:core:common`)" — the implied mechanism for passing data between destinations is a route argument.
- **Done instead:** `Routes.Login` stays a parameterless `@Serializable data object`. `ServerSetupViewModel` writes the successfully resolved `ResolvedServer` into an auth-feature-internal `@Singleton PendingServerStore`, and `LoginViewModel` reads it on init (navigating back to ServerSetup when it is empty).
- **Reason:** `ResolvedServer` is a `:core:network` model carrying a `java.util.UUID`; making it a route argument would either force a `kotlinx.serialization` dependency and a `NavType` onto a network model, or push four loose primitives (`serverId`, `name`, `version`, `address`) into `:core:common` — leaking transport details into the shared routes module and putting a full server URL into the back-stack `Bundle`/saved state. The holder keeps `Routes` clean, keeps the two auth screens the only code that knows about `ResolvedServer`, and is cleared on successful sign-in. The trade-off (state not restored across process death mid-login) is acceptable: an un-restored login simply bounces back to ServerSetup, which is the same thing a re-probe would do.

## 2026-07-28 — temporary Home placeholder with sign-out lives in `:app`
- **Scope:** `:app` (`HomePlaceholderScreen`)
- **Plan said:** Home is a `:feature:home` screen (M2); sign-out belongs to the Settings screen (M9).
- **Done instead:** `:app` hosts a `HomePlaceholderScreen` composable showing the signed-in user/server/version plus a temporary "Sign out" button wired to `SessionRepository.signOut()`.
- **Reason:** M1's definition of done requires session restore and sign-out to be exercisable on device, but neither `:feature:home` nor `:feature:settings` exists yet. Putting the placeholder in `:app` (rather than pre-empting `:feature:home`'s design) keeps the throwaway code in the module that will keep the NavHost anyway; it is deleted when `:feature:home` lands in M2 and sign-out moves to Settings in M9. KDoc on the composable records that.

## 2026-07-28 — M1 auth screens styled with plain Material 3, `:core:ui` frozen
- **Scope:** `:feature:auth` (ServerSetup/Login screens), `:core:ui` (untouched)
- **Plan said:** `:core:ui` provides the design system — "Theme (`#101010` bg, `#202020` surface, `#00A4DC` primary, `#AA5CC3→#00A4DC` gradient)" plus shared components — and M2 is "Design system + Home (online)"; feature screens build on it.
- **Done instead:** The M1 auth screens are self-contained inside `:feature:auth` using plain Material 3 defaults (dark colors hardcoded locally where needed); nothing in `:core:ui` is created or modified. Existing read-only usage of `JellyfinTheme` from M0 stays.
- **Reason:** User directive (2026-07-28): the design system is being built on a parallel M2 branch, and touching `:core:ui` from M1 would create merge conflicts. The auth screens will be restyled onto the design system at M2 integration.

## 2026-07-28 — SLF4J binding added for the jellyfin SDK, and cleartext/user-CA network policy
- **Scope:** `gradle/libs.versions.toml`, `core/network/build.gradle.kts`, `build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/network_security_config.xml`
- **Plan said:** Neither point is mentioned; the plan lists `:core:network` dependencies and assumes discovery/login simply work.
- **Done instead:** (a) `runtimeOnly("uk.uuid.slf4j:slf4j-android:2.0.17-0")` on `:core:network`; (b) `:app` declares `android:networkSecurityConfig="@xml/network_security_config"` with `cleartextTrafficPermitted="true"` and `system` + `user` trust anchors, mirroring jellyfin-android's own file.
- **Reason:** Both were found by running M1's screens on the test tablet, and both silently broke the milestone's DoD:
  - jellyfin-sdk 1.8.12 logs through `io.github.oshai:kotlin-logging` 7.x, whose Android variant delegates to SLF4J. With no binding on the runtime classpath, `LocalServerDiscoveryKt.<clinit>` threw `NoClassDefFoundError: org.slf4j.LoggerFactory`, so UDP discovery produced nothing at all. `uk.uuid.slf4j:slf4j-android` is the maintained SLF4J-2.x Android binding and routes SDK logs to Logcat; it is `runtimeOnly`, so no SLF4J API leaks into our source.
  - `targetSdk 36` forbids cleartext by default, so probing the discovered `http://192.168.1.10:8096` failed with `UnknownServiceException: CLEARTEXT communication ... not permitted`. Self-hosted Jellyfin servers are overwhelmingly plain HTTP on a LAN (or HTTPS behind a user-installed CA), which is exactly why jellyfin-android ships the same configuration.
- **Follow-up:** the SLF4J binding calls `android.util.Log`, which is a throwing stub in local unit tests, and MockK's own SLF4J logger goes down with it. The root `build.gradle.kts` therefore excludes `uk.uuid.slf4j:slf4j-android` from every `*UnitTestRuntimeClasspath`; SLF4J then falls back to its no-op provider there, which is what unit tests want anyway.
- **Correction (2026-07-30, audit SEC-01):** the causal claim above is imprecise. `kotlin-logging-android` declares no SLF4J dependency of its own, so the binding was the sole thing dragging `org.slf4j:slf4j-api` onto the classpath — the `NoClassDefFoundError` was the missing *API*, not the missing binding. What discovery needs is the API plus any provider; the SEC-01 fix therefore splits the classpath (`debugRuntimeOnly` android binding, `releaseRuntimeOnly` `slf4j-nop`) so release keeps the API but the SDK's request-URL logging goes nowhere.

## 2026-07-28 — Home row limits and filters follow jellyfin-web, not the plan's row sizes
- **Scope:** `:data` (`JellyfinRepository`, `OnlineJellyfinRepository`), home rows
- **Plan said:** Home uses "`getResumeItems(limit=20)`, `getNextUp(limit=20)`" (Screens table).
- **Done instead:** Resume limit 12 and Next Up limit 24, plus request filters jellyfin-web sends and the plan does not mention: `mediaTypes=Video` on resume, and `enableResumable=false` + `nextUpDateCutoff=now-365d` (web's default "Days in Next Up") on next-up.
- **Reason:** The M2 DoD is "side-by-side vs jellyfin-web home — same rows/items/order", verified on device against the same account. With the plan's parameters the app showed 8 extra Continue Watching items (web caps at 12), and Next Up contained in-progress episodes (Malcolm S1:E2, Emily in Paris S5:E1) plus stale series (Key & Peele, Squid Game) that web filters out. Matching web's actual request parameters is the only way to satisfy the DoD by construction; the DoD outranks the plan's illustrative row sizes.

## 2026-07-28 — filter facets come from `getQueryFiltersLegacy`, not `getQueryFilters`
- **Scope:** `:data` (`JellyfinRepository.getFilterFacets`, `OnlineJellyfinRepository`), `:core:common` (`FilterFacets`), `:feature:library` filter sheet
- **Plan said:** LibraryGrid: "filter sheet `getQueryFilters`" (Screens table).
- **Done instead:** `filterApi.getQueryFiltersLegacy(parentId, includeItemTypes)`, mapped onto a new `FilterFacets(genres, years, officialRatings)` domain model.
- **Reason:** In jellyfin-sdk 1.8.12 the modern `getQueryFilters` returns `QueryFilters(genres: List<NameGuidPair>, tags: List<String>)` — no years and no official ratings. The filter sheet the plan asks for is genres **and** years, and only `QueryFiltersLegacy(genres, tags, officialRatings, years)` carries them, which is why jellyfin-web itself still calls the legacy endpoint for its year filter. One request instead of two, and the domain model hides which endpoint it came from, so moving to a future combined endpoint touches one function.

## 2026-07-28 — the library grid gets its own route rather than reusing `Routes.Library`
- **Scope:** `:core:common` (`Routes`), `:feature:library`
- **Plan said:** "Screens (type-safe Navigation Compose routes in `:core:common`)"; the routes file has carried an unused `Routes.Library(libraryId)` since M0.
- **Done instead:** Appended `Routes.LibraryGrid(libraryId: String, libraryName: String)` in an `// M3 — library & search` section at the end of `Routes`; `Routes.Library` is left untouched and still unused. Search reuses the existing top-level `Routes.Search`.
- **Reason:** Two constraints. (a) The grid's top bar must render the library name before the first page arrives; re-fetching `getUserViews` to resolve one string would put a network round trip in front of every library open, and the name is already on screen in the row the user tapped. (b) M3 and M4 are being built in parallel worktrees against the same `Routes.kt`, so this milestone's edits there are strictly append-only — rewriting `Routes.Library`'s signature in place would conflict with M4. The orchestrator can collapse `Library` into `LibraryGrid` at integration if it prefers; nothing depends on `Routes.Library`.

## 2026-07-28 — library grid asks for MOVIE and SERIES regardless of the library's collection kind
- **Scope:** `:feature:library` (`LibraryUiState.GRID_ITEM_TYPES`), `Routes.LibraryGrid`
- **Plan said:** LibraryGrid: "`getItems(parentId, includeItemTypes, recursive, …)`" — which item types is left open.
- **Done instead:** Every library is paged with `includeItemTypes = [MOVIE, SERIES]`, and the route therefore does not carry the library's `CollectionKind`.
- **Reason:** A movie library answers such a request with movies and a TV library with series, so one type list serves both and produces exactly the top-level titles jellyfin-web's library view shows (no seasons or episodes leaking in through `recursive = true`). The alternative — passing `CollectionKind` through the route — would make a `:core:common` enum part of the navigation surface for no behavioural gain.
## 2026-07-28 — M4: dedicated mark-played / favourite endpoints, `updateItemUserData` only for positions
- **Scope:** `:data` (`userdata/UserDataRepositoryImpl`)
- **Plan said:** "if online push `itemsApi.updateItemUserData(UpdateUserItemDataDto(...))`, clear flag on success" (Data layer → `UserDataRepositoryImpl`).
- **Done instead:** `setPlayed` pushes via `playStateApi.markPlayedItem` / `markUnplayedItem`, `setFavorite` via `userLibraryApi.markFavoriteItem` / `unmarkFavoriteItem`; only `setPosition` uses `itemsApi.updateItemUserData`, and it sends the item's **full** desired state (position, played, favourite, lastPlayedDate) rather than a position-only DTO.
- **Reason:** `POST /UserItems/{id}/UserData` merges the DTO it is given, and the exact null-handling of that merge is a server implementation detail we would otherwise be betting the milestone's DoD on ("mark played → appears in jellyfin-web"). The four dedicated endpoints are the ones jellyfin-web itself calls for these two actions and have unambiguous semantics. `updateItemUserData` is kept for the position write — the one operation with no dedicated endpoint outside the playback-reporting triad (M5) — and made idempotent by sending the whole state. The local-first contract, the event bus, the `toBeSynced` flag and the retry are exactly as the plan specifies; only the wire call for two of three operations differs.

## 2026-07-28 — M4: `getItem` passes no `fields` list
- **Scope:** `:data` (`OnlineJellyfinRepository.getItem`)
- **Plan said:** ItemDetail uses "full `getItem` re-fetch w/ fields incl. MEDIA_SOURCES/STREAMS/CHAPTERS/TRICKPLAY".
- **Done instead:** `userLibraryApi.getItem(itemId)` is called with no field selection at all.
- **Reason:** `/Users/{userId}/Items/{itemId}` has no `fields` parameter — it is the one endpoint that always serialises the complete field set (media sources, streams, chapters, trickplay, people, taglines, genres, overview), which is why jellyfin-web uses it to open an item. The plan's intent ("detail is full, lists are lean") is satisfied by construction; there is simply nothing to pass. Recorded so the absent parameter list is not later read as an oversight.

## 2026-07-28 — M4: `Person` / `PersonKind` added to `:core:common`
- **Scope:** `:core:common` (`model/Person.kt`, `model/JellyfinItem.kt`), `:data` (`ItemMapper`)
- **Plan said:** `:core:common` holds "domain models (`JellyfinItem`, `UserData`, `ItemQuery`, `FilterOptions`, `DownloadState`)".
- **Done instead:** Adds `Person` and `PersonKind`, plus five detail-only fields on `JellyfinItem` (`taglines`, `childCount`, `premiereDate`, `studios`, `people`) and two derived properties (`runtimeMinutes`, `remainingMinutes`).
- **Reason:** The detail screen the plan specifies needs the `PEOPLE` and `TAGLINES` item fields the plan also specifies, and the hard rule is that no `BaseItemDto` crosses a repository boundary — so the credits need a domain type. Everything added is additive with defaults, so no existing call site changes. The model list in the plan is illustrative rather than exhaustive (it already omits `LibraryView`, added at M2).

## 2026-07-28 — Downloads tab deferred to M7; bottom nav bar ships with three tabs
- **Scope:** `:app` (`AppScaffold`)
- **Plan said:** "Navigation: bottom nav bar Home / Libraries / Search / Downloads; Settings behind top-bar avatar."
- **Done instead:** The M3/M4 integration pass wires `AppScaffold`'s `NavigationBar` with only Home, Libraries and Search. `Routes.Downloads` already exists in `:core:common` (seeded at M0) but is not added as a tab.
- **Reason:** `:feature:downloads` and the download pipeline it renders are M7 scope and do not exist yet; a fourth tab pointing at nothing would either crash or need a placeholder screen nobody asked for. Adding the tab is a one-line change in `AppScaffold` once M7 lands — `Routes.Downloads` is already there waiting for it.

## 2026-07-28 — M4: Play and Download buttons raise a message instead of acting
- **Scope:** `:feature:detail` (`ItemDetailViewModel`, `res/values/strings.xml`)
- **Plan said:** ItemDetail carries "Play/Resume, Download, Mark played, Favorite".
- **Done instead:** *Mark played* and *Favorite* are fully live. *Play/Resume* and *Download* are drawn and enabled, and show a snackbar ("Playback arrives in M5." / "Downloads arrive in M7.").
- **Reason:** The milestone list puts playback in M5 and the download pipeline in M7; neither exists yet. A disabled button reads as "broken" and a silent no-op is worse, so the buttons say what is actually true. The two handlers are one line each to repoint once `:player` and `:data:downloads` land.

## 2026-07-28 — M3 DoD: >500-item paging verified at 184 items on device + 520 items by unit test
- **Scope:** M3 milestone verification (no code change)
- **Plan said:** "**M3 Library grid + Search** (Paging 3, sort/filter). Verify: >500-item library scrolls clean, one request per page."
- **Done instead:** The scroll-clean/one-request-per-page property was walked on the device against the largest library the test server has — Films, 184 items (test-server' Séries library has 28 top-level items): full scroll to the bottom produced exactly one request per page at offsets 0/50/100/150, each requested once (logcat-verified). The >500-item scale itself is pinned by `OnlineJellyfinRepositoryPagingTest`, which drives the same `ItemPagingSource`/`Pager` configuration through a fake 520-item library and asserts exactly 11 page requests with no duplicates.
- **Reason:** No library with more than 500 top-level items exists on the only available server, and inflating the user's real library with dummy media to satisfy the letter of the DoD would mutate their data (out of bounds for verification). The device walk proves the end-to-end request discipline; the unit test proves the same code path holds at the DoD's scale.

<!-- ===== M6 — Offline read path (append-only block) ===== -->

## 2026-07-28 — M6: the `datePlayed` timezone fix also corrects the *read* path
- **Scope:** `:data` (`SdkDateTime.kt`, `userdata/UserDataRepositoryImpl`, `mapper/ItemMapper`) and their tests
- **Plan said:** Nothing about date encoding; STATUS.md's "Known issues" asked only for the write path to be fixed (`datePlayed`/`lastPlayedDate` went out as UTC wall-clock with the device's offset appended, so a 17:22 UTC event was stored two hours early).
- **Done instead:** Both directions were fixed, behind one pair of helpers (`Instant.toSdkDateTime()` / `LocalDateTime.toSdkInstant()`). `ItemMapper` no longer reads `premiereDate` / `lastPlayedDate` as UTC either.
- **Reason:** Verified against the SDK bytecode (jellyfin-sdk 1.8.12, `org.jellyfin.sdk.model.serializer.DateTimeSerializer`): `serialize` is `value.atZone(ZoneId.systemDefault()).format(ISO_OFFSET_DATE_TIME)` and `deserialize` is `ZonedDateTime.parse(text).withZoneSameInstant(systemDefault).toLocalDateTime()`. Every SDK `LocalDateTime` is therefore **local wall-clock time**, in *both* directions — the read path carried the same off-by-the-local-offset bug, just inverted. Fixing only the write half would leave M8's most-recent-wins sync comparing a now-correct local timestamp against a server timestamp that is still two hours out, which is the precise scenario the fix exists for. The tests pin a non-UTC default zone (`Europe/Paris`) so a regression cannot pass on a UTC machine.

## 2026-07-28 — M6: the offline library grid sorts by name only
- **Scope:** `:core:database` (`ItemDao.pagingDownloaded`), `:data` (`OfflineJellyfinRepository.getItems`)
- **Plan said:** LibraryGrid — "Offline: `ItemDao.pagingDownloaded` behind same Pager", with the online grid supporting `sortBy`/`sortOrder` over six sort keys.
- **Done instead:** The offline query honours `ItemQuery.sortOrder` (ascending/descending) but always sorts on `sortName`; `SortBy.DATE_CREATED`, `PREMIERE_DATE`, `COMMUNITY_RATING`, `RUNTIME` and `RANDOM` fall back to name ordering offline.
- **Reason:** SQLite cannot bind a sort *column*, so each extra key is another `CASE WHEN … END` arm — six keys × two directions is a statement nobody can read, for a list that offline holds only the handful of items the user downloaded. Name ordering is what the grid opens with, and the sort menu still works online. Extending the query is a local change if the downloads list ever grows large enough to matter.

## 2026-07-28 — M6: offline paging reuses `ItemPagingSource`, not a Room `PagingSource`
- **Scope:** `:data` (`OfflineJellyfinRepository.getItemsPaged`), `:core:database` (`ItemDao.pagingDownloaded` returns `List<ItemEntity>`)
- **Plan said:** "Offline: `ItemDao.pagingDownloaded` behind same Pager."
- **Done instead:** The DAO exposes a plain `LIMIT`/`OFFSET` suspend query, and the offline `Pager` is fed by the same `ItemPagingSource` the online grid uses rather than by a Room-generated `PagingSource`.
- **Reason:** "Behind the same Pager" is satisfied more literally this way — one paging implementation, one set of key/offset edge cases, already covered by `ItemPagingSourceTest`. It also keeps the offline grid unit-testable on the JVM: a Room `PagingSource` can only be exercised by an instrumented test, and this milestone was built without device access. `room-paging` stays on the classpath for M7 if the download queue wants it.

## 2026-07-28 — M6: a 10-second ceiling on every online repository call
- **Scope:** `:data` (`DelegatingJellyfinRepository.ONLINE_CALL_TIMEOUT_MS`)
- **Plan said:** "Must not hang: server-down with Wi-Fi up degrades via the 3s probe, not a 30s socket timeout" — the probe is named as the mechanism.
- **Done instead:** The probe is implemented exactly as specified (3 s per candidate address, on network change / app resume / reported failure) **and** every online call is additionally wrapped in `withTimeoutOrNull(10_000)`, which on expiry reports the failure and answers from the cache.
- **Reason:** The probe can only demote a server it has had a chance to test. A call already in flight when the server dies is not covered by it and would still sit on the SDK's own 30-second socket timeout — the exact symptom the definition of done rules out. The ceiling closes that window without replacing the plan's mechanism; 10 s is far above any real list request and far below the timeout it protects against.

## 2026-07-28 — M6: force-offline toggle lives in the home top-bar overflow menu
- **Scope:** `:app` (`HomeRoute`, `ConnectionViewModel`, `res/values/strings.xml`)
- **Plan said:** "Navigation: … Settings behind top-bar avatar"; the full Settings screen is M9.
- **Done instead:** The home top bar's sign-out icon became an overflow (⋮) menu holding *Offline mode* (a switch) and *Sign out*. Both move to Settings at M9.
- **Reason:** M6 ships the preference and the state machine behind it, but `:feature:settings` is empty until M9 and the avatar affordance needs the user-image work that comes with it. A setting with no way to reach it cannot be verified on the device, and the overflow menu is where the existing temporary sign-out action already lived (DECISIONS.md 2026-07-28, "temporary Home placeholder with sign-out lives in `:app`"). Two entries to delete when Settings lands.

## 2026-07-28 — M6: the offline banner sits above the bottom navigation bar
- **Scope:** `:app` (`AppScaffold`)
- **Plan said:** "the single app-wide `OfflineBanner` in `AppScaffold`" — placement unspecified.
- **Done instead:** The banner is rendered in the outer `Scaffold`'s `bottomBar` slot, stacked directly above the `NavigationBar`.
- **Reason:** The app's inset contract (documented on `AppScaffold` since the M3/M4 integration pass) is that the outer scaffold consumes *no* system-bar insets and every screen pads its own `TopAppBar`. A top-anchored banner would therefore either draw under the status bar or push a second status-bar padding onto the screen beneath it. The bottom slot has no such interaction, is visible on every destination including the ones with no navigation bar, and keeps the notice next to the thumb.

## 2026-07-28 — M6: offline `getSimilarItems` is empty, and `AppPreferences` exposes only the offline flag
- **Scope:** `:data` (`OfflineJellyfinRepository.getSimilarItems`), `:core:datastore` (`AppPreferences`)
- **Plan said:** ItemDetail lists "`getSimilarItems`" among its calls; `:core:datastore` is described as holding "`AppPreferences` (DataStore)" with keys for Wi-Fi-only downloads, max bitrate and storage location already named in `PreferenceKeys`.
- **Done instead:** (a) `getSimilarItems` returns an empty list offline rather than approximating a recommendation from the downloaded items; (b) `AppPreferences` declares only `forceOffline`.
- **Reason:** (a) "More like this" is a server-side recommendation over the *whole* library. The two or three downloads that happen to share a genre are not that, and presenting them as such is a worse answer than an absent row — the detail screen already renders no row for an empty list. (b) The other three preferences have no consumer until M7/M9; declaring accessors nothing reads would be dead API on the one interface every module can see. The keys stay in `PreferenceKeys` as the placeholder they were.

## 2026-07-28 — M6: no Room migration test (no instrumented-test infrastructure yet)
- **Scope:** `:core:database` (schema v3, `@AutoMigration(2, 3)`)
- **Plan said:** "unit tests accompany every repository/ViewModel/mapper"; migrations are implied to be exercised.
- **Done instead:** v3 is a purely additive `@AutoMigration` with its schema exported to `core/database/schemas/…/3.json` and validated by Room at compile time, but there is no `MigrationTestHelper` test.
- **Reason:** No module in this project has an `androidTest` source set, and `MigrationTestHelper` only runs on a device. Standing that infrastructure up is a piece of work of its own; meanwhile the additive-only shape of v1→v2→v3 is exactly what Room's auto-migration verifies. Worth revisiting at M10 (release hardening), when the first non-additive schema change becomes likely.

<!-- BEGIN M5 (playback) — appended by the M5 worktree; keep as one block when merging -->

## 2026-07-28 — M5: the player UI drives the shared ExoPlayer directly, not a MediaController
- **Scope:** `:player` (`session/ExoPlayerHandle`, `session/PlaybackService`, `ui/PlayerViewModel`)
- **Plan said:** "hosted in `PlaybackService : MediaSessionService` (background/PiP/notification), Compose `PlayerScreen` **via MediaController**".
- **Done instead:** `ExoPlayerHandle` is a `@Singleton` owning one `ExoPlayer`. `PlaybackService : MediaSessionService` wraps *that same instance* in a `MediaSession` — so background playback, the media notification, media buttons and audio focus are all still the service's job, exactly as planned. What changed is the UI side: `PlayerViewModel` talks to the player in-process through the `PlayerHandle` seam instead of connecting a `MediaController` to the session.
- **Reason:** `MediaItem.toBundle()` deliberately omits `localConfiguration` — the URI, the MIME type and the subtitle configurations. A `MediaController` therefore cannot be handed a resolved Jellyfin stream; the supported pattern is to resolve inside `MediaSession.Callback.onSetMediaItems` and push everything the UI needs (play method, track lists, quality) back out over custom commands and session extras. For Jellyfin that is a large amount of extra surface, because *every* track switch, quality change and decoder fallback is a fresh `PlaybackInfo` round trip whose result the UI has to render. Sharing the player instance is legitimate for a single-process app and keeps the milestone's riskiest logic in one testable place. **Revisit at M9/M10** if PiP, Android Auto or a second player host makes a real controller boundary worth the cost; the `PlayerHandle` interface is the seam that change would go behind.

## 2026-07-28 — M5: finishing an item marks it played through `UserDataRepository`
- **Scope:** `:player` (`report/PlaybackReporter`, `api/PlayerApi`)
- **Plan said:** "`reportPlaybackStart/Progress/Stopped`, **`markPlayedItem` on ENDED**, `stopEncodingProcess(...)` when transcoding".
- **Done instead:** `PlaybackReporter.reportStop` calls `userDataRepository.setPlayed(itemId, true)` when the item ended; `PlayerApi` has no `markPlayed` at all.
- **Reason:** `UserDataRepositoryImpl.setPlayed` already *is* `markPlayedItem` — plus the local Room write, the `UserDataEventBus` emission that flips the detail screen's watched tick without a refetch, and the `toBeSynced` retry when the push fails. Calling both would send the same request twice; calling only the bare endpoint would leave the local row stale until the next sync, contradicting the plan's own "**Always also** `userDataRepository.setPosition(...)` locally" rule for the neighbouring case. Same server call, strictly more correct local state.

## 2026-07-28 — M5: the ASS/SSA toggle and the bitrate cap are parameters, not stored preferences
- **Scope:** `:player` (`deviceprofile/DeviceProfileBuilder`), `:core:datastore` (untouched)
- **Plan said:** DeviceProfileBuilder reimplements jellyfin-android's, which reads `appPreferences.exoPlayerDirectPlayAss`; "[D: … bitrate overridable from quality picker]".
- **Done instead:** `getDeviceProfile(maxStreamingBitrate, directPlayAss)` takes both as arguments, defaulting to `null` (the profile's own 120 Mbps ceiling) and `true`. Nothing is persisted. The quality picker holds the bitrate for the session; ASS/SSA is not user-visible yet.
- **Reason:** The settings screen is M9, and `:core:datastore` is owned by the parallel M6 branch — adding a preference key here would conflict at merge for no behaviour gained. The plumbing is one argument away: M9 reads the preference and passes it in. Recorded because a reader who knows the reference implementation would expect a preference read.

## 2026-07-28 — M5: `ExoMediaSourceFactory` returns a description, not a `MediaSource`
- **Scope:** `:player` (`resolve/ExoMediaSourceFactory`, `model/PlaybackMediaItemSpec`, `session/MediaItems`)
- **Plan said:** "`ExoMediaSourceFactory`: DIRECT_PLAY → …; TRANSCODE → HLS `createUrl(transcodingUrl)`; external subs as `SubtitleConfiguration` …" — i.e. the factory produces Media3 objects.
- **Done instead:** The factory produces a plain `PlaybackMediaItemSpec` (URL, MIME type, list of subtitle descriptors carrying the `external:<index>` ids). A one-function extension, `PlaybackMediaItemSpec.toMediaItem()`, converts it; the player then hands the `MediaItem` to an `ExoPlayer` configured with a `DefaultMediaSourceFactory`, which selects the HLS or progressive source itself.
- **Reason:** `MediaItem.Builder.setUri` goes through `android.net.Uri.parse`, a throwing stub in local unit tests — the URL-selection table, which is the single most breakage-prone piece of this milestone, would have been untestable without an emulator. The decision table and the `external:<index>` convention are byte-identical to the plan; only the type crossing the boundary changed. `DeviceProfileBuilder`'s `MediaCodecProbe` seam exists for exactly the same reason.

## 2026-07-28 — M5: Play on a series or season resolves to an episode
- **Scope:** `:feature:detail` (`ItemDetailUiState.playTarget`, `playbackStartTicks`)
- **Plan said:** ItemDetail carries "Play/Resume"; which item a container plays is unspecified.
- **Done instead:** A movie or episode plays itself. A **series** plays its *Next up* episode, falling back to the first episode the page loaded. A **season** plays its first unwatched episode, falling back to its first. Playback starts at the target's `playbackPositionTicks` when it is resumable, otherwise at 0.
- **Reason:** Play on a container has to mean something, and this is the order jellyfin-web uses. Resolving it in the detail screen rather than in the navigation callback is deliberate: only that screen knows which rows it loaded.

## 2026-07-28 — M5: the M4 Play/Resume stub is resolved, and its test removed
- **Scope:** `:feature:detail` (`ItemDetailViewModel.onPlayClick`, `UserMessage.PlaybackNotAvailableYet`, `detail_message_playback_unavailable`, `ItemDetailViewModelTest`)
- **Plan said:** n/a — this closes the M4 entry "Play and Download buttons raise a message instead of acting".
- **Done instead:** `onPlayClick`, the `PlaybackNotAvailableYet` message, its string resource and the test `play is honest about playback landing in M5` are all deleted. The Play/Resume button now navigates to `Routes.Player`, and episode rows gained their own play button.
- **Reason:** The stub's subject no longer exists, so the test asserting the stub could not be kept. Recorded rather than done silently because the governance rule forbids deleting tests. Coverage went **up**, not down: five new tests in `ItemDetailViewModelTest` pin what Play actually plays for a movie, a partly-watched movie, a watched movie, a series and a season. The *Download* stub is untouched and still says "Downloads arrive in M7."

<!-- END M5 (playback) -->

## 2026-07-28 — Server reads refresh `user_data` rows that are not pending sync

- **Scope:** `:data` (`cache/BrowseCacheWriter`, `userdata/UserDataMapper`), `:core:database`
  (`UserDataDao` — two new queries, **no schema change**)
- **Plan said:** "`UserDataRepositoryImpl` — **local-first always**: upsert Room
  (`toBeSynced=true`) → emit on `UserDataEventBus` (SharedFlow; …) → if online push
  `itemsApi.updateItemUserData(UpdateUserItemDataDto(...))`, clear flag on success; else/on failure
  enqueue `UserDataSyncWorker` … Sync conflict: **most-recent-wins** — worker fetches server
  userData, compares `lastPlayedDate` vs local `updatedAt`, pushes only if local is newer, otherwise
  adopts server value and clears flag." The read path is described only as "`OnlineJellyfinRepository`
  — SDK calls, write-through to Room (`source=BROWSE_CACHE`)" — i.e. item metadata, with all
  `user_data` reconciliation left to M8's worker.
- **Done instead:** `BrowseCacheWriter.writeItems`, which every successful online read already goes
  through, now also adopts each DTO's `userData` block into the `user_data` table — but **only** for
  rows that do not exist or have `toBeSynced = false`. A pending row is left byte-for-byte alone.
  The write path is not touched at all: it is still local-first always.
- **Reason:** This is the fix for the corruption bug in STATUS.md's "Known issues". `setPosition`
  deliberately pushes the item's *full* desired state (DECISIONS.md, 2026-07-28, "M4: dedicated
  mark-played / favourite endpoints"), built from the local row — and that row was only ever written
  by local writes, never by reads. It therefore went stale the instant the same user changed the
  item from another client, and the player's 5-second position writes pushed the stale state back:
  confirmed on the test server, an item unmarked via the API came back `Played=true` after a few
  seconds of in-app playback. Sending the full state is right (the endpoint merges what it is
  given), so the row it is built from has to be honest — and the only place the app ever learns the
  truth is a read.

  Deferring this to M8's worker was the alternative and is wrong on two counts: the worker only ever
  looks at `toBeSynced = 1` rows, so it would never visit a stale *synced* row at all; and the app
  already holds the authoritative answer in every response it parses, so spending a round trip to
  re-ask for it would be worse in every respect. Nothing here pre-empts M8 — reconciling a *pending*
  row against the server is still most-recent-wins in the worker, and this refresh is defined to
  leave those rows untouched precisely so that it cannot.
- **Timestamp semantics when adopting server state** (the judgment call inside this decision):
  `lastPlayedDate` is copied from the server verbatim, `null` included — it is the *server* half of
  most-recent-wins and must never be fabricated from the read time. `updatedAt` is set to the moment
  of the refresh; it is the *local* half, and it can only mislead a comparison on a
  `toBeSynced = true` row, which a refresh never produces (and any later local write re-stamps it
  from the clock anyway). `toBeSynced` is always `false`: an adopted row is a copy of server state,
  not a debt the server owes.
- **Known limitation:** the check-then-write is not atomic against a concurrent local write — the
  window is one Room read wide, both writes are already fire-and-forget, and the worst case is a
  refreshed row that the next read corrects. No server-side change can be lost that way, because a
  local write that reached the server has by definition already reached it.

<!-- BEGIN M7 (downloads) — appended by the M7 worktree; keep as one block when merging -->

## 2026-07-28 — M7: `DownloadStatus` and `DownloadFileType` live in `:core:common`
- **Scope:** `:core:common` (`model/DownloadStatus.kt`, `model/DownloadFileType.kt`), `:data:downloads` (the M0 `DownloadStatus` stub deleted)
- **Plan said:** `:data:downloads` owns "`DownloadRepository`, `DownloadQueue`, `DownloadWorker`, …"; M0 seeded `DownloadStatus` there, and `:core:common` is described as holding "domain models (`JellyfinItem`, `UserData`, `ItemQuery`, `FilterOptions`, `DownloadState`)".
- **Done instead:** Both enums live in `:core:common`; `:data:downloads`'s stub file is deleted.
- **Reason:** `:core:database` persists both (they are `DownloadEntity.status` and `DownloadFileEntity.type`, with Room converters) and it sits **below** `:data:downloads` in the module graph, so it cannot see them there. The alternatives were storing the columns as bare strings and converting in `:data:downloads` — which throws away Room's type safety and makes every DAO predicate a magic literal — or duplicating the enums. `:core:common` is where every module can see a type, which is exactly the situation. `DownloadState` (the UI type) already lived there, and the two are now neighbours, which makes their deliberate separation visible.

## 2026-07-28 — M7: the download-policy fallback triggers on a 403, not on a policy flag
- **Scope:** `:data:downloads` (`engine/DownloadQueue.downloadEssential`, `engine/FileDownloader.DownloadHttpException`, `plan/DownloadFilePlanner.plan(downloadAllowed = …)`)
- **Plan said:** File plan — "then MEDIA via `libraryApi.getDownloadUrl(itemId)` (fallback `getVideoStreamUrl(static=true)` **if download policy denied**)".
- **Done instead:** The plan is always built with the download endpoint. If the server answers `403` for the media file, that one file is re-planned onto `getVideoStreamUrl(static = true)` and retried once. The planner's `downloadAllowed` parameter exists and is unit-tested, but the queue derives it from the response rather than from `UserDto.policy.enableContentDownloading`.
- **Reason:** The policy flag is a *snapshot* — it is read at sign-in (M1) and `SessionState` does not carry it, so plumbing it through would mean either widening the session model or re-fetching the user on every enqueue. The server's `403` is the authoritative and current answer to the same question, it costs nothing when the policy is on (which it is for this project's account, checked at M1), and it also covers the cases a policy flag would miss: an admin revoking downloads while items sit in the queue, or a per-library restriction. The plan's *behaviour* — the same bytes over the stream route — is unchanged.

## 2026-07-28 — M7: SAF and secondary-volume storage deferred; `DownloadStorage` ships File-only
- **Scope:** `:data:downloads` (`storage/DownloadStorage.kt`, `storage/FileDownloadStorage`), `:core:datastore` (`DOWNLOAD_STORAGE_URI` still unused)
- **Plan said:** Storage — "default `getExternalFilesDir(null)/downloads` [D]; **optional SAF tree or secondary `getExternalFilesDirs` volume (SD)**. `DownloadStorage` interface hides File vs DocumentFile."
- **Done instead:** The `DownloadStorage` interface exists and everything in the pipeline goes through it, but the only implementation is `FileDownloadStorage` over the plan's default location. There is no storage-location picker, and `PreferenceKeys.DOWNLOAD_STORAGE_URI` stays unread. The interface's currency is `java.io.File`.
- **Reason:** The plan marks the alternative locations "optional", and the seam — the part that is expensive to add later — is in place: swapping in a `DocumentFile`-backed implementation touches one class plus its binding. Shipping the picker as well would have meant the "location change only when no downloads exist" rule, a SAF permission-persistence path and a second set of storage tests, none of which the M7 definition of done exercises. The `File` currency is a real (small) constraint on that future implementation: it would have to materialise a path, or the interface would gain a handle type. Recorded so a reader who expects `DocumentFile` behind this interface knows why it is absent.

## 2026-07-28 — M7: the delete cascade's user-data query lives in `DownloadDao`
- **Scope:** `:core:database` (`dao/DownloadDao.deleteSyncedUserData`); `dao/UserDataDao` untouched
- **Plan said:** Delete cascade — "keep `UserDataEntity` only if `toBeSynced`"; `UserDataDao` is the DAO for that table.
- **Done instead:** `DELETE FROM user_data WHERE itemId = :itemId AND toBeSynced = 0` is declared on `DownloadDao`, not on `UserDataDao` (which has a per-*user* `deleteSynced` from M4, but nothing per-item).
- **Reason:** M7 was built on a worktree branch alongside a bugfix branch that owns `UserDataDao`, and adding a method there would have collided at merge over a one-line query. It is also defensible on its own terms: the rule belongs to *this* cascade, nothing else uses it, and a Room DAO is free to query any table. Worth folding into `UserDataDao` at the next touch of that file.

## 2026-07-28 — M7: the Wi-Fi-only toggle lives in the Downloads top bar
- **Scope:** `:feature:downloads` (`DownloadsScreen`); `:app`'s home overflow menu untouched
- **Plan said:** Settings holds "prefs, account, storage location picker…"; M6 put the *Offline mode* toggle in the home top-bar overflow menu as an interim home (DECISIONS.md 2026-07-28).
- **Done instead:** *Wi-Fi only* is a `Switch` in the Downloads screen's `TopAppBar`, not in the home overflow menu next to *Offline mode*.
- **Reason:** It is a download setting, this is the download screen, and the consequence of flipping it — the queue stopping or starting — is visible in the list directly underneath. Grouping it with *Offline mode* would have put a download control on a screen with no downloads on it. Both move to Settings at M9; this one has a natural home in the meantime, which the offline toggle did not.

## 2026-07-28 — M7: `DownloadEntity` carries denormalised item metadata
- **Scope:** `:core:database` (`entities/DownloadEntity`)
- **Plan said:** "`DownloadEntity` (pk itemId [D], status …, mediaSourceId, bytesDownloaded/Total, queuePosition)".
- **Done instead:** Also `userId`, `directoryName`, `itemName`, `seriesName`, `errorMessage`, `createdAt`, `updatedAt`.
- **Reason:** Each earns its place at a moment when the matching `ItemEntity` is not available or not cheap: the queue tab renders a row before the cache write is visible (`itemName`/`seriesName`), the delete cascade has to find the files **after** the item row is pruned (`directoryName`), the cascade needs the owner to decide which user-data row to drop (`userId`), the queue tab has to say *why* an item failed (`errorMessage`), and the *Downloaded* list orders by when the user asked (`createdAt`). Reading them off the item row instead would mean decoding a multi-kilobyte `BaseItemDto` blob on every progress emission. The plan's column list reads as the essential set rather than an exhaustive one.

## 2026-07-28 — M7: the M4 Download stub is resolved, and its test replaced
- **Scope:** `:feature:detail` (`ItemDetailViewModel.onDownloadClick`, `UserMessage`, `res/values/strings.xml`, `ItemDetailViewModelTest`)
- **Plan said:** n/a — this closes the M4 entry "Play and Download buttons raise a message instead of acting".
- **Done instead:** `UserMessage.DownloadNotAvailableYet`, the string `detail_message_download_unavailable` and the test `download is honest about the pipeline landing in M7` are deleted. The button now enqueues (or cancels / removes / retries, depending on state) through `DownloadRepository`, and four new messages replace the one stub message.
- **Reason:** The stub's subject no longer exists, so the test asserting it could not be kept. Recorded rather than done silently because the governance rule forbids deleting tests. Coverage went **up**: seven new tests in `ItemDetailViewModelTest` pin what the button does in each download state, that a failure is reported, and that badges reach the season / episode / related cards.

## 2026-07-28 — M7: one Download button with four meanings, and Retry resumes rather than deletes
- **Scope:** `:feature:detail` (`ItemDetailHeader.DownloadButton`, `ItemDetailViewModel.onDownloadClick`)
- **Plan said:** ItemDetail carries "Play/Resume, Download, Mark played, Favorite" — one Download affordance, behaviour unspecified.
- **Done instead:** The single button reads *Download* → *Cancel* (queued/downloading/paused) → *Remove* (downloaded) → *Retry* (failed), and *Retry* calls `resume`, not `delete`-then-`enqueue`.
- **Reason:** A separate delete affordance would be dead most of the time, and "tap again to undo" is what the watched and favourite buttons on the same row already mean. *Retry* resuming matters more than it looks: the partial file is still on disk, so resuming costs only the missing bytes, whereas a delete-and-re-enqueue would throw away a possibly-multi-gigabyte transfer that failed at 95 %.

## 2026-07-28 — M7: no Room migration test (still no instrumented-test infrastructure)
- **Scope:** `:core:database` (schema v4, `@AutoMigration(3, 4)`)
- **Plan said:** "unit tests accompany every repository/ViewModel/mapper"; migrations are implied to be exercised.
- **Done instead:** v4 is a purely additive `@AutoMigration` with its schema exported to `core/database/schemas/…/4.json` and validated by Room at compile time; there is no `MigrationTestHelper` test.
- **Reason:** Unchanged from the M6 entry of the same name — no module has an `androidTest` source set and `MigrationTestHelper` only runs on a device. The additive-only shape of v1→v2→v3→v4 is exactly what Room's auto-migration verifies. Still worth revisiting at M10.

## 2026-07-28 — M7: `POST_NOTIFICATIONS` is requested from `MainActivity`
- **Scope:** `:app` (`MainActivity.NotificationPermissionRequest`); closes an M5 known issue
- **Plan said:** Nothing about runtime permissions; M5's STATUS entry logged "`POST_NOTIFICATIONS` is declared but never requested at runtime… M9".
- **Done instead:** On API 33+ the app asks once, on first composition, and ignores the answer.
- **Reason:** The download notification is the *only* way to pause or cancel a transfer from outside the app, which makes it part of M7's surface rather than polish. The work itself is unaffected either way — the foreground promotion keeps it alive, not the notification being visible — so a declined permission degrades nothing. Ten lines in `:app` rather than a Settings screen that does not exist yet; M9 can move it into a proper onboarding flow.

<!-- END M7 (downloads) -->

## 2026-07-28 — M7 fix: the download worker restores the session itself
- **Scope:** `:data:downloads` (`work/DownloadSessionGate`, `engine/DownloadQueue`, `work/DownloadWorker`)
- **Plan said:** M1 owns session restore ("session restore" is an M1 deliverable, driven from the UI at launch); the download pipeline's enqueue step says nothing about who configures the API client.
- **Done instead:** `DownloadQueue.drain()` consults a `DownloadSessionGate` before it touches a row. If the SDK client has no base URL / token, the gate calls `SessionRepository.restoreSession()` — the M1 local-only path (EncryptedSharedPreferences + two Room reads, no network) — and re-checks. If there is still no session the drain returns `DrainOutcome.NO_SESSION`, the worker returns `Result.retry()`, and **no row is marked ERROR**.
- **Reason:** On the M7 device walk, `am force-stop` + relaunch had WorkManager start the worker before `MainViewModel` had restored anything, so the first URL the file plan built threw the SDK's `Required value baseUrl is null…`, the item went ERROR, and the user had to press *Retry* on a download that was never broken — the opposite of the milestone's "resumes after app kill". Waiting for the UI is not an option (the worker legitimately runs with no UI at all), and duplicating the restore would give one token two owners. `Result.retry()` rather than a permanent park because the only remaining cause is a signed-out device, where WorkManager's exponential backoff is exactly the right amount of patience — the queue then picks itself up after the next sign-in with no further code.
- **Also:** the row's `errorMessage` is now user copy (`DownloadErrorCopy`), mapped through `:data`'s `AppError` taxonomy, never `throwable.message`. The copy lives in Kotlin rather than `strings.xml` because it is written to Room at failure time and read back days later, so it could not be re-resolved against the device's current locale anyway — the trade `HomeViewModel.toMessage()` already makes. Resource-backed error copy is M9 polish.

## 2026-07-28 — M7 fix: offline library membership is decided by item type, not by `parentId`
- **Scope:** `:core:database` (`ItemDao.pagingDownloaded`, `latestDownloaded`, new `seasonsOfSeries`, `childrenOf` deleted), `:data` (`OfflineJellyfinRepository`)
- **Plan said:** the offline read path serves "downloaded items only" per library; M6 implemented that scoping as `parentId = <library id> OR seriesId IN (children of that library)`.
- **Done instead:** the two library-scoped offline queries no longer filter on any parent. `OfflineJellyfinRepository` resolves the requested library's `CollectionKind` from the cached `library_views` and narrows the *item types* instead — a movie library shows `MOVIE`, a TV library `SERIES` (grid) and `SERIES + EPISODE` (Latest); an unknown library id narrows nothing. Season lookup moved from `childrenOf(parentId = seriesId)` to `seasonsOfSeries`, which matches `seriesId OR parentId`.
- **Reason:** The predicate could not match on a real device. Downloaded rows are stored with `parentId NULL` (the enqueue-time DTO carries no usable `ParentId`), and even where a server does send one, a movie's `ParentId` is its containing *folder*, not the library-view id the grid asks about — so the offline Films grid said "Nothing to show here." next to a fully downloaded film, and the offline home had no Latest row. Type is an exact proxy for the libraries v1 supports (movies and TV only, `CollectionKind.SUPPORTED`); it is deliberately *not* a general rule — two movie libraries would share their downloads — hence this entry rather than a silent change. The alternative, an explicit `libraryId` column, needs a schema migration *and* a reliable ancestor walk at enqueue time to fill it, and would still be null for everything downloaded before that walk existed. Series → season → episode navigation is unaffected: it runs on `seriesId`/`seasonId`, which the cached DTOs do carry.

<!-- BEGIN M8 (offline playback + sync) — appended by the M8 worktree; keep as one block when merging -->

## 2026-07-29 — M8: a completed download always wins, whatever the connection is doing
- **Scope:** `:player` (`resolve/PlaybackSourceResolver`, `resolve/LocalPlaybackResolver`, `ui/PlayerViewModel`)
- **Plan said:** "**Offline:** `LocalPlaybackResolver` — `ItemEntity.dto.mediaSources[0]` + `DownloadFileEntity` URIs (media, subs, trickplay tiles), DIRECT_PLAY, zero network, positions via `toBeSynced=true`." The plan describes the offline resolver but never says *when* it is chosen; every other per-call choice in the app (`DelegatingJellyfinRepository`) is made on `ConnectionState`.
- **Done instead:** `PlaybackSourceResolver` picks the **local** source whenever the item has a completed download, **regardless of `ConnectionState`**. Only an item with no local copy is negotiated with the server, and only then does connectivity matter: offline with nothing on disk fails immediately with `AppError.Network` instead of firing a `PlaybackInfo` POST into a dead network. One exception: a request with `enableDirectPlay = false` skips the local copy (see the next entry).
- **Reason:** The product's stated differentiator is "downloaded media visible and playable in the same screens" (docs/PLAN.md, opening paragraph). A user who deliberately put a 2.9 GB film on the device does not expect it to be re-streamed — with a transcode, a bitrate cap and a data bill — because Wi-Fi happened to be up. Mirroring the repository's connection-driven rule here would also make the *offline* path the rarely-exercised one, which is exactly the path the milestone's definition of done depends on; as written, the code that runs in airplane mode is the code that runs every day. It is strictly faster besides: no `PlaybackInfo` round trip, no transcode negotiation, DIRECT_PLAY by construction.

## 2026-07-29 — M8: a forced transcode is the one request that skips the local file
- **Scope:** `:player` (`resolve/PlaybackSourceResolver`, `fallback/DecoderFallbackHandler`)
- **Plan said:** `DecoderFallbackHandler` — "a **renderer/decoder** failure means this device cannot play the file as delivered, so we forbid direct play *and* direct stream, forcing a transcode". Written for M5, when every source was a server stream.
- **Done instead:** `PlaybackSourceResolver` treats `enableDirectPlay = false` as "not the bytes on disk either" and goes straight to the server. `DecoderFallbackHandler.onPlayerError` now takes the widened `PlaybackMediaSource`; a local source can never be transcoding, so a source error on one falls through to the same force-transcode branch a direct play does.
- **Reason:** Without it, a downloaded file whose codec this device cannot decode would re-resolve to the same file forever — the fallback ladder's attempt counter would end the loop, but only after two visible reloads, and the transcode that *would* fix it would never be requested. Offline the request then fails with the network error rather than retrying bytes that have already failed, which is the honest answer: nothing on this device can play that file.

## 2026-07-29 — M8: the quality picker is hidden while playing a download
- **Scope:** `:player` (`ui/PlayerUiState.isLocalPlayback`, `ui/PlayerControls`, `PlayerViewModel.selectQuality`)
- **Plan said:** "Same `PlaybackMediaSource` sealed type → player UI byte-identical online/offline."
- **Done instead:** One control differs: the quality sheet button is not drawn for a local source, and `selectQuality` ignores a call that arrives anyway. Track and subtitle pickers, the play-method badge, the seek bar and every transport control are identical.
- **Reason:** `maxStreamingBitrate` is a cap on what the **server** encodes; there is no server in a local session, so the picker could only either do nothing or force a needless re-resolve back onto the same file. A visible control that does nothing is a worse departure from "identical" than an absent one. Recorded because it is a literal exception to a sentence in the plan.

## 2026-07-29 — M8: offline trickplay ships as data now; the scrubber lands with M9
- **Scope:** `:data:downloads` (`offline/DownloadedTrickplay`), `:player` (`model/LocalTrickplay`, `LocalPlaybackResolver`)
- **Plan said:** M8 delivers "offline trickplay"; M9 delivers the "trickplay scrubber".
- **Done instead:** M8 makes the downloaded tile sheets reachable and unit-tested — `LocalPlaybackMediaSource.trickplay` carries the tiles' `file://` URIs in tile order plus the server's geometry (thumbnail size, tiles per sheet, thumbnail count, interval), and `LocalTrickplay.tileFor(positionMs)` resolves a position to a sheet, column and row. Nothing draws them yet.
- **Reason:** The two milestone lines only make sense read together: the tiles are downloaded at M7, made reachable at M8, and rendered at M9, where the *online* scrubber is built at the same time. Building a scrubber here would either duplicate M9's work or pre-empt it with an offline-only widget. The arithmetic that is easy to get wrong (which sheet, which cell) is the part that is testable without a screen, so it is done and pinned now; M9 adds a `@Composable` over an API that already exists.

## 2026-07-29 — M8: the Room access behind `LocalPlaybackResolver` lives in `:data:downloads`
- **Scope:** `:data:downloads` (`offline/DownloadedMediaProvider`, `offline/DownloadedMedia`), `:core:database` (`DownloadDao.getWithFiles`), `:player` (`resolve/LocalPlaybackResolver`)
- **Plan said:** The module table puts `LocalPlaybackResolver` in `:player`; `:player`'s dependencies are `:core:common`, `:core:ui`, `:core:network`, `:data`, `:data:downloads`.
- **Done instead:** `LocalPlaybackResolver` is in `:player` as specified, but it holds no DAO. A new `DownloadedMediaProvider` in `:data:downloads` answers "what is on disk for this item" as a plain `DownloadedMedia` value (the media `file://` URI, the SDK `MediaSourceInfo`, the subtitle sidecars, the trickplay tiles); the resolver turns that into a `LocalPlaybackMediaSource`. `DownloadDao` gained one `@Transaction` read, `getWithFiles(itemId)`.
- **Reason:** `:player` does not — and should not — depend on `:core:database`; `:data` and `:data:downloads` both take it as `implementation`, so the DAOs are deliberately invisible from there. Putting the query in `:data:downloads`, which already owns the download schema, the storage layout and `ItemEntityMapper`, keeps the module boundary the plan drew and puts the on-disk existence check next to the code that wrote the files. The split also gives each half a natural test: the provider against real temp files, the resolver against a mocked provider, and neither needs the other's fixtures.

## 2026-07-29 — M8: `PlaybackReporter` sends nothing while offline, not even for a server source
- **Scope:** `:player` (`report/PlaybackReporter`)
- **Plan said:** "**Reporting** (5s ticker + state edges): `reportPlaybackStart/Progress/Stopped`, `markPlayedItem` on ENDED, `stopEncodingProcess(deviceId, playSessionId)` when transcoding… **Always also** `userDataRepository.setPosition(...)` locally."
- **Done instead:** The server half of every report is skipped when the source is local **or** when `ConnectionStateProvider` says the app is offline. The local half is unchanged and unconditional: `setPosition` on every tick and on a mid-item stop, `setPlayed` on ENDED. `stopEncodingProcess` is skipped under the same condition.
- **Reason:** A local source has no `playSessionId`, so the triad is not merely useless but unbuildable, and there is no encoder to kill. The offline-*remote* case (a stream that lost the network mid-film) is the real departure: without the guard each five-second tick spends a full connect timeout before failing, and each writes a warning — for reports that cannot arrive. Nothing is lost, because the position still lands in Room with `toBeSynced = true` and `UserDataSyncWorker` delivers it on reconnect, which is a strictly better channel than a report the server never received. The plan's "always also write locally" is what makes the skip safe, and it is the half that is kept.

## 2026-07-29 — M8: the sync worker asserts the whole row, through three endpoints, and abandons a 404
- **Scope:** `:data` (`userdata/UserDataSyncer`, `userdata/UserDataSyncWorker`)
- **Plan said:** "Sync conflict: **most-recent-wins** — worker fetches server userData, compares `lastPlayedDate` vs local `updatedAt`, pushes only if local is newer, otherwise adopts the server value and clears the flag."
- **Done instead:** The rule is implemented exactly as written, with three points the plan leaves open resolved as follows.
  1. **A push sends the whole row** through the same endpoints `UserDataRepositoryImpl` uses for the equivalent single operation — `markPlayedItem`/`markUnplayedItem`, then `markFavoriteItem`/`unmarkFavoriteItem`, then `updateItemUserData` with the full desired state. Three calls, in that order. The worker cannot know which operation produced a pending row (an offline session batches several into one), so it asserts the row rather than guessing; and `markPlayedItem` clears the server's resume position, so the position has to be asserted *after* it or every watched item would come back at position 0.
  2. **A tie goes to the server.** `!row.updatedAt.isAfter(serverInstant)` — an identical instant means the server already holds this state, so adopting is idempotent and pushing is a wasted round trip. A server row with no `lastPlayedDate` is never newer, so the local change wins.
  3. **A 404 abandons the row** (`toBeSynced` cleared, logged) instead of retrying. The item is gone from the server, or no longer visible to this user, so the change has nowhere to go; retrying forever would keep the worker permanently dirty and hold back nothing useful. Every other failure keeps the flag and returns `Result.retry()`.
- **Reason:** Each is a case the plan's sentence does not decide and the device walk would hit. The comparison itself is deliberately `updatedAt` against the server's `lastPlayedDate` rather than the two `lastPlayedDate`s: a favourite toggle never touches `lastPlayedDate`, so comparing those would make every offline favourite lose to a film watched last week. Both sides go through `SdkDateTime`'s helpers, since the SDK's `LocalDateTime` is zone-aware in both directions.

## 2026-07-29 — M8: the sync drain is also triggered from app start and from reconnection
- **Scope:** `:data` (`userdata/UserDataSyncTrigger`), `:app` (`JellyboostApplication`)
- **Plan said:** "`UserDataRepositoryImpl` — … else/on failure enqueue `UserDataSyncWorker` (unique work, NetworkType.CONNECTED, backoff)." The failed local push is the only enqueue the plan names.
- **Done instead:** A `UserDataSyncTrigger` singleton collects `ConnectionStateProvider.state`, and on every transition into `ONLINE` — including the first emission, which is the app-start check — enqueues the worker **if** `countPendingSync() > 0`. `JellyboostApplication.onCreate` starts it.
- **Reason:** The plan's single trigger cannot deliver the milestone's own definition of done. The DoD is "airplane-mode playback to 50% → **reconnect** → server shows 50% resume", and on that path there is no failed push to enqueue anything: the app was offline, the positions were written locally without ever attempting the network, and by the time connectivity returns the process may have been killed. `NetworkType.CONNECTED` only re-runs work that was enqueued in the first place. The count query keeps a normal launch — nothing pending — at one indexed `COUNT(*)` and no scheduled work. It lives in `Application.onCreate` rather than in a ViewModel because a device coming back online with the app backgrounded is precisely the case that matters.

## 2026-07-29 — M8 fix: session gate hoisted to `:core:network` for the sync worker
- **Scope:** `:core:network` (new `session/SessionGate`, `session/SessionGateTest`), `:data:downloads` (`engine/DownloadQueue`, `engine/DownloadQueueTest`; `work/DownloadSessionGate` and its test deleted), `:data` (`userdata/UserDataSyncWorker`)
- **Plan said:** the M7 decision above this one, "the download worker restores the session itself" — a `:data:downloads`-local `DownloadSessionGate` consulted once per drain.
- **Done instead:** The gate moved to `:core:network` as `SessionGate` (same `ensureSession()`/`isUsable()` logic, generic log copy) so it can be shared. `DownloadQueue.drain()` now consults the shared `SessionGate` instead of the deleted `DownloadSessionGate`, unchanged otherwise. `UserDataSyncWorker.doWork()` calls the same `SessionGate.ensureSession()` before `UserDataSyncer.sync()` and returns `Result.retry()` on `false`, mirroring `DownloadWorker`'s `NO_SESSION` handling. (One correction to how this was scoped going in: the gate's call site on the download side is `DownloadQueue.drain()`, not `DownloadWorker.doWork()` itself — `DownloadWorker` only maps `DrainOutcome.NO_SESSION` to `Result.retry()` and never touched the gate directly, then or now.)
- **Reason:** The M8 device walk hit the same cold-start race in the sync drain that M7 fixed for downloads: `UserDataSyncTrigger` enqueues `UserDataSyncWorker` at app start when rows are pending, the worker raced `MainViewModel.restoreSession()` on a cold start and lost, `UserDataSyncer.fetchServerUserData` threw `MissingBaseUrlException` ("Required value baseUrl is null"), and the drain burned one attempt plus a 30 s WorkManager backoff before the retry adopted correctly. Rather than copy `DownloadSessionGate` a second time into `:data`, the fix shares one implementation from `:core:network` — a module every worker-owning module already depends on — so any future worker gets the same protection for free.

<!-- END M8 (offline playback + sync) -->

<!-- BEGIN M9 (player polish) -->

## 2026-07-29 — M9: `:player` takes a dependency on `:core:datastore`
- **Scope:** `player/build.gradle.kts`, `:core:common` (`model/SegmentSkipMode`), `:core:datastore` (`AppPreferences`, `DataStoreAppPreferences`, `PreferenceKeys`), `:player` (`ui/PlayerViewModel`)
- **Plan said:** the module table gives `:player` the dependencies `:core:common`, `:core:ui`, `:core:network`, `:data`, `:data:downloads`. `:core:datastore` is not among them.
- **Done instead:** `:player` now also takes `implementation(projects.core.datastore)`, and `PlayerViewModel` reads three preferences directly: `introSkipMode`, `outroSkipMode`, `pipOnLeave`. The enum they carry, `SegmentSkipMode`, lives in `:core:common` so that the preference store, the player and the (M9, other branch) settings screen can all name it without seeing each other.
- **Reason:** the plan puts two of M9's behaviours behind a *per-type preference* ("Media segments (M9): … per-type pref; server-only") and a third behind an on/off setting, and the player is the only thing that can act on them. The alternatives were worse: routing them through `:data` would put user-interface settings in the repository layer, and passing them down from `:app` would make the player's behaviour depend on who constructed the screen. `:data:downloads` already takes the same dependency for the Wi-Fi-only constraint, so this is the established shape rather than a new one.

## 2026-07-29 — M9: segment skip is two per-type enum preferences, not one map
- **Scope:** `:core:common` (`model/SegmentSkipMode`, `model/MediaSegmentKind`), `:core:datastore`
- **Plan said:** "Media segments (M9): `getItemSegments(INTRO/OUTRO)` → skip button; **per-type pref**; server-only." How "per-type" is stored is left open.
- **Done instead:** two `String` preference keys, `segment_skip_intro` and `segment_skip_outro`, each holding a `SegmentSkipMode` (`OFF` / `SHOW_BUTTON` / `AUTO_SKIP`) by `name`, both defaulting to `SHOW_BUTTON`. An unparseable stored value degrades to the default rather than throwing. Types the app has no behaviour for (`COMMERCIAL`, `PREVIEW`, `RECAP`) are neither requested nor stored.
- **Reason:** a serialised map would buy generality this client cannot use — the plan scopes M9 to intro and outro, and every additional type needs UI copy and a decision about what "skip" means for it before a preference for it is worth anything. Two flat keys are also two independent `Flow`s, so the settings screen renders two ordinary pickers and the ViewModel reads them without parsing. `SHOW_BUTTON` is the default because the segment data comes from a server-side detection plugin whose guesses are sometimes wrong: a wrong guess that offers a button is a button nobody presses, while a wrong guess that seeks is a film that jumps.

## 2026-07-29 — M9: the media session is added to the service explicitly (the background-playback fix)
- **Scope:** `:player` (`session/PlaybackService`, `session/ExoPlayerHandle`)
- **Plan said:** "hosted in `PlaybackService : MediaSessionService` (background/PiP/notification), Compose `PlayerScreen` via MediaController" — amended on 2026-07-28 to "the player UI drives the shared ExoPlayer" (no `MediaController`).
- **Done instead:** `PlaybackService.onCreate` now calls `addSession(session)` itself, registers a `MediaSessionService.Listener` for `onForegroundServiceStartNotAllowedException`, and gives the session a launch `PendingIntent` so the notification returns to the app. `ExoPlayerHandle` additionally sets `setHandleAudioBecomingNoisy(true)` and `setWakeMode(C.WAKE_MODE_NETWORK)`.
- **Reason:** this is the root cause of the "backgrounding the app pauses playback" issue carried in STATUS since M5, and it is a direct consequence of the 2026-07-28 divergence rather than of the notification permission the issue blamed. Media3 only manages a session — posts the media notification, promotes the service to the foreground — once the session has been *added* to the service. In the canonical sample that happens implicitly: the UI connects a `MediaController`, which triggers `onGetSession` and the add. This app deliberately drives the shared `ExoPlayer` directly, so no controller ever connects, so nothing ever added the session; the service stayed an ordinary background service and the platform stopped it (aggressively so on the the OEM ROM test device) the first time the app left the foreground. `POST_NOTIFICATIONS` only ever decided whether the notification was *visible*. Keeping the 2026-07-28 architecture and adding the session by hand is one line; reverting to a `MediaController` would re-introduce the async connection the earlier decision removed.

## 2026-07-29 — M9: playback speed is session-scoped and not a stored preference
- **Scope:** `:player` (`model/PlaybackSpeed`, `session/PlayerHandle`, `ui/PlayerViewModel`, `ui/PlayerSheets`)
- **Plan said:** "M9 Polish: … speed/quality, full settings" — which could be read as a persisted setting alongside the others.
- **Done instead:** `PlaybackSpeed` lives in `PlayerUiState` only. It is re-applied after every re-resolve (a new media item starts at 1×) and forgotten when the player screen closes. Nothing is written to DataStore, and the settings screen gets no key for it.
- **Reason:** jellyfin-web behaves this way, and the reason is sound: a rate set for one talking-head documentary following the user into the next film is a setting they did not knowingly make and would struggle to find again. The two things the plan *does* want persisted — default quality and the ASS/SSA toggle — are still open for the settings branch; speed is deliberately not one of them.

## 2026-07-29 — M9: trickplay tiles carry the access token in the URL
- **Scope:** `:player` (`api/StreamUrlFactory`, `api/SdkStreamUrlFactory`, `trickplay/TrickplayResolver`)
- **Plan said:** nothing specific; the established pattern in `:player` is that media requests are authenticated by `JellyfinAuthInterceptor`, which adds the Jellyfin `Authorization` header to the player's own OkHttp client.
- **Done instead:** `StreamUrlFactory.trickplayTileUrl` returns the SDK's tile URL with the access token appended as the `ApiKey` query parameter (`ApiClient.QUERY_ACCESS_TOKEN`).
- **Reason:** trickplay sheets are fetched by **Coil**, not by ExoPlayer, and Coil's image loader is configured in `:core:ui` with no knowledge of the Jellyfin session — the interceptor never sees the request. The alternatives were to thread an `Authorization` header through the composable (jellyfin-android's approach, which puts session details in the UI layer and defeats the `StreamUrlFactory` seam the scrubber is unit-tested through) or to configure a second app-wide image loader. Jellyfin accepts the token as a query parameter for exactly this case, so the seam stays a plain `String` any loader can take. The token is not written to a log by this path. *[Corrected 2026-07-30, audit SEC-02:* the original claim that the URL was only an in-memory cache key was wrong — the tokened URL was also handed to Coil's **disk** cache as its default key. No token was found at rest (Coil sha256-hashes disk keys), but that rested on undocumented Coil internals, and token rotation orphaned every cached tile. Since 2026-07-30, `TrickplayPreview` sets explicit token-stripped `diskCacheKey`/`memoryCacheKey`, so cache identity no longer involves the token at all.*]*

## 2026-07-29 — M9: the player controls now hide themselves, and gestures own the bare surface
- **Scope:** `:player` (`ui/PlayerScreen`, `ui/PlayerGestureLayer`, `gesture/PlayerGestureController`)
- **Plan said:** "M9 Polish: … gestures". The M5 player drew its controls permanently; the plan does not say they should hide.
- **Done instead:** a single tap toggles the controls, and they fade out on their own four seconds after appearing **while something is playing** (a paused player keeps them, because a paused film with no controls reads as a frozen app). The skip-segment button is deliberately *not* tied to that visibility — an intro arrives while the controls are hidden, which is exactly when the offer is worth something.
- **Reason:** the plan's gesture list includes "single tap toggles controls", which presupposes controls that can be off; permanently-drawn controls also make the double-tap seek zones unreachable over half the screen. The gesture surface is a sibling *below* the controls in the same `Box`, so a tap that lands on a button is consumed by the button and everything else falls through — which is what keeps the icons free of any knowledge of gestures.

## 2026-07-29 — M9: `PlayerViewModel.onTick` and `setScreenPresent` are `internal` for the tests
- **Scope:** `:player` (`ui/PlayerViewModel`, `ui/PlayerViewModelTest`)
- **Plan said:** "Unit tests accompany every repository/ViewModel/mapper" (CLAUDE.md); nothing about visibility.
- **Done instead:** the 500 ms position poll was split so that its *body* — one reading of the player, which is what applies the segment rules and publishes picture-in-picture readiness — is an `internal fun onTick(snapshot)`, and the screen's presence is an `internal fun setScreenPresent(present)`. `setScreenVisible` is unchanged from the outside and still owns the timer.
- **Reason:** the same reason `releaseSession` was made `internal` at M5. The timer is not the interesting part; what happens at one position is. It is also a `while (true) { … delay(…) }` on `viewModelScope`, and `runTest` cannot drain a coroutine that never finishes — a test that started the poll spun forever inside `runTest`'s cleanup instead of failing, which is a far worse failure mode than a slightly wider visibility. Driving `onTick` directly makes each segment test one call and one assertion.

<!-- END M9 (player polish) -->

<!-- BEGIN M9 (settings + app polish) -->

## 2026-07-29 — M9: the storage location picker does not ship with the settings screen
- **Scope:** `:feature:settings`
- **Plan said:** docs/PLAN.md line 77 — "Settings: prefs, account, storage location picker, sign out (clears SecureCredentialStore, optional delete downloads)."
- **Done instead:** the Downloads section of the settings screen shows the current fixed download location as informational text only; there is no picker UI and no way to change it.
- **Reason:** SAF/SD-card support was deliberately deferred at M7 behind the `DownloadStorage` seam (DECISIONS.md, M7) specifically so a storage picker could be added later without reworking the download pipeline. That SAF work does not exist yet, so a picker here would have nothing real to pick between. The picker ships together with SAF support, not at M9.

## 2026-07-29 — M9: Settings is opened from the home overflow menu, not a top-bar avatar
- **Scope:** `:feature:settings`, `:app` (`HomeRoute.kt`)
- **Plan said:** docs/PLAN.md line 13 — "Navigation: bottom nav bar Home / Libraries / Search / Downloads; Settings behind top-bar avatar."
- **Done instead:** the home top bar's existing overflow (kebab/⋮) menu — the same menu that already carried the M6 offline-mode toggle and a temporary M8 sign-out entry (`HomeRoute.kt`, both call sites' KDoc already flagged this as temporary pending M9) — has its "Sign out" entry replaced with a "Settings" entry that navigates to `Routes.Settings`. Sign-out itself moves into the new Settings screen's Account section (with the confirm dialog and optional delete-downloads checkbox). The overflow's "Offline mode" quick toggle is unchanged.
- **Reason:** there is no user-avatar image or avatar asset pipeline anywhere in the app (Jellyfin user profile images are never fetched today). Building one — fetching/caching the profile image, giving it a dedicated top-bar slot — is out of scope for M9's settings work and not otherwise needed. The overflow menu is already the established, tested entry point behind an icon in the home top bar; reusing it is mechanical and low-risk, and still satisfies the plan's functional intent (settings reachable from an icon in the top bar, not from the bottom nav) even though it is not literally an avatar.

## 2026-07-29 — M9: an offline user-data write does not enqueue the sync worker
- **Scope:** `:data` (`UserDataRepositoryImpl.pushToServer`)
- **Plan said:** docs/PLAN.md line 63 — "`UserDataRepositoryImpl` — **local-first always**: upsert Room (`toBeSynced=true`) → emit on `UserDataEventBus` → **if online** push `itemsApi.updateItemUserData(...)`, clear flag on success; **else/on failure enqueue `UserDataSyncWorker`**".
- **Done instead:** the "if online push" half is now implemented literally — `pushToServer` returns early on `!connectionStateProvider.state.value.isOnline`, logging one `Timber.d` line. The plan's "else" half is **not** implemented: an offline write schedules nothing. `syncScheduler.enqueue()` still runs on the on-failure half (a push that was attempted online and failed), which is unchanged.
- **Reason:** STATUS.md's M8 known issue — `PlaybackReporter` calls `setPosition` every five seconds, so an offline session fired one doomed request and one `Timber.w` stack per tick. Gating the push is what the plan asks for; the enqueue is what is left over. It is redundant because `UserDataSyncTrigger` (M8, which post-dates this plan line) already drains **all** pending rows on every `OFFLINE → ONLINE` edge and at app start, so the per-write enqueue only re-schedules that same unique work hundreds of times during one film. The plan's guarantee — a pending row eventually reaches the server — is delivered by the trigger, and the row still carries `toBeSynced = true`. Online behaviour is unchanged, and `UserDataRepositoryImplTest` pins both branches.

## 2026-07-29 — M9: the reconnect refresh signal drops its initial value (unlike `UserDataSyncTrigger`)
- **Scope:** `:core:network` (`connectivity/ReconnectEdges.kt`), `:data` (`ReconnectRefresher`), `:feature:home`, `:feature:library`, `:feature:search`, `:feature:detail`
- **Plan said:** nothing about how a screen learns that connectivity returned. The established idiom in the codebase is `UserDataSyncTrigger`, which collects `ConnectionStateProvider.state`, maps to `isOnline`, `distinctUntilChanged`s and acts on **every** `true` — including the flow's initial value, so a normal online launch fires it once.
- **Done instead:** `Flow<ConnectionState>.reconnectEdges()` deliberately `drop(1)`s, so it emits on a `false → true` edge and never for the state a collector starts with. The two conventions now differ, on purpose.
- **Reason:** the two signals answer different questions. `UserDataSyncTrigger`'s consumer is idempotent and guarded by a `COUNT(*)` that costs nothing when there is nothing pending, so firing at app start is free and covers "the process was killed with rows still pending". Its consumers here are ViewModels that already fetch in `init` — an initial emission would make **every** screen fetch everything twice on an ordinary launch, on the home screen alone one `getUserViews` plus a `getLatestMedia` per library. There is no cheap guard available to make that harmless, and the plan's performance targets ("home first paint", "no redundant round trips") are the thing it would spend. Logged so a future reader does not "fix" the inconsistency by aligning the two.

<!-- END -->

<!-- BEGIN M9 (downloads polish) -->

## 2026-07-29 — M9: only series get a heading in the *Downloaded* tab
- **Scope:** `:feature:downloads` (`DownloadsUiState`, `DownloadsScreen`), `:data:downloads` (`model/DownloadItem`)
- **Plan said:** docs/PLAN.md line 76 — "Downloads | Room-only: *Downloaded* tab (**grouped**, sizes, delete) …".
- **Done instead:** episodes are still grouped under their series name; a film is a group of one drawn with **no** heading (`DownloadGroup.isSeries`), and `DownloadItem.groupKey` — which fell back to the item's own title — became `DownloadItem.seriesKey`, which is `null` for a film. Series and films are ordered together alphabetically rather than in two blocks.
- **Reason:** that fallback made every film render a `GroupHeader` reading its own title directly above a row reading the same title — "Dune" over "Dune", on every film on the screen, found on the M9 device walk. It also merged two different films that happen to share a title into one heading with two identical-looking rows. Nothing is lost by dropping the heading: the size it showed on the right is already on the row underneath it.

## 2026-07-29 — M9: the download speed is measured over a one-second window, and one test's expectation changed with it
- **Scope:** `:feature:downloads` (`DownloadSpeedTracker`, `DownloadSpeedTrackerTest`)
- **Plan said:** docs/PLAN.md line 76 asks the Queue tab for a speed; CLAUDE.md governance rule 4 — "never weaken or delete a test to make it pass; if a test is genuinely wrong, log first".
- **Done instead:** the tracker no longer divides by the gap between the last two emissions. A sample is folded into the rate only once at least 1 s has passed since the previous fold; nearer samples accumulate against the same anchor. The test `a half-second window is extrapolated to a second` pinned the old rule and could not survive it, so it is replaced by `samples inside the window are accumulated, not extrapolated` (same fixture, stricter assertion — the held bytes must still be counted in the next full window) plus a new `a burst of emissions milliseconds apart cannot inflate the speed`. No assertion was dropped without a stronger one taking its place, and the file's test count goes up by one.
- **Reason:** `DownloadDao.observeAll` is a `@Transaction` over `downloads` *and* `download_files`, and `DownloadQueue` writes the file's byte counter and then the item's back to back, so one throttled progress update produces two or three emissions milliseconds apart. Half a throttle window's bytes over 1 ms of wall clock is ~500 MB/s; the Queue tab was showing 100–180 MB/s for transfers actually running at 2–8 MB/s. Extrapolating from *any* sub-second gap is that bug in its general form, which is why the old expectation had to go rather than be worked around.

<!-- END -->


<!-- BEGIN M9 (detail polish) -->

## 2026-07-29 — M9: deleting a download from the detail screen now asks first, and the test pinning immediate deletion changed with it
- **Scope:** `:feature:detail` (`ItemDetailViewModel`, `ItemDetailScreen`, `ItemDetailViewModelTest`)
- **Plan said:** nothing about confirmation on delete; CLAUDE.md governance rule 4 — "never weaken or delete a test to make it pass; if a test is genuinely wrong, log first". docs/POLISH.md (user request, 2026-07-29): "Deleting a downloaded file is not showing a confirmation dialog, it should ask for confirmation before deleting."
- **Done instead:** `onDownloadClick()` on a `Downloaded` item no longer deletes; it raises `showDeleteConfirmation`, and only `confirmDeleteDownload()` deletes. The test `download deletes an item that is already on the device` pinned the old immediate-delete behavior and was replaced by three tests: the click requests confirmation instead of deleting, confirming deletes and clears the flag, dismissing leaves the download untouched. Retry-on-failed and cancel-in-flight still act immediately (nothing finished is lost by them).
- **Reason:** the old assertion described exactly the behavior the user reported as a bug — a tap silently destroying a completed download. The replacement suite is strictly stronger: it still pins that deletion happens (now behind the confirm) and adds the two paths the old test could not see.

<!-- END -->

<!-- BEGIN M9 (app chrome + performance polish) -->

## 2026-07-29 — M9: the top bar and the bottom navigation bar are one combined bar
- **Scope:** `:app` (`AppScaffold`, new `AppTopBar`, `JellyfinNavHost`, `HomeRoute` deleted), `:feature:library` (`LibrariesScreen`), `:feature:downloads` (`DownloadsScreen`), `:feature:search` (`SearchScreen`)
- **Plan said:** docs/PLAN.md line 13 — "Navigation: bottom nav bar Home / Libraries / Search / Downloads; Settings behind top-bar avatar" — and line 43, `:app` owns an "AppScaffold (bottom nav + OfflineBanner)". Each top-level screen additionally grew its own `TopAppBar`.
- **Done instead:** the bottom `NavigationBar` is gone, and so are the per-screen `TopAppBar`s on the four top-level destinations. One `AppTopBar` in `:app` now carries the four destinations as selectable tabs (icon + label on windows ≥ 560dp, icon-only below), the offline status icon, and the app overflow menu (*Offline mode* + *Settings*). Pushed destinations — `LibraryGrid`, `ItemDetail`, `Settings`, the auth flow, the player — are untouched and keep their own bars and back handling. Two knock-on moves: the overflow menu that used to hang off the *home* top bar is now reachable from every top-level destination (amending "M9: Settings is opened from the home overflow menu"), and the Downloads Wi-Fi-only toggle moved out of that screen's now-deleted top bar into its storage header (amending "M7: the Wi-Fi-only toggle lives in the Downloads top bar" — same screen, same reasoning, one row lower).
- **Reason:** user request, recorded in docs/POLISH.md: the two bars together cost roughly 140dp of vertical space on every top-level screen and largely repeated each other, since the top bar's title only ever named the tab that was already highlighted at the bottom. On the test tablet in landscape that is a fifth of the window spent on chrome. It also fixes a real bug for free — the Search screen was a bare `Column` with no bar and no inset padding, so under the edge-to-edge window its text field drew *under* the status-bar icons; with the combined bar above it, the screen is padded like every other. The inset contract from the M3/M4 pass is preserved and extended: the outer `Scaffold` still consumes nothing, the app bar pads itself out of the status bar, and the nav host gets `navigationBarsPadding()` on top-level destinations — the space the bottom bar used to reserve.

## 2026-07-29 — M9: the offline banner becomes a status icon in the app bar
- **Scope:** `:app` (`AppScaffold`, `AppTopBar`, `ConnectionStatusTest`), `:core:ui` (`OfflineBanner` deleted)
- **Plan said:** docs/PLAN.md line 65 — connectivity "drives repository delegation + the single app-wide `OfflineBanner` in `AppScaffold`" — and line 45 lists `OfflineBanner` among `:core:ui`'s components.
- **Done instead:** `OfflineBanner` is deleted. The same three states are reported by one icon in the combined app bar: `WifiOff` (no network), `CloudOff` (server unreachable) and `AirplanemodeActive` (offline mode on), the first two tinted `error` and the last `onSurfaceVariant`, each with its own content description. Tapping it shows the message that used to be the banner's text in a snackbar, carrying the same action the banner offered — *Retry* when the server is unreachable, *Go online* when offline mode is on, and nothing when there is no network to retry. The `ConnectionState` plumbing (`ConnectionStateProvider`, `ConnectionViewModel`, `refresh()`, `setForceOffline()`) is unchanged; `ConnectionState → ConnectionStatus` is now a unit-tested mapping.
- **Reason:** POLISH.md — a permanent full-width strip is a lot of screen for a fact the user usually already knows, and offline is not a transient state in this app: a user on a plane or off the LAN sees it for the whole session. An icon states it continuously in space the bar already occupies, and a tap still gets the full sentence and the fix. Deleting the component rather than leaving it unused keeps `:core:ui` a set of things the app actually draws.

## 2026-07-29 — M9: lazy media lists declare `contentType`, and grid cells size themselves
- **Scope:** `:core:ui` (`MediaRow`, `MediaCardArtwork.cardWidth`, `PosterCard`, `ThumbCard`, `LibraryCard`), `:feature:home`, `:feature:search`, `:feature:library`, `:app` (`JellyboostApplication`)
- **Plan said:** docs/PLAN.md's performance targets ("home first paint < 1s warm", "scrolling stays smooth") and M3's "a >500-item library scrolls clean"; nothing about how.
- **Done instead:** three mechanical changes. (1) Every lazy list that draws media now declares a `contentType` — the home and search `LazyColumn`s per row, `MediaRow`'s `LazyRow` per card (new `contentType` parameter, defaulted so no caller is forced to change), and both grids per cell — so a lazy layout can reuse a scrolled-off node instead of composing a new one. (2) `PosterCard`/`ThumbCard`/`LibraryCard` accept `width = Dp.Unspecified` to fill the space they are given, and the two grids use it; this deletes the `BoxWithConstraints` that wrapped **every** cell, i.e. one subcomposition per visible poster on every scroll. (3) The app now configures the Coil `ImageLoader` it had been leaving on Coil 3's bare defaults: 25 % of the heap as memory cache, a 256 MB disk cache under `cacheDir/image_cache`, and a 150 ms crossfade. Coil 3 gives a hand-built loader no disk cache at all unless asked, so artwork that fell out of memory was being re-fetched from the server on every scroll back.
- **Reason:** POLISH.md, "media list scrolling is not smooth". These are the standard, low-risk wins and none of them touch a ViewModel, a data flow or a fetch policy. Recorded here because the plan's `:core:ui` component contracts (a card takes a fixed `Dp` width) and its silence on image-loader configuration both changed.

<!-- END -->

<!-- BEGIN M9 (offline refresh + download quality) -->

## 2026-07-29 — the refresh signal fires on **both** connectivity edges, and two tests changed with it
- **Scope:** `:core:network` (`connectivity/ReconnectEdges.kt` → `ConnectivityEdges.kt`, `ReconnectEdgesTest` → `ConnectivityEdgesTest`), `:data` (`ReconnectRefresher` → `ConnectivityRefresher`), `:feature:home`, `:feature:library`, `:feature:search`, `:feature:detail`
- **Plan said:** docs/PLAN.md line 66 — `ConnectionStateProvider` "drives repository delegation + the single app-wide `OfflineBanner`". Nothing about how a screen that already fetched learns the connection changed. The M9 entry above ("the reconnect refresh signal drops its initial value") introduced `reconnectEdges()`, which emits **only** on a `false → true` edge.
- **Done instead:** the primitive is now `Flow<ConnectionState>.onlineStateChanges(): Flow<Boolean>` — the new online-ness on **every** change after the initial value, in both directions — and `:data` exposes it as `ConnectivityRefresher.connectivityChanged: Flow<Unit>`. All five ViewModels that collected `reconnected` collect `connectivityChanged` and run the same reload they already ran. `ReconnectEdgesTest`'s `losing the connection emits nothing` and `ReconnectRefresherTest`'s `does not fire when the connection is lost` pinned the one-way behaviour and could not survive the fix; each is replaced by its opposite (`losing the connection emits false` / `fires when the connection is lost`) in the renamed test classes, and every `drop(1)` / flapping property they shared a file with is kept. Net test count goes up, not down.
- **Reason:** the one-way signal *was* the bug. Switching to offline mode (`OFFLINE_FORCED`, from the home overflow toggle) or losing the network left every already-loaded screen showing server rows the app can no longer play — the home screen kept its online *Continue watching* and *Latest* rows next to the offline banner, and only a manual pull-to-refresh corrected it (`DelegatingJellyfinRepository` picks its source per call, so the refetch itself was always right). The `drop(1)` the earlier decision exists to protect is untouched: an ordinary launch still fetches exactly once. Going offline now costs one Room-backed reload per visible screen, which is cheaper than the network reload the online edge already triggered.

## 2026-07-29 — the home screen hides a library card with nothing behind it
- **Scope:** `:feature:home` (`HomeViewModel.fetchRows`)
- **Plan said:** docs/PLAN.md line 72 — Home shows `getUserViews` (MOVIES/TVSHOWS only); offline "rows from Room (resume=downloads w/ position>0; next-up=next downloaded episode per series; latest=recent downloads)".
- **Done instead:** a library is dropped from `HomeUiState.libraries` (the *My Media* cards) when its `getLatestMedia` call **succeeded and returned nothing**. A library whose call *failed* is kept.
- **Reason:** `OfflineJellyfinRepository.getUserViews` returns every cached `library_views` row, downloaded content or not, so offline the *My Media* row offered cards opening onto empty grids. The *Latest* sections below were already filtered exactly this way (`items.isNotEmpty()`), so this only makes the cards agree with the rows. Distinguishing failure from emptiness is what stops one flaky `getLatestMedia` online from making a library vanish from the home screen.

## 2026-07-29 — transcoded downloads ship after all, as a **download quality** setting
- **Scope:** `:core:common` (`model/DownloadQuality`), `:core:datastore` (`AppPreferences.downloadQuality`, `PreferenceKeys.DOWNLOAD_QUALITY`), `:core:database` (`DownloadEntity.quality`, schema v5), `:data:downloads` (`DownloadUrlFactory`, `DownloadFilePlanner`, `DownloadPaths`, `DownloadEnqueuer`, `DownloadQueue`), `:feature:settings`
- **Plan said:** docs/PLAN.md line 7 — "**Not v1:** … transcoded downloads". The download pipeline's file plan (line 79) fetches `/Items/{id}/Download`, "the original file untouched".
- **Done instead:** a `downloadQuality` preference (`ORIGINAL` — the default and the plan's behaviour — plus `HIGH`/`MEDIUM`/`LOW`) chooses between the original file and a server-side transcode requested as `/Videos/{id}/stream.mkv?static=false` with explicit H.264/AAC/Matroska parameters. `ORIGINAL` leaves every existing byte of the pipeline alone.
- **Amended 2026-07-29:** this entry originally said `mp4`, and shipped that way. It was wrong — see *"the transcode container is Matroska, because the mp4 the server muxes is unplayable"* below. Only the container changed; everything else in this entry stands.
- **Reason:** explicit user request, recorded in `docs/POLISH.md` under *Next steps* (2026-07-29). The tablet has 64 GB of usable storage and the library is full of 25–40 Mbps remuxes; downloading a season means choosing between the whole season at a watchable bitrate and two episodes at the source's. The plan's exclusion was a scoping decision about effort, not a judgement that the feature is wrong, and the escape hatch it leaves — "don't preclude" — is honoured: `ORIGINAL` is still the default, still the only path the plan describes, and the transcode is one branch inside `DownloadFilePlanner.media()`.

## 2026-07-29 — the chosen quality is stored **on the download row**, not read from the preference at run time
- **Scope:** `:core:database` (`DownloadEntity.quality`, `DatabaseConstants.DATABASE_VERSION` 4 → 5, `AutoMigration(4, 5)`, `DownloadQualityConverter`), `:data:downloads` (`DownloadEnqueuer`, `DownloadQueue.reconcile`)
- **Plan said:** docs/PLAN.md, "Download pipeline" → Enqueue lists the row's columns; quality is not among them, because transcoded downloads were out of scope.
- **Done instead:** `DownloadEnqueuer` reads `AppPreferences.downloadQuality` **once**, when the user taps *Download*, and stamps it onto the `downloads` row. `DownloadQueue.reconcile` builds every later file plan from `download.quality`, never from the live preference. Schema v5 adds one column with `defaultValue = "ORIGINAL"`, so the bump stays a Room `@AutoMigration` and an existing install keeps its queue.
- **Reason:** correctness, not tidiness. `reconcile` deliberately rebuilds the URL on every run (the server's base address rotates between LAN and remote), and the partial file on disk *is* the resume bookmark. A user who changes the setting while a transcoded download is half-finished would otherwise have its next run resume `/Items/{id}/Download` with `Range: bytes=N-`; that endpoint honours ranges, so original bytes would be appended to transcoded ones and the item would be marked `DOWNLOADED` as a silently corrupt file. Stamping the row makes the quality as immutable as the file name already is, for the same reason and with the same rule: Room holds the file plan, Room wins.

## 2026-07-29 — a transcoded download is not resumable, and its size is an estimate
- **Scope:** `:data:downloads` (`DownloadEnqueuer.toDownloadRow`, `DownloadQueue.ItemProgress`), `docs/features/download-quality.md`
- **Plan said:** docs/PLAN.md, "Download pipeline" → Progress/Resume: byte-level progress from `Content-Length`, and a `Range` request that "picks up exactly where a killed process left off" — the M7 definition of done measures it.
- **Done instead:** for a non-`ORIGINAL` download the server transcodes on the fly, so the response is chunked (no `Content-Length`) and `Range` is ignored. The row's `bytesTotal` is seeded from `runTimeTicks × (videoBitRate + audioBitRate)` at enqueue time and used as a **floor** by `ItemProgress` for as long as any file's real size is unknown, so the queue tab and the notification show an approximate percentage instead of an indeterminate bar. An interrupted transcode restarts from zero: `FileDownloader` already truncates and rewrites when a server answers a `Range` request with `200`, so the failure mode is a repeated transfer, never a corrupt file.
- **Reason:** the server cannot know the length of a file it has not finished encoding, and it cannot seek into one either. The alternatives were an HLS download (many files, a manifest to rewrite, and a plan-level departure far larger than this one) or no feature at all. `ORIGINAL` — the default — keeps the exact `Content-Length` and byte-exact resume the milestone's DoD measures, so the guarantee is not lost, it is a property of a quality the user opts out of.

## 2026-07-29 — the transcode container is **Matroska**, because the mp4 the server muxes is unplayable
- **Scope:** `:core:common` (`model/DownloadQuality.CONTAINER`), `:data:downloads` (`DownloadUrlFactory.transcodedVideoUrl`, `DownloadFilePlanner.media`, `DownloadPaths.mediaFileName`), `docs/features/download-quality.md`, `DownloadPathsTest`, `DownloadFilePlannerTest`, `DownloadQueueTest`
- **Plan said:** nothing — the plan excludes transcoded downloads entirely. The two entries above are what this amends: they specify `mp4`, and that is what shipped.
- **Done instead:** `DownloadQuality.CONTAINER` is `mkv`. The transcode is requested as `/Videos/{id}/stream.mkv?static=false` with the identical codec parameters (h264 / aac / bitrate / maxHeight / 2 channels / `EncodingContext.STATIC`), and a transcoded file lands as `<directory> (<quality>).mkv`. `ORIGINAL` is untouched, byte for byte: it still fetches `/Items/{id}/Download` and still keeps the server's own filename and extension.
- **Reason:** the mp4 was not a worse choice, it was a broken one. Verified on the test tablet: a `LOW` download produced `ftyp → free → mdat(size 0, "extends to end of file")` with the `moov` appended at the tail — the shape ffmpeg emits when it must mux mp4 without being able to seek back and patch the header, which is the only shape available to a server producing the file as it sends it. Media3's `Mp4Extractor` resolves a zero-sized `mdat` as running to EOF, which swallows the trailing `moov`, so it never finds the index and fails the load outright with `ParserException: Loading finished before preparation is complete, contentIsMalformed=true`. Offline playback of a transcoded download failed; online it silently fell through to server streaming, which is why it survived the first pass. A file that cannot be played is worthless for the one thing a download is for.
  Matroska has no such constraint — every element carries its own size as it is written, which is why it is the basis of WebM and of every live-streamed mkv — so the bytes are valid at every prefix and complete when the transfer ends. Media3 ships a full `MatroskaExtractor`, `mkv` is already in this app's own `DeviceProfileBuilder.SUPPORTED_CONTAINER_FORMATS` with h264 among its codecs, and jellyfin-android's device profile likewise offers `mkv` as a transcoding container — so this is a container both the server and the device were always going to agree on. MPEG-TS (`.ts`) would also have been progressively valid; it was not chosen because it carries no duration metadata, costs ~4 % in packetisation overhead, and is a worse file for the user who plugs the tablet into a computer.
- **Tests:** `DownloadPathsTest`'s *"a transcoded download is named for the mp4 it will actually receive"* becomes *"…for the container it will actually receive"* and now expects `.mkv`; `DownloadFilePlannerTest`'s transcoded-file-name test expects `.mkv` too. Neither is a weakened test — the assertion they made was the bug, and both are joined by a new `a transcoded download is never named mp4`, which pins the whole ladder against a regression and records the `contentIsMalformed` failure as its reason. `DownloadQueueTest`'s stub URLs follow for readability only.

## 2026-07-29 — Download on a season or a series downloads its **episodes**
- **Scope:** `:data:downloads` (`DownloadEnqueuer`, `DownloadApi`/`SdkDownloadApi`, new `FolderItems.kt`, `DownloadFilePlanner` + new `NotDownloadableException`, `DownloadErrorCopy`, `DownloadRepository` docs), `:feature:detail` (`ItemDetailUiState` — new `aggregateDownloadState`, `isDownloadContainer`, `downloadTargets`; `ItemDetailViewModel`), `docs/features/downloads.md`
- **Plan said:** docs/PLAN.md line 74 puts a *Download* button on the "ItemDetail (Movie/Series/Season)" screen **without saying what it downloads**, while lines 83–84 define enqueue as one `DownloadEntity` per item whose file plan fetches `libraryApi.getDownloadUrl(itemId)`. Read together they say "a season enqueues the season", which is what shipped.
- **Done instead:** the ambiguity is resolved as **containers expand**. `DownloadEnqueuer.enqueue` now returns `AppResult<List<DownloadEntity>>` and, when the item it re-fetched is a folder, replaces it with the episodes underneath: a `SEASON` becomes every episode of that season, a `SERIES` every episode of the show (one `tvShowsApi.getEpisodes(seriesId, seasonId?)` request for the ids, then the ordinary full re-fetch), each row stamped exactly as a direct tap on that episode would have stamped it — same fields, same paths, one download-quality read for the whole expansion. Episodes that already have a row are skipped unless it is `ERROR`, which is re-enqueued keeping its queue position and the bytes on disk. The container's own row, if one exists, is removed through the ordinary delete cascade. A folder that cannot be expanded (box set, library) is refused rather than queued. `DownloadFilePlanner` additionally throws `NotDownloadableException` for any folder (`isFolderItem` = the server's own `isFolder`, with a kind list as the fallback) *before* it builds a URL, and `DownloadErrorCopy` renders it as *"This is a show or a season, not a single video. Remove it and download the episodes."* On the detail page a season's button state is the aggregate of its episodes' states (`aggregateDownloadState`), and remove/cancel act on the episode rows rather than on the season id.
- **Reason:** user-reported bug (docs/POLISH.md): *"downloading a season fails with 'The server couldn't send this download (error 400)'"*. `/Items/{seasonId}/Download` hands a folder id to a file endpoint; the server answers `400`, `DownloadQueue` only retries `403`, so the row landed in `ERROR` for good — and, being keyed on the season, no retry could ever have worked. Expanding inside the downloads domain rather than in `ItemDetailViewModel` is deliberate: the ViewModel is one of several possible callers, a type check there would have to be repeated by each future one, and `enqueue(itemId)` is the only door into the pipeline. The other reading of the plan — a Download button that refuses containers outright — was rejected because "download this season" plainly means its episodes, and a season with no file of its own has nothing else it could mean.
- **Left out:** the **series** page's button has no aggregate state. That page loads seasons and next-up, not episodes, so there is nothing on it to aggregate, and giving it one would mean an extra episode fetch per series page. Its tap always enqueues, which is idempotent — expansion skips every episode already on the device — but it never reads *Downloaded*, and season cards on a series page carry no badge (they never did: a season has no row of its own). Deleting a whole series from its own page is likewise not offered; the season pages and the Downloads tab both do it.
- **Tests:** no test was weakened. `DownloadEnqueuerTest` keeps every existing case (its `row` accessor now reads the single captured row of a list) and gains twelve for expansion — order, dedupe, `ERROR` retry, the container-row cleanup, one quality for the whole season, the cache write, the empty and unexpandable containers, and a failing listing writing nothing. `DownloadFilePlannerTest` gains the folder guard (and a case pinning that "no media source" is *not* the same question), `DownloadErrorCopyTest` the honest copy, `DownloadRepositoryImplTest` a multi-row enqueue, `ItemDetailViewModelTest` seven container cases, and `aggregateDownloadState` gets its own test class.

<!-- END -->

<!-- BEGIN downloaded-metadata sync -->

## 2026-07-29 — downloaded items' cached metadata is kept current by a standing sync, not only at enqueue time
- **Scope:** `:data:downloads` (new `DownloadedMetadataRefresher` + `DownloadedMetadataRefresherTest`), `:app` (`JellyboostApplication`), `docs/features/offline-read.md`, `docs/features/downloads.md`
- **Plan said:** nothing about a download's metadata after it is downloaded. docs/PLAN.md line 57 defines `ItemEntity` as structured columns plus the full `BaseItemDto` blob with `source: BROWSE_CACHE|DOWNLOAD` ("DOWNLOAD rows never evicted"); the download pipeline (lines 83–86) writes that row **once**, at enqueue, and the only lifecycle event it then specifies is the delete cascade. The plan's one refreshing write is the browse-cache path, which the M6 offline-read rule explicitly forbids from touching a download's row. Read literally, a download's metadata is written once and is correct forever.
- **Done instead:** a new `@Singleton` `DownloadedMetadataRefresher` in `:data:downloads`, started from `JellyboostApplication.onCreate` beside `UserDataSyncTrigger`. Once per stretch of connectivity it reads `DownloadDao.allItemIds()`, fetches the full `DOWNLOAD_FIELDS` DTOs via `DownloadApi.getFullItems` (chunked at 50), fetches the series/season parents of what came back, and upserts the lot straight to `ItemDao` with `source = DOWNLOAD` — the same write `DownloadEnqueuer` performs for a fresh download, and deliberately **not** through `BrowseCacheWriter`. It borrows `UserDataSyncTrigger`'s trigger shape exactly (collect `ConnectionStateProvider.state`, map to online-ness, `distinctUntilChanged`, act on every `true` **including** the initial value), so one code path serves both "started online" and "came back online". Every failure is swallowed and logged; the next offline → online edge retries.
- **Reason:** "written once and correct forever" is false the moment anyone edits the library. A retitled film, an identify/refresh pass that replaces the artwork tags, a corrected overview, a renumbered episode, a renamed show — none of it ever reaches a downloaded item, so the offline library drifts permanently away from the library it is a copy of. The plan simply does not cover the case; this fills the gap rather than contradicting it, and it costs one batched request per online stretch. The immediate trigger was the lean-write bug (an older build let a browse-list DTO replace the rich blob, leaving downloaded films with a blank offline detail page): `OnlineJellyfinRepository.getItem` with `full = true` already repairs such a row, but only the one the user happens to open, so a device that upgraded across the bug would need a manual visit per download. The first pass of this sync heals all of them at once — which is a **side effect**, not the purpose, and the KDoc and both feature docs say so in as many words so that a future reader who knows the bug is fixed does not delete the class as spent migration code.
- **Two deliberate departures from `DownloadEnqueuer`, whose write this otherwise mirrors:**
  - `cachedAt` is **preserved** for a row that already exists, and stamped `now` only for a row this pass creates (a parent never cached). `cachedAt` is the offline "recently downloaded" ordering key, so re-stamping the whole table would reshuffle the offline home into refresh order on every sync. The enqueuer writes `now` because for a fresh download `now` genuinely is the download time.
  - The fetch is chunked at 50 ids. The enqueuer never needs it (it fetches one item, or one season's episodes); here the ids travel in one `getItems` query string, and a few hundred downloaded episodes would build a URL a reverse proxy may reject.
- **Tests:** 20 new cases in `DownloadedMetadataRefresherTest`, no existing test touched or weakened — when it fires (app start online, offline → online, never while offline, no fire between two offline reasons, once per stretch however often asked, re-armed by losing the connection, no API call and no session restore with an empty downloads table); what it writes (`source = DOWNLOAD` never `BROWSE_CACHE`, an episode's series and season alongside it, a parent that is itself downloaded not fetched twice, `cachedAt` preserved for an existing row and stamped for a new one, three batches for 120 ids); what it survives (a failing fetch, one failing batch of several, an item the server no longer knows, a failing parent fetch, an unrestorable session, an unreadable downloads table, a failing write).

<!-- END -->

<!-- BEGIN scroll performance, round 2 -->

## 2026-07-29 — the grid "lag" is the **debug build**, measured: 4.2 % janky vs 0.5 % in release
- **Scope:** measurement only — no production behaviour changed by this entry. `app/build.gradle.kts` (release `signingConfig`).
- **Plan said:** docs/PLAN.md's performance targets ("scrolling stays smooth", M3's ">500-item library scrolls clean") and M10 "release hardening", which owns R8, baseline profiles and real signing.
- **Done instead:** the release build type now sets `signingConfig = signingConfigs.getByName("debug")`, so a release-mode APK can be installed on the test tablet and profiled. This is a **local measurement aid**, not release signing — M10 still owns that — and `isMinifyEnabled` is still `false`, so what was measured is the debuggable-vs-not difference alone, with R8 out of the picture.
- **Reason:** round 1 (`contentType`, no per-cell `BoxWithConstraints`, a configured Coil `ImageLoader`) landed and the gallery was still reported laggy — on a debug build, which is the only build that had ever been installed on the tablet. A debuggable app runs with ART's optimisations restricted, and Compose is exactly the allocation- and megamorphic-call-heavy code that pays for that. The hypothesis had to be confirmed or ruled out before spending more effort on the image pipeline. It was confirmed, decisively.
- **Method:** test tablet, portrait, 1600×2560 @ 2.25x, **90 Hz** (11.1 ms budget). Films library, ~500 posters, `GridCells.Adaptive(110.dp)` → 5 columns of 126dp (285 px). Per run: warm the disk cache with a full pass, force-stop (so the memory cache is cold — the case the user feels), reopen the grid, `dumpsys gfxinfo <pkg> reset`, 16 one-way fling-downs 1.4 s apart, `dumpsys gfxinfo <pkg>`. Arrival on the grid is asserted with `uiautomator dump` before measuring. Two traps worth recording: `monkey` injects a rotation event and **unlocks auto-rotate**, which silently rotated the tablet to landscape and put the swipe coordinates off-screen (use `am start`); and janky-**percentage** is not comparable across runs whose total frame count differs, so absolute *Frame deadline missed* counts are quoted next to it.
- **Numbers** (16 flings; janky % / 50th / 90th / 95th / 99th / deadline misses / Slow UI thread):

  | build | janky | 50th | 90th | 95th | 99th | missed | slow UI |
  |---|---|---|---|---|---|---|---|
  | debug, round 1 (run A) | 4.09 % | 13 ms | 32 ms | 93 ms | 109 ms | 33 | 30 |
  | debug, round 1 (run B) | 4.25 % | 12 ms | 30 ms | 89 ms | 121 ms | 40 | 36 |
  | **release**, round 1 | **0.49 %** | **7 ms** | **9 ms** | **10 ms** | **14 ms** | **9** | **0** |
  | debug, round 2 (3 runs) | 3.4–4.7 % | 10–13 ms | 23–36 ms | 77–89 ms | 121–150 ms | 35–38 | 30–38 |
  | **release**, round 2 | **0.49 %** | **7 ms** | **9 ms** | **10 ms** | **14 ms** | **9** | **0** |

  GPU time is 5–9 ms in every run and *Slow bitmap uploads* is 0 in every run: the frame cost is on the **UI thread**, and it is ~8× larger when the app is debuggable. The release figures are reproducible to the frame (three runs: 0.49 %, 0.48 %, 0.49 %; nine missed deadlines each). Release already meets the plan's target on the same content, device and server — **before** R8 and before baseline profiles, both still M10's to add. The practical consequence: perceived scroll quality must be judged on a release-mode build, and a debug install is not evidence of a performance bug.

## 2026-07-29 — artwork is requested at the size it is drawn, from one dp knob per surface
- **Scope:** `:data` (new `mapper/ArtworkRequestWidths.kt` + `ArtworkRequestWidthsTest`, `mapper/ImageUrlFactory` — the three `*_MAX_WIDTH` constants are gone, `mapper/ItemMapper`, `cache/ItemEntityMapper`, `di/DataModule`)
- **Plan said:** nothing about image request widths. `ImageUrlFactory` carried three hard-coded pixel constants — `POSTER_MAX_WIDTH = 400`, `THUMB_MAX_WIDTH = 640`, `BACKDROP_MAX_WIDTH = 1280` — a one-size-fits-all guess.
- **Done instead:** each surface declares the widest width **in dp** it ever draws that artwork at (`POSTER_DP = 128`, `THUMB_DP = 224`, `BACKDROP_DP = 512`); `ArtworkRequestWidths.forDensity()` multiplies by the display density and snaps up to a bucket. Hilt resolves it once from the real display (`DataModule.provideArtworkRequestWidths`); the two mappers take it as a constructor parameter defaulted to a 2.0x baseline, so unit tests still build a mapper without a display. On the test tablet posters now come back **320×480 instead of 400×600** (verified by reading Coil's disk cache off the device) — 36 % fewer pixels on the wire, in the disk cache, and through the decoder on every memory-cache miss. On a 3.0x phone the same knob asks for 480, which is *more* than the old constant: 400 was under-serving dense phones while over-serving this tablet, which is what a fixed pixel constant does.
- **Reason:** a user question, and the right one — Coil's disk cache holds the bytes the *server* sent, so every memory-cache miss re-decodes and rescales them. Requesting the display size makes the cached bytes *be* the display-resolution thumbnail, with nothing downscaled on the way to the screen. Bucketing rather than an exact pixel width keeps the URL stable across densities and app versions, which is what stops the server's resized-image cache and Coil's disk cache from being fragmented or needlessly invalidated.
- **Honest result:** this did **not** measurably improve scroll jank — round 2's debug runs sit inside round 1's run-to-run spread (see the table above). Decode runs on `Dispatchers.IO`, and the frame data says the UI thread, not the decoder, is what misses deadlines. It is kept because it is strictly less work — fewer bytes fetched, cached and decoded — and because it replaces a guess with a derivation, not because it bought frames.
- **Not done, and why:** (1) **A decoded-bitmap cache on disk.** Raw bitmaps are ~485 KB per poster against ~40 KB of JPEG, and reading one back is not obviously cheaper than decoding; right-sizing the JPEG reaches the same end without a second cache to keep coherent. (2) **Explicit `SizeResolver`/`.size()` on requests.** Verified unnecessary: every `JellyfinAsyncImage` call site passes bounded, tight constraints (`.size()`, `.fillMaxWidth().aspectRatio()`, or `.fillMaxWidth().height()`), so Coil's `ConstraintsSizeResolver` already resolves an exact pixel size and nothing falls back to source size. (3) **Suppressing crossfade on cache hits.** Already Coil 3.4's behaviour — `CrossfadeTransition.Factory.create` returns `NONE` when `dataSource == MEMORY_CACHE`, and the Compose path goes through the same factory. Measured with crossfade removed entirely anyway: absolute deadline misses got *worse* (49 vs 35), and only the percentage looked better because there were half as many frames to divide by. Crossfade stays at 150 ms. (4) **A wider grid prefetch window.** `DefaultLazyGridPrefetchStrategy` already composes the next line ahead, which starts its image requests a row early; the opt-in `LazyGridCacheWindowPrefetchStrategy` is experimental and would compose *more* cells per frame on the UI thread — the one resource the frame data shows saturated. No evidence asked for it. (5) **Baseline profiles and R8** — M10's, per the plan, and the release numbers say they are not needed to hit the target.
- **Left alone:** `:data:downloads` keeps its own `PRIMARY_IMAGE_WIDTH` / `BACKDROP_IMAGE_WIDTH` / `SERIES_IMAGE_WIDTH`. Artwork saved beside a download is written once and has to outlive the screen it was downloaded on, so it stays sized generously and independently of the display currently attached.

<!-- END -->

<!-- BEGIN reachability re-probe on session change -->

## 2026-07-29 — the reachability probe re-runs on every session change, not only on network changes
- **Scope:** `:core:network` (`connectivity/ConnectionStateProvider` + `ConnectionStateProviderTest`)
- **Plan said:** docs/PLAN.md line 65 enumerates the probe's triggers: `ServerReachabilityProbe` (3s `getPublicSystemInfo` on **network change / app resume / reported failure**; rotates `ServerAddressEntity` candidates)". Session changes are not on that list.
- **Done instead:** `ConnectionStateProvider` now also collects `SessionStateHolder.state`, drops the launch-time `Unknown`, maps each session to its identity (`serverId` + `userId`, `null` once signed out), applies `distinctUntilChanged`, and calls the existing `refresh()` on every distinct identity. No new type, no new trigger mechanism — it drops a token in the same conflated probe channel as the other three triggers, so the `PROBE_DEBOUNCE_MS` spacing and the single-consumer guarantee are untouched.
- **Reason:** a bug reproduced on the tablet: **on a fresh install the first sign-in left the app claiming it could not reach the server until the process was restarted.** The plan's three triggers are all *external* events, but the probe's **address source is the session** — `ServerReachabilityProbe.candidateAddresses()` reads `SessionStateHolder.state.value` and returns an empty list when nobody is signed in, which is a deliberate `false` ("no server to be reachable"). At launch the network-available probe therefore correctly logged `No server address to probe` and set `OFFLINE_SERVER_UNREACHABLE`; the user then signed in successfully, and because signing in is neither a network change nor an app resume nor a failed request, nothing re-asked. The stale verdict routed `DelegatingJellyfinRepository` offline for the whole app run. Restarting fixed it because `SessionRepository.restoreSession()` runs before the launch probe, which is why every device walk with pre-existing credentials missed it. The plan's trigger list is an omission rather than a constraint: an input to the probe changed, so the probe has to re-run.
- **Why here rather than in the sign-in path:** `SessionStateHolder` is the one cell both `AuthRepository` (sign-in) and `SessionRepository` (restore, sign-out) write to and it already lives in `:core:network`, so observing it covers all three transitions at one site with no new dependency and no way for a future session writer to forget the call. Wiring `refresh()` into `AuthRepository.completeAuthentication` instead would have fixed only sign-in and left restore and sign-out to be remembered separately.
- **Deliberate consequences:** (1) signing **out** re-probes too, so the state says "no server" instead of the last session's verdict; (2) a normal launch with a stored session now costs a second probe (one for the network, one for the restored session) — the debounce spaces them, and it is exactly the probe that makes a restored session's address get tried; (3) the offline→online edge the fix produces is *wanted*: `ConnectivityRefresher`, `UserDataSyncTrigger` and `DownloadedMetadataRefresher` all watch `ConnectionStateProvider.state`, so the screens fetch as soon as sign-in lands. There is no loop — a probe never writes session state, and identical sessions are collapsed before they reach `refresh()`.
- **Tests:** 5 new cases in `ConnectionStateProviderTest` (12 → 17), none of the existing 12 touched or weakened — the fresh-install sequence end to end (unreachable with no session → session appears → ONLINE, with the network never moving), no probe for the launch `Unknown`, a re-probe on sign-out, no probe when the same session is republished with only a new server version, and one probe for a burst of eight same-identity emissions.

<!-- END -->

<!-- BEGIN transcode size estimate uses the source bitrate -->

## 2026-07-29 — the transcode size estimate uses the source bitrate when it is under the cap
- **Scope:** `:data:downloads` (`DownloadEnqueuer.expectedBytes`, `DownloadEnqueuerTest`, `DownloadFixtures`)
- **Plan said:** nothing about size estimates — the formula being amended is this log's own, from *"a transcoded download is not resumable, and its size is an estimate"* above: `bytesTotal` seeded from `runTimeTicks × (videoBitRate + audioBitRate)`, i.e. runtime × the quality tier's **cap**.
- **Done instead:** the bitrate in that product is now the *effective* one: `min(cap, mediaSources[0].bitrate)` when the source bitrate is known and positive, the cap alone when it is missing or zero. `ORIGINAL` still returns the server's exact file size, and the no-runtime fallback is unchanged.
- **Reason:** the cap is a ceiling the server is told not to exceed, not a prediction — most sources (HEVC especially) sit well under it, and a transcode can't need more bits per second than the source carries for the whole runtime. Measured on the final polish walk (docs/POLISH.md): a LOW episode estimated **552 MB** and landed at **232 MB**. `min(cap, source)` keeps the estimate a deterministic upper bound — no empirical fudge factor — while collapsing the error whenever the source rate is the binding constraint. The estimate can still overshoot when the encoder undershoots the cap on easy content; that residual is inherent to estimating a file that does not exist yet.
- **Tests:** the pre-existing *"a transcoded download is sized from its runtime and bitrate instead"* now pins its fixture's source bitrate **above** the cap, so it still guards the cap-wins branch rather than passing vacuously; joined by *"a transcoded download of a source under the cap is sized from the source bitrate"* and *"a transcoded download with no source bitrate falls back to the quality cap"*. `DownloadFixtures.mediaSource`/`movie` gained a `bitrate`/`sourceBitRate` parameter defaulting to `null`, so every existing fixture call is untouched.

<!-- END -->

<!-- BEGIN cancel keeps finished episodes -->

## 2026-07-29 — Cancel on a season keeps the episodes that already finished
- **Scope:** `:feature:detail` (`ItemDetailViewModel`, `ItemDetailUiState.UserMessage`, `ItemDetailScreen`, `strings.xml`, `ItemDetailViewModelTest`)
- **Plan said:** docs/PLAN.md line 76 gives the queue tab "progress %, speed, pause/resume/**cancel**, reorder" — cancel exists, but the plan predates container downloads (*"Download on a season or a series downloads its episodes"*, above) and says nothing about what cancelling the container does to episodes that already completed.
- **Done instead:** the detail screen's Cancel on an in-flight container now partitions the season's rows and deletes only the ones that are queued, transferring, paused or failed — `DownloadState.Downloaded` rows are kept — and a snackbar says so ("Download cancelled — N finished episode(s) kept", a plural resource). The confirmed **Remove** path is untouched: it still deletes every row, completed included. Single-item cancel is unaffected.
- **Reason:** observed on the final polish walk (docs/POLISH.md): cancelling a season three episodes in silently destroyed those three finished, playable files. The punch list asked whether cancel should *confirm*; keeping the finished episodes is strictly better than warning about losing them — Cancel stays immediate (consistent with the queue tab's deliberately unconfirmed cancel) and stops being destructive at all. The only thing a dialog could have protected is now simply not at risk.
- **Deliberate consequence:** a partly-kept season aggregates back to *NotDownloaded* — that is the pre-existing, test-pinned behaviour (*"a season with only some episodes downloaded still offers to download the rest"*) — so the detail button then offers **Download** for the missing episodes rather than Remove. Removing the kept episodes goes through the Downloads screen's confirmed delete. The aggregate was left alone precisely because changing it would have weakened that test.
- **Also:** `UserMessage` went from `enum class` to `sealed interface` because the new message carries the kept count for the plural (precedent: `:feature:auth`'s `AuthErrorMessage`); all other messages became `data object`s and no call site changed shape. `:feature:downloads`' `DownloadsMessage` stays an enum — it has no count-carrying message.
- **Tests:** *"cancelling a queued season cancels only the episodes that have rows"* gained an assertion (message is plain `DownloadDeleted` when nothing was kept) and lost none; new cases cover the partial cancel keeping the finished episode and emitting the counted message, the post-cancel season offering to download the rest, and a confirmed delete still removing what a cancel would have kept.

<!-- END -->

<!-- BEGIN portrait banner height is viewport-proportional -->

## 2026-07-29 — the portrait detail banner is a share of the viewport height
- **Scope:** `:feature:detail` (`ItemDetailScreen`: `backdropHeight()`, `PORTRAIT_BACKDROP_FRACTION`, `MAX_BACKDROP_HEIGHT`)
- **Plan said:** docs/PLAN.md line 45 lists `BackdropHeader` as a `:core:ui` component with no sizing rule; the sizes were implementation constants (220dp, 320dp above the 720dp width breakpoint).
- **Done instead:** in portrait (`maxHeight > maxWidth`) the banner is `0.40 × maxHeight`, coerced between the old width-derived value (as the floor) and 560dp (so the facts and Play button stay on the first screenful). Landscape keeps the width-based constants byte for byte. `BackdropHeader` itself is untouched — the screen just passes a computed height.
- **Reason:** the width-only breakpoint misfired on the test tablet: at ~753dp wide in portrait it took the "wide" 320dp branch on a ~1200dp-tall screen, stranding the artwork at the top with dead space below (docs/POLISH.md). A height share scales with the actual viewport: ~480dp on the tablet in portrait, ~320dp instead of 220dp on a ~360×800dp phone (the same fix, proportionally), and unchanged in landscape where vertical space is scarce.

<!-- END -->

<!-- BEGIN device id is app-generated, not the SDK's ANDROID_ID default -->

## 2026-07-29 — the device id is an app-generated UUID, not the SDK's ANDROID_ID default
- **Scope:** `:core:datastore` (new `DeviceIdStore` / `SharedPreferencesDeviceIdStore` / `DeviceIdProvider` + `DeviceIdProviderTest`, `PreferenceKeys`, `DatastoreModule`), `:core:network` (`ApiClientProvider`), `docs/features/auth.md`
- **Plan said:** nothing about device-id derivation — M1 (docs/PLAN.md line 100) covers discovery, login, token storage and session restore only. The SDK default was used implicitly: `createJellyfin { context = … }` falls back to `androidDevice(context)`, which is literally `Settings.Secure.ANDROID_ID` (confirmed by decompiling `jellyfin-core-android` 1.8.12).
- **Done instead:** the client is built with an explicit `DeviceInfo(id = DeviceIdProvider.deviceId, name = androidDevice(context).name)`. The id is a random UUID generated once per installation and persisted in a plain `SharedPreferences` file of its own (`device_identity`; written with `commit()` — losing the once-per-install write to a crash would present a new device on the next launch). It is deliberately not encrypted (it travels in every request's `Authorization` header and is shown verbatim in Dashboard → Devices) and deliberately not cleared on sign-out (it is identity, not a credential; keeping it re-uses the same Devices row).
- **Reason:** the recurring "Your session expired" bug. A Jellyfin server keeps **one access token per (user, device id)** — signing in with an already-registered device id revokes that id's previous token. Since Android 8 the SSAID is scoped per *signing key*, not per package, and the release profiling variant (debug-signed by design, DECISIONS.md 2026-07-29) is signed with the same key as the debug app — `dumpsys package` shows identical `signatures=[4daaf536]` for both installs. So both presented the same device id, and the release variant's first sign-in (installed 11:32 on the 29th) revoked the debug app's token (last written 17:59 on the 28th): every authenticated call 401'd until re-login, and each re-login on either install would have killed the other again.
- **Deliberately not done:** seeding the new store with the ANDROID_ID-derived id when a session already exists (the "keep existing installs signed in" migration). Both installs on the tablet have a stored session, so both would seed the *same* id and the collision would survive the fix permanently — the heuristic cannot tell which install "owns" the old id. It would also have needed a synchronous `EncryptedSecureCredentialStore` read inside a singleton constructor that `SessionRepository` itself depends on, and the debug session it would preserve is already dead. Cost accepted: **one re-sign-in per install** after this upgrade (the id changes, so the server sees a new device).
- **Follow-up (report only, not built):** there is still no 401-driven logout — a dead token leaves the app `LoggedIn` with per-screen error copy, and the only escape is Settings → Sign out. A later change should debounce N consecutive `Unauthorized` results on authenticated calls into `SessionRepository.signOut()` (never on the login endpoints, never while offline), letting the existing nav redirect to ServerSetup take over.

<!-- END -->

<!-- BEGIN home softens "patch, never refetch" to a debounced membership refresh -->

## 2026-07-29 — Home softens "patch, never refetch" to a debounced membership refresh
- **Scope:** `:feature:home` (`HomeViewModel`, `HomeUiState`), `:data` (`ConnectivityRefresher.isOnline`)
- **Plan said:** "`UserDataRepositoryImpl` — **local-first always**: upsert Room (`toBeSynced=true`) → emit on `UserDataEventBus` (SharedFlow; every list ViewModel patches in-memory items instantly, Swiftfin pattern)" (docs/PLAN.md, "Data layer"), with M4's DoD "home row patches without refetch".
- **Done instead:** The instant patch stays and is now the only thing the user waits for, but home adds two things on top. (a) `withUserData` treats *Continue watching* / *Next up* as rows of unfinished items: a change that says `played` evicts the item rather than patching it. (b) A change whose `played` flipped — or one for an item no row shows — queues a debounced (1.5 s), silent re-fetch of `getResumeItems()` + `getNextUp()` only: online only, no spinner, no `isRefreshing`, no error state, *Latest* untouched. Local values published this session are re-applied on top of the fetched rows and cleared by any full load. Position-only writes deliberately do not trigger it. `ConnectivityRefresher` gained `isOnline` so a feature module can ask without depending on `:core:network`.
- **Reason:** A patch can only rewrite a card already on screen under that exact id, so three user-visible cases were unfixable by it: a watched movie stayed in *Continue watching*, *Next up* never advanced to the next episode, and *Mark watched* on a series/season publishes the container's id, which matches no episode card (docs/POLISH.md, "New run"). Row *membership* is a server-side question; the debounce keeps "mark a season watched" at one pair of requests, and re-applying the local values keeps the read from overtaking its own write (`StaleUserDataRegressionTest`'s rule). Position is excluded because `PlaybackReporter` writes every five seconds, which would turn the debounce into a poll.
- **Tests:** one existing test re-pointed, not weakened — `patches a loaded row when user data changes elsewhere, without refetching` now uses a favourite change (identical assertions plus `getNextUp` exactly once), because a played change now legitimately evicts and refreshes; the played behaviour is pinned by four stricter new tests (same-frame eviction with zero requests, *Next up* advancing without re-fetching views/latest, container-id refresh, 5-toggle burst → one refresh, offline evicts without fetching, stale server rows not resurrecting local state, pull-to-refresh taking the server's answer, silent-refresh failure leaving rows untouched, position reports never refetching).

<!-- END -->

<!-- BEGIN the storage location picker ships now, backed by secondary volumes -->

## 2026-07-29 — M9 polish: the storage location picker ships now, backed by secondary volumes
- **Scope:** `:data:downloads` (`storage/StorageLocationManager`, `storage/StorageVolumeProvider`, `FileDownloadStorage`, `DownloadRepository`), `:core:datastore` (`AppPreferences`, `PreferenceKeys`), `:feature:settings`
- **Plan said:** docs/PLAN.md line 87 — "**Storage:** default `getExternalFilesDir(null)/downloads` [D]; optional SAF tree or secondary `getExternalFilesDirs` volume (SD). `DownloadStorage` interface hides File vs DocumentFile. v1: location change only when no downloads exist (or \"delete all and switch\") [D]; `MoveStorageWorker` deferred." Line 77 lists a "storage location picker" in Settings. This supersedes the reasoning of DECISIONS.md 2026-07-29, *"M9: the storage location picker does not ship with the settings screen"*, which deferred the picker until SAF existed.
- **Done instead:** the picker ships, backed by the plan's **secondary-volume** route only. `StorageLocationManager` (the class docs/PLAN.md:50 names) resolves the downloads root from `context.getExternalFilesDirs(null)`; the chosen volume is persisted as a stable token (volume UUID, or `"primary"`) under the renamed key `download_storage_volume` (was the unread `download_storage_uri`), and an unmounted choice falls back to the primary volume with the fallback surfaced in Settings. `DownloadStorage`'s interface is unchanged and every path stays `java.io.File`. The plan's v1 policy is enforced in `DownloadRepository.setStorageLocation`: unknown volume → failure; downloads exist and the caller did not agree to lose them → failure; agreement → stop the queue, run the delete cascade for every row, then move the root. SAF/arbitrary-tree picking and `MoveStorageWorker` remain deferred.
- **Reason:** the user asked for a configurable path (SD card) directly (docs/POLISH.md, "New run"). The earlier entry assumed a picker needs SAF, which is not true of the plan's other route: app-specific directories on a secondary volume need no runtime permission, no persisted URI grant and no `DocumentFile`, so the whole pipeline — planner, queue, downloader, delete cascade, offline playback — keeps working unchanged, and the app-private wipe-on-uninstall property holds on the card too. Deferring it further would have blocked a real user need on work (SAF) that buys nothing for the SD-card case. The delete-all guard is not caution: `DownloadFileEntity.path` is absolute and is only re-resolved on (re-)enqueue, so files left on the old volume would keep playing until the card came out and then silently fall back to streaming.

<!-- END -->

<!-- BEGIN home renders the server-configured section layout -->

## 2026-07-29 — Home renders the section layout configured in jellyfin-web, not a hardcoded one
- **Scope:** `:core:common` (new `HomeSectionType`), `:data` (new `homelayout/` — `HomeLayoutRepository`, `resolveHomeSections`, `DEFAULT_HOME_SECTIONS`), `:core:datastore` (new `HomeLayoutStore` / `SharedPreferencesHomeLayoutStore` / `HomeLayoutStoreModule`), `:feature:home` (`HomeViewModel`, `HomeUiState.sections`, `HomeScreen`), `docs/features/home.md`, `docs/notes/home-sections-feasibility.md`
- **Plan said:** "Home | `getUserViews` (MOVIES/TVSHOWS only), `getResumeItems(limit=20)`, `getNextUp(limit=20)`, `getLatestMedia(parentId, 16)` per library" (docs/PLAN.md, "Screens") — a fixed row set in a fixed order, with no mention of DisplayPreferences.
- **Done instead:** the row order and visibility come from the user's own jellyfin-web configuration. `HomeLayoutRepository` reads the `usersettings` DisplayPreferences record with the legacy `client = "emby"` partition key (both strings load-bearing: any other id is MD5-hashed into an unrelated record, any other client reads a private, always-empty one), resolves the ten `homesectionN` slots — each missing, empty or unrecognised value falling back to *that slot's* jellyfin-web default, `folders` accepted as the legacy alias for the libraries row — then drops `none` and de-duplicates. The resolved list is persisted (`home_layout`, a plain prefs file of its own) and is the offline answer; with nothing persisted the answer is jellyfin-web's `DEFAULT_SECTIONS`, which is exactly the plan's fixed order, so an unconfigured account sees no change. The call never throws and never yields an unrenderable layout. `HomeViewModel` fetches **only the visible rows** (a hidden *Next Up* costs no `getNextUp`; a layout with neither the libraries row nor *Latest* skips `getUserViews` entirely) and the debounced membership refresh skips hidden rows too; `HomeScreen` iterates `HomeUiState.sections`. Section types v1 has no row for (`resumeaudio`, `resumebook`, `livetv`, `activerecordings`) are carried through resolution and skipped at render, so hiding one still moves the rows around it correctly. Resolution happens on every full load (initial, pull-to-refresh, connectivity edge) — no polling.
- **Reason:** docs/POLISH.md's "New run" asked whether the server-side home configuration was readable; `docs/notes/home-sections-feasibility.md` verified it is, with one SDK call we already ship, and that jellyfin-androidtv honors it the same way. The plan's fixed order was a reasonable M2 default, not a decision to ignore the user's configuration — a user who reorders or hides rows on the web expects the app to agree. The per-slot default fallback is the load-bearing part: a fresh account has *no* `homesectionN` keys at all, so "missing" has to mean "client defaults", not "empty home screen".
- **Deliberately not done:** the per-library exclusions in `User.Configuration` (`LatestItemsExcludes`, `MyMediaExcludes`, `OrderedViews`, `HidePlayedInLatest`), which need a second `GET /Users/{id}` for full web parity; rendering `librarybuttons` as large buttons (both spellings draw the existing tile row, once, since two lazy items under one key would crash); and any way to edit the layout from the app. Consequence accepted: the *My Media* cards are filtered to libraries with something behind them using the *Latest* answers, so a layout that hides *Latest* lists every visible library — offline including ones with no downloads.
- **Structure:** deliberately **not** a `JellyfinRepository` method. That interface is the browse contract, split online/offline and delegated per call; this is one piece of configuration whose offline answer is a cache of the last layout rather than a Room query, and which must never surface a failure — so both browse implementations were left untouched. The cache lives in `:core:datastore` but outside `AppPreferences`/`PreferenceKeys`: it is a disposable server-derived value, not a setting the user chose here.
- **Tests:** 28 new — the decode (every value, case/whitespace, `folders`, missing, unknown), the resolver (defaults from an empty map, full layout in order, `none` dropped without disturbing later slots, garbage → slot default, duplicate deduped first-wins, everything hidden, out-of-range keys ignored), the repository (persists a successful fetch, asks for the exact `usersettings`/`emby` record, empty record → defaults, fetch failure → persisted then defaults, offline → cache with no request, offline fresh install → defaults) and the ViewModel (order reaches the state, hidden row neither fetched nor shown, libraries row without *Latest*, no library-backed row → no `getUserViews`, layout re-resolved per refresh, membership refresh skipping hidden rows and skipping entirely when both are hidden). No existing test weakened: the 28 existing `HomeViewModelTest` cases changed only by the new constructor argument and stay green on the default layout.

<!-- END -->

<!-- BEGIN a transcoded download's size stops being a ceiling and becomes a measurement -->

## 2026-07-29 — a transcoded download's size stops being a ceiling and becomes a measurement
- **Scope:** `:core:database` (`DownloadEntity.projectedBytes` + `.sizeIsExact`, `DATABASE_VERSION` 5 → 6,
  `AutoMigration(5, 6)`, `DownloadDao.updateProgress`/`completedSiblings`, new `SchemaMigrationTest`),
  `:data:downloads` (new `engine/MkvClusterScanner` + `engine/TranscodeSizeProjector`, `FileDownloader`'s new
  `MediaChunkSink` tap, `DownloadQueue.projectorFor`/`ItemProgress`, `DownloadEnqueuer.sizeEstimate`/`remuxBytes`/
  `siblingSeed`, `DownloadUrlFactory.transcodedVideoUrl`, `DownloadItem.sizeCertainty`/`displayTotalBytes`,
  `DownloadRepositoryImpl`), `:feature:downloads` (new `DownloadProgressRatchet`, `DownloadRows`, `DownloadsUiState`,
  `DownloadsViewModel`, `DownloadsScreen`, `strings.xml`), `docs/features/download-quality.md`,
  `docs/notes/download-size-estimation.md`
- **Plan said:** docs/PLAN.md excludes transcoded downloads entirely ("**Not v1:** … transcoded downloads"), so it says
  nothing about sizing one. What this amends is this log's own reasoning, from *"the transcode size estimate uses the
  source bitrate when it is under the cap"* (2026-07-29): "`min(cap, source)` keeps the estimate a deterministic upper
  bound — **no empirical fudge factor** … The estimate can still overshoot when the encoder undershoots the cap on easy
  content; that residual is inherent to estimating a file that does not exist yet."
- **Done instead:** the residual is no longer accepted as inherent. Three mechanisms may now lower the figure below the
  ceiling, and a fourth stops the ceiling being needed at all. (1) `MkvClusterScanner` reads Matroska cluster timestamps
  out of the bytes `FileDownloader` is already copying, and `TranscodeSizeProjector` turns them into
  `bytesReceived × runtime / mediaTimeReceived` on the existing 500 ms/1 % throttle cadence, clamped into
  `[bytesReceived, ceiling]`. (2) `DownloadEnqueuer.siblingSeed` seeds an episode from the median bytes-per-millisecond
  of up to eight finished episodes of the **same series at the same quality**. (3) `DownloadEnqueuer.remuxBytes`
  recognises the requests the server answers with a video stream copy and computes the size arithmetically. (4) The
  Downloads screen words the figure three ways — `"X"` exact, `"~X"` projected, `"up to X"` ceiling — and
  `DownloadProgressRatchet` keeps the displayed percent monotone per item for the session, holding at 99 % until
  `DOWNLOADED`. Schema v6 adds two additive columns; `bytesTotal` is never overwritten, and the completion path still
  snaps totals to written bytes.
- **Reason:** the earlier entry's "no fudge factor" rule was about *what kind of number is allowed*, not about how good
  the number may get, and this change keeps that rule while retiring the resignation attached to it. A LOW episode
  estimated 552 MB and landed at 232 MB; the ceiling was correct and useless. Every figure introduced here stays
  principled by the same test the fudge factor failed — it is **measured** (the projection is this transfer's own output
  bitrate; the seed is what this show's finished episodes actually weigh on disk), **conditioned** (per item, or per
  series *and* quality — never a global constant applied to everything), and **explainable** (the projection is
  arithmetic over bytes the user is watching arrive; the seed comes from rows visible on the Downloads screen). The
  global observed-ratio store stays rejected for exactly the reasons it always was, and `docs/notes/download-size-
  estimation.md` records both verdicts side by side. Everything is clamped by the old ceiling, so no path here can be
  worse than what shipped this morning.
- **Verified, not assumed:** the remux rule was checked against `EncodingHelper.CanStreamCopyVideo` in jellyfin
  `release-10.11.z` rather than inferred. That method runs ~a dozen gates; for the exact URL this client sends, all but
  four are inert because we send none of `profile`, `level`, `maxRefFrames`, `maxVideoBitDepth`, `videoRangeType`,
  `framerate`, `maxWidth`, `deInterlace`, `requireNonAnamorphic` or a subtitle stream index. So the four conditions
  checked (h264 exact case-insensitive codec match; `height` present and ≤ `maxHeight`; `bitRate` present, positive and
  ≤ `videoBitRate`; input container not `avi`) are sufficient rather than merely necessary. Two asymmetries decided the
  design: a **null** stream height fails the gate, and a **null** stream bitrate fails it too — the server's only escape
  hatch there is a `LiveStreamId`, which a download never has. That is why the rule requires the per-stream bitrate to be
  present instead of deriving video bytes from the source's total size: the server would not have copied the stream, and
  claiming an exact remux it never granted is worse than the estimate it replaces.
- **Deliberate consequences:** a row the enqueue step marks exact is never handed a projector — an arithmetic answer
  outranks a measured one, and re-measuring would flip a plain figure to a hedged one for nothing. The scanner is wired
  only when `appendFrom == 0`, since a resumed body starts mid-container; a transcode always lands there anyway, because
  the server ignores `Range` and answers `200`. The ratchet means an interrupted transcode (which restarts from zero)
  holds its bar rather than visibly retreating — a stalled bar beats a reversing one, and the byte figure beside it stays
  honest. `DownloadProgress`, the four-column projection behind the app-wide `DownloadBadge`, deliberately does **not**
  carry `projectedBytes`: badges keep dividing by the ceiling, because there is no per-item ratchet on that path and a
  retreating badge would be the very failure this entry adds a ratchet to prevent.
- **Tests:** no test weakened. `DownloadRowsTest`'s two `isSizeCapped` cases became `sizeCertainty` cases making the same
  claims — an original download's size is not a ceiling, a LOW download's is — plus the two states that boolean could not
  express (remux-exact, projection-approximate) and five `displayTotalBytes` clamp cases; the class went 5 → 13. New:
  `MkvClusterScannerTest` (21, all against synthetic EBML bytes — split ids and timestamp elements, every chunk boundary,
  one-byte feeds, the id occurring inside payload data, invalid size varints, a wrong first child, implausible sizes,
  non-monotonic and out-of-range timestamps, `TimestampScale` handling), `TranscodeSizeProjectorTest` (10),
  `DownloadEnqueuerSizeTest` (20 — split out of `DownloadEnqueuerTest` to keep it under detekt's `LargeClass` limit),
  `DownloadProgressRatchetTest` (10), `SchemaMigrationTest` (6, diffing the exported schema JSONs since the project has
  no androidTest source set). `DownloadQueueTest` +7, `DownloadRepositoryImplTest` +3, `DownloadsViewModelTest` +2. The
  `downloader.download` stubs and the `updateProgress` verification changed argument count only.

<!-- END -->

<!-- BEGIN sibling size seeding happens three times, not once -->

## 2026-07-29 — sibling size seeding happens three times, not once
- **Scope:** `data/downloads/.../SiblingSeeder.kt` (new), `DownloadEnqueuer.kt`, `engine/DownloadQueue.kt`,
  `core/database/.../dao/DownloadDao.kt`, `docs/features/download-quality.md`
- **Plan said:** docs/PLAN.md leaves download size reporting to the pipeline's own design; the shipped feature
  (commit b7b4e42, "live size projection for transcoded downloads") computed the sibling seed at **enqueue time
  only**, and `DownloadEnqueuer` documented that a season enqueued in one go is seeded "from whatever finished
  before the tap".
- **Done instead:** the seed is asked for at three moments, and the median arithmetic moved out of
  `DownloadEnqueuer`'s private methods into a reusable `SiblingSeeder`: (1) at enqueue, as before; (2) when
  `DownloadQueue` picks a row up with no projection; (3) when an item reaches DOWNLOADED, over every
  `QUEUED`/`PAUSED` row of the same series and quality that still has no projection and no exact size. Two new
  DAO statements carry it — `unseededSiblings` and `setProjectedBytesIfAbsent`, whose `projectedBytes IS NULL`
  clause means a seed can never overwrite a live `TranscodeSizeProjector` measurement or an earlier seed.
  `bytesTotal` is never written by any of this. No schema change (v6 stands). A row already mid-transfer when a
  sibling lands keeps its in-memory figure: it was seeded at pick-up, and its own scanner is about to produce
  something better.
- **Reason:** user report — "sibling seeding doesn't seem to work with currently running download".
  Enqueue-time-only seeding cannot serve the case the feature exists for: a season queued in one tap has no
  finished sibling at the instant its rows are written, so every episode after the first kept the "up to X"
  ceiling wording for the whole season however many siblings landed. The enqueue-time data path was verified
  sound (series name is persisted for expanded episodes, the Room quality converter round-trips by name against
  a TEXT column, episode runtimes are cached, and a bitrate-less source still gets a cap-derived ceiling) — the
  gap was purely one of *when* the question is asked.
- **Tests:** `SiblingSeederTest` (18, new) and `SeasonSeedingScenarioTest` (5, new — the whole scenario over a
  map standing in for Room: enqueue a season, finish episode one, assert the rest acquire a seed within their
  own ceilings, with other series, other qualities, already-projected rows and finished/failed rows all
  untouched); `DownloadQueueTest` 35 → 41 for the two new triggers, including a re-seed failure not failing the
  download that triggered it. Every existing test unchanged and green; full gate green.

<!-- END -->

<!-- BEGIN a transcoded download's seek index is written by the client -->

## 2026-07-29 — a transcoded download's seek index is written by the client, into the muxer's own reserved space
- **Scope:** `:data:downloads` (`engine/MatroskaSeekIndexRepair`, `offline/DownloadedMediaProvider`,
  `model/DownloadItem`), `:feature:downloads` (`DownloadRows`)
- **Plan said:** docs/PLAN.md's download pipeline copies "the original file untouched" and the player opens what is
  on disk; nothing anywhere contemplates the client *modifying* a downloaded file, and transcoded downloads are
  outside the plan to begin with (see the 2026-07-29 entry that shipped them).
- **Done instead:** Two things. (1) A downloaded transcode's header is patched in place, once, before its first
  local playback: a 26-byte `SeekHead` naming the file's own `Cues`, and an 11-byte `Duration`, written into the
  Void elements ffmpeg reserved for exactly those and never came back to fill. (2) A transcoded queue row no longer
  offers *Pause*.
- **Reason:** Reported as "streaming of transcoded downloads doesn't allow selecting the reading position". Reading
  a real `(low).mkv` off the tablet showed why: Jellyfin's ffmpeg writes its output to a transcoding temp file and
  patches the header at the end, but by then those header bytes have already been streamed to the device — so the
  download keeps a 152-byte reserved Void where the `SeekHead` belongs, no `Duration`, and a complete 698-point
  `Cues` element at the end of the file that nothing points at. Media3's `MatroskaExtractor` finds `Cues` only
  through a `SeekHead`, publishes `SeekMap.Unseekable` without one, and `ProgressiveMediaPeriod.seekToUs` turns
  every seek into a seek to zero. The index is already in the file; only the 26 bytes naming it are missing, and
  writing them is strictly cheaper and strictly more accurate than the alternative considered — recording our own
  index during the download (schema v7, a bespoke `SeekMap`, a custom `Extractor`, and no help at all for the
  downloads already on the device). Every byte written lands inside a Void, so nothing that means anything is
  overwritten and the file's length never changes; the patched regions are read back and the header re-walked
  afterwards, and a disagreement restores the original bytes. It runs from `DownloadedMediaProvider` rather than
  the download pipeline because that is the only path that also reaches downloads made before the fix — the ones
  the fault was reported against. Pause goes for the matching reason: `/Videos/{id}/stream.mkv?static=false`
  ignores `Range`, so a paused transcode restarts from zero; a button that silently discards several hundred
  megabytes is not a pause, and *Cancel* already says what it does.
- **Tests:** `MatroskaSeekIndexRepairTest` (17, incl. the real ffmpeg header at
  `src/test/resources/ffmpeg-transcode-header.bin`), `DownloadedMediaProviderTest` +2, `DownloadRowsTest` +2.
  Verified end to end on a real 220 MB `(low)` episode: 33 bytes changed, all inside the reserved Voids, length
  unchanged, `ffprobe` duration `N/A` → `1380.000000`, and ffmpeg seeks and decodes at 600 s. Full gate green.

<!-- END -->

<!-- BEGIN the offline Latest shelf groups episodes into their series -->

## 2026-07-29 — the offline Latest shelf groups episodes into their series
- **Scope:** `:core:database` (`ItemDao.latestDownloaded` → `latestDownloadedKeys`, new `LatestDownloadKey`
  projection), `:data` (`OfflineJellyfinRepository.getLatestMedia`, `ItemEntityMapper.toSeriesCardOrNull`),
  `docs/features/offline-read.md`, `docs/features/home.md`
- **Plan said:** docs/PLAN.md defines the offline *Latest* row as "recent downloads" and says nothing about
  grouping; `OfflineJellyfinRepository` listed the downloaded rows raw, newest first.
- **Done instead:** downloaded episodes collapse into their series before the row limit applies, the way the
  server's `getLatestMedia` does online (`GroupItems`). A two-column projection reads every downloaded row of the
  library's kinds newest-first with the id of the card it belongs to; the first row of each group wins; the card
  is the series' own cached row, and — when the pipeline's best-effort parent fetch had failed — a card
  synthesised from the episode's `seriesId`/`seriesName`/`seriesPrimaryImageTag`. Movies group onto themselves
  and are unchanged.
- **Reason:** user report — "latest series in offline mode is showing individual episodes instead of the season
  itself". A downloaded season filled the whole shelf with its own episodes where the online row showed one
  poster, so going offline visibly reshaped the screen the plan wants to be seamless. The synthesised card is the
  one thing that goes beyond the plan's "the same mapper produces both": it is a `JellyfinItem` no cached row
  backs. It exists only for the degraded case, it is built from the episode's blob (not from the query columns),
  and the alternative — falling back to bare episodes for that show — is the very bug being fixed.
- **Tests:** `OfflineJellyfinRepositoryTest` 27 → 34, `ItemEntityMapperTest` 12 → 17. No test weakened; full gate
  green.

<!-- END -->

<!-- BEGIN library grid minimum cell width raised to Dimens.PosterWidth -->

## 2026-07-29 — library grid minimum cell width raised to Dimens.PosterWidth (120dp)
- **Scope:** `feature/library/.../LibraryGridScreen.kt`
- **Plan said:** docs/PLAN.md, "Screens" → LibraryGrid: `LazyVerticalGrid(Adaptive(110.dp))`.
- **Done instead:** `Adaptive(Dimens.PosterWidth)` (120dp), the same token Home's poster row uses.
- **Reason:** user report — library tab items rendered smaller than Home's. On the test tablet in landscape,
  `Adaptive(110.dp)` settles at 9 columns of ~112dp, narrower than Home's 120dp poster cards — a visible size
  inconsistency between the two screens for the same poster shape (portrait was already fine at 5 × ~126dp).
  Anchoring the floor to `Dimens.PosterWidth` guarantees cell width ≥ Home's card width in any orientation
  (`Adaptive` always grows cells to ≥ minSize), while leaving portrait and other grids untouched. Artwork request
  sizing unaffected: the new landscape cell (~127.7dp) stays under the fixed 128dp Coil bucket.
- **Tests:** view-layer sizing with no Compose-UI harness in the repo — code-only change; full gate green.

<!-- END -->

<!-- BEGIN Libraries tab (category tiles) minimum cell width raised to Dimens.ThumbWidth -->

## 2026-07-29 — Libraries tab category tiles minimum cell width raised to Dimens.ThumbWidth (210dp)
- **Scope:** `feature/library/.../libraries/LibrariesScreen.kt`
- **Plan said:** docs/PLAN.md, "Screens" has no entry for this screen at all — only `LibraryGrid` (the paged
  item grid *inside* a library) specifies a grid, and that one was already fixed above. The Libraries tab
  (the "Films"/"Séries" category picker, `LibrariesScreen.kt`'s own `MIN_CELL_WIDTH = 160.dp`) was a
  screen-local constant with no plan basis either way.
- **Done instead:** `Adaptive(Dimens.ThumbWidth)` (210dp), the same token Home's *My Media* row uses for the
  same 16:9 library-tile shape (`LibraryCard`'s default `width` parameter).
- **Reason:** round 2 of the same user report ("library tab items are smaller than Home") — round 1 (the
  entry above) fixed the poster grid *inside* a library, but the user meant the Libraries tab itself, whose
  category tiles are a different screen with their own `MIN_CELL_WIDTH`. On the test tablet, `Adaptive(160.dp)`
  settles at 4 portrait columns of ~161dp and 6 landscape columns of ~174dp — both below Home's fixed 210dp
  card (portrait was sitting barely off the 160dp floor). Anchoring the floor to `Dimens.ThumbWidth` gives 3
  portrait columns of ~218dp and 5 landscape columns of ~212dp — both now at or above Home's card width
  (`Adaptive` always grows cells to ≥ minSize), reading as the same product in both orientations. Artwork
  request sizing unaffected: the widest new cell (~218dp) stays under `ArtworkRequestWidths.THUMB_DP`'s 224dp
  bucket, which was already sized with this headroom in mind.
- **Tests:** view-layer sizing with no Compose-UI harness in the repo — code-only change; full gate green.

<!-- END -->

<!-- BEGIN the Downloaded tab gathers films under a shared Movies heading -->

## 2026-07-29 — the Downloaded tab gathers films under a shared Movies heading, after every series group
- **Scope:** `:feature:downloads` (`DownloadsUiState.DownloadGroup`/`toGroups`, `DownloadsScreen.GroupHeader`/
  `DownloadedTab`, `strings.xml`), `docs/features/downloads.md`
- **Plan said:** docs/PLAN.md line 76 — "Downloads | Room-only: *Downloaded* tab (**grouped**, sizes, delete) …".
  The 2026-07-29 entry above it ("only series get a heading in the *Downloaded* tab") additionally states
  "Series and films are ordered together alphabetically rather than in two blocks."
- **Done instead:** that ordering changes. Once at least one series group exists on the tab, every film is now
  gathered under one shared "Movies" heading (`DownloadGroup.isMoviesSection`, title left blank and resolved to
  a string resource in Compose — the same reasoning `DownloadsMessage` uses to keep the ViewModel free of
  resources), placed after every series group, which are themselves still ordered alphabetically among
  themselves, and the films inside the Movies group alphabetically among themselves. When no series exists,
  films are unchanged: their own headerless rows, ordered alphabetically. `DownloadGroup.isSeries` keeps its
  narrower meaning (this group's title is a series name); a new `isMoviesSection` flag drives the shared header
  instead of overloading it.
- **Reason:** user report — on the *Downloaded* tab, a film immediately following a series' last episode, at the
  same indentation and with nothing marking where the series group ended, read as though it belonged to that
  series. The alphabetical-interleave ordering from the prior entry is exactly what let a film land in that
  position. A per-movie heading was deliberately removed earlier (docs/POLISH.md, "Downloads page duplicate
  movie header") because it repeated the film's own row title — that heading is not reinstated; one shared
  heading over the whole films block does not have that problem, and marks the boundary the bug needed marked
  without adding a header per film.
- **Tests:** `DownloadsViewModelTest` grouping tests updated/added (series-only groups gain an explicit
  `none { it.isMoviesSection }` assertion; a new test pins the mixed case — series groups first alphabetically,
  then one Movies group holding every film alphabetically, after every series group). No assertion weakened —
  the changed tests assert the new, intentionally different ordering; full gate green.

<!-- END -->

<!-- BEGIN the queue tab gains Pause all / Resume all / Cancel all -->

## 2026-07-29 — the queue tab gains Pause all / Resume all / Cancel all

- **Scope:** `:feature:downloads` (`DownloadsUiState`, `DownloadsViewModel`, `DownloadsScreen`, `DownloadRows`,
  `strings.xml`, `DownloadsViewModelTest`, `DownloadRowsTest`), `docs/features/downloads.md`
- **Plan said:** docs/PLAN.md line 76 — "Downloads | Room-only: … *Queue* tab (progress %, speed,
  pause/resume/cancel, reorder)". Every action the plan names is **per row**; nothing queue-wide is specified.
  The 2026-07-29 entry "Cancel on a season keeps the episodes that already finished" additionally states
  "`:feature:downloads`' `DownloadsMessage` stays an enum — it has no count-carrying message."
- **Done instead:** the queue tab draws a bulk action bar above the list (only while the queue is non-empty)
  with three actions, each composed from the existing per-item repository calls — no new `DownloadRepository`
  method, and therefore no second delete cascade to keep correct:
  - **Pause all** pauses every row the *row's own* Pause button would offer, i.e. `QUEUED`/`DOWNLOADING` and
    `isPausable`. Transcodes are skipped, not paused: the server ignores `Range` on a file it is still
    producing, so pausing one discards the transfer (DECISIONS.md 2026-07-29, the pause/seek-index entries).
    The button is **disabled** when the queue holds nothing pausable, and when it did skip transcodes a
    snackbar reports both numbers ("Paused 2 — 1 transcode keeps downloading").
  - **Resume all** re-queues every `PAUSED` or `ERROR` row, transcoded or not (a transcode's resume is
    legitimate, it just costs the transfer again — the same rule the per-row button follows). Disabled with
    no such row; silent on success, since the rows visibly change to *Waiting*.
  - **Cancel all** deletes every row on the tab behind a **confirmation dialog** naming the count. Finished
    downloads are untouched by construction rather than by a filter: the queue list is `toQueue()`, which
    excludes `DOWNLOADED` — the season-cancel rule applied to the whole queue.
  The per-row buttons now branch on the same two predicates the bulk actions use (`DownloadItem.isPauseTarget`
  / `isResumeTarget`, in `DownloadsUiState.kt`), so row and bar cannot drift apart. `DownloadsMessage` becomes
  a **sealed interface** — reversing the note quoted above — because `PausedKeepingTranscodes` carries two
  counts for a plural (the same move `:feature:detail`'s `UserMessage` made, for the same reason).
  `showCancelAllConfirmation` lives in `DownloadsUiState`, unlike the *Downloaded* tab's `remember`ed
  `pendingDelete`: the question is about the ViewModel's whole queue and has to survive rotation and the
  recompositions a live queue causes twice a second (precedent: `ItemDetailUiState.showDeleteConfirmation`).
- **Reason:** user request — emptying or pausing a queue of twenty episodes meant twenty round trips through
  per-row icon buttons. The plan predates container downloads, which is what makes a long queue ordinary: one
  tap on a season enqueues every episode of it, so the screen needs one tap that undoes that. The bulk actions
  are additive to the plan's per-row list rather than a replacement — every row action is unchanged — but the
  transcode-skipping semantics, the confirmation asymmetry against the per-row *Cancel*, and the reversal of
  the `DownloadsMessage`-stays-an-enum note are each worth recording.
- **Tests:** `DownloadsViewModelTest` +12 (pause-all pauses only pausable rows and never a transcode, paused
  or failed row; the counted transcode message; silence when nothing was skipped; a failed pause outranking
  that message; resume-all covering `PAUSED`/`ERROR` including transcoded rows and nothing else; the
  disabled-with-no-targets cases doing nothing at all; cancel-all asking first, dismissing cleanly, deleting
  every queue row while never touching either `DOWNLOADED` row, and reporting a failed delete; an empty queue
  offering no bulk action and refusing to open the dialog). `DownloadRowsTest` +4 pinning the shared
  pause/resume predicates. No existing test changed or weakened; full gate green.

<!-- END -->

<!-- BEGIN batch selection on the library grid and the episode list -->

## 2026-07-29 — batch selection on the library grid and the episode list

- **Scope:** `:core:common` (new `selection/ItemSelection.kt`; `DownloadState.isDownloadable`),
  `:core:ui` (new `SelectionAppBar`, `BatchOutcomeText`, first `res/values/strings.xml`;
  `MediaCardArtwork` / `PosterCard` / `ThumbCard` gain `selected` + `onLongClick`),
  `:feature:library` (`LibraryViewModel`, `LibraryUiState`, `LibraryGridScreen`, build file),
  `:feature:detail` (`ItemDetailViewModel`, `ItemDetailUiState`, `ItemDetailScreen`, `EpisodeRow`,
  build file), tests in all four, `docs/features/batch-selection.md`, `docs/ARCHITECTURE.md`.
  `:feature:downloads`, `:feature:home` and `:feature:search` are untouched.
- **Plan said:** nothing. docs/PLAN.md line 73 describes LibraryGrid as a paged, sorted, filtered
  grid and line 74 gives ItemDetail "Play/Resume, Download, Mark played, Favorite" — **every action
  in the plan is per item**, on the item's own page. There is no selection mode anywhere in the
  plan, and no bulk action outside the Downloads queue (added 2026-07-29, itself a divergence).
- **Done instead:** long-press enters a selection mode on **two** surfaces — the library grid and the
  season page's episode list — with *Mark watched*, *Mark unwatched* and *Download* over the whole
  set. Every action is composed from the **existing single-item call** (`UserDataRepository.setPlayed`,
  `DownloadRepository.enqueue`); no new repository method, no new server call, no new download
  semantics. The decisions worth recording:
  - **A shared model above the features.** `ItemSelection` (id-keyed, immutable), `SelectionIntent` /
    `SelectionAction` and `runBatch` live in `:core:common`; `SelectionAppBar` and the summary copy
    live in `:core:ui`, which gains its **first `res/` directory** for the purpose. Two features
    cannot depend on each other, so the alternative was two selection modes with two wordings.
  - **Selection mode is derived from emptiness** (`isActive == ids.isNotEmpty()`), not tracked as a
    second flag: the bar can never read "0 selected", and deselecting the last item exits.
  - **One intent entry point per surface** (`fun onSelection(intent: SelectionIntent)`) rather than a
    method per button. Both screens then hand the shared bar the identical lambda — and
    `ItemDetailViewModel` is at detekt's `TooManyFunctions` ceiling, which a method per button would
    have blown through. Two small consequences: its one-line `deleteDownloads()` wrapper was inlined
    into `confirmDeleteDownload()` (unchanged behaviour, KDoc moved with it), and the batch dispatch
    is a private **top-level** function in the same file rather than a member.
  - **No *Select all* on the library grid; yes on the episode list.** On a Paging 3 grid "all" means
    either "the pages loaded so far" — a different set after every scroll, with nothing on screen
    saying so — or "everything matching the query", which needs a page-by-page walk of the library
    for a button. An episode list is fetched whole, so "all" is a set the user can see and count.
    The grid's `SelectionIntent.SelectAll` is an explicit no-op, pinned by a test.
  - **The selection is dropped when the grid's query changes** (sort applied, filters applied or
    cleared) and **kept, intersected, when the season page reloads.** A query change is a user
    action that replaces the content; the season page's reload is a background connectivity edge, and
    losing a selection to one would read as the app throwing work away. `ItemSelection.retaining`
    drops only ids the server no longer returns.
  - **The contextual bar replaces each screen's bar.** The grid's own `TopAppBar` is swapped out
    wholesale — which also removes Sort and Filter for the duration, exactly right since those
    re-query the grid. The detail screen has no top bar, so the overlaid Back + Home pair *is* its
    bar and the contextual bar takes that place; Home is deliberately absent while selecting.
    `BackHandler` is enabled **only** while the mode is on, so Back keeps popping the destination
    otherwise.
  - **Download skips what is already spoken for, and says so.** `DownloadEnqueuer` is idempotent only
    on the *container* path (`isRetryable` runs when a season/series is expanded); a **single** movie
    or episode handed to it is re-fetched and written back as `QUEUED`, which on a finished download
    would reset the row and transfer the file again. The batch therefore filters on the new
    `DownloadState.isDownloadable` (`NotDownloaded` or `Failed`) before calling — not a duplicated
    guard, a guard that did not exist for singles — and reports the skipped count in the snackbar. A
    series in the grid has no row of its own, so it always reaches the enqueuer and its own
    per-episode skipping (DECISIONS.md, 2026-07-29). `Failed` is deliberately *not* skipped:
    re-enqueueing is how a failure is retried.
  - **The library grid now collects `UserDataEventBus`** and patches its loaded pages downstream of
    `cachedIn`, which it did not before. Without it a batch *Mark watched* would show no ticks until
    the next page fetch. This is the plan's own Swiftfin pattern ("every list ViewModel patches
    in-memory items instantly", docs/PLAN.md → Data layer) finally applied to the grid; it costs zero
    requests.
  - **The watched tick is hidden on a card while selection mode is on.** It occupies the same corner
    as the selection indicator and is the same glyph; two checks on one card is a puzzle. It returns
    when the mode ends.
  - **Selection is scoped to the episode list on the detail page** — not the seasons row, *Next up*
    or *More like this*, which are navigation surfaces leading elsewhere rather than lists of peers.
  - **Home shelves and search results are explicitly out of v1.** Home's rows are membership-driven
    (marking things watched rearranges them under the finger) and search re-queries on every
    keystroke, which is the grid's query-change problem made continuous. Both can join later by
    exposing the same two members.
  - **Remove download is not offered.** It is destructive, needs its own confirmation, the Downloads
    screen already has a confirmed per-row delete and *Cancel all*, and a fourth icon costs more on a
    phone bar than it earns.
  - Batch execution is **sequential**, `map`-then-count so a failure never short-circuits the rest —
    the shape `DownloadsViewModel.pauseAll` established. Concurrency would buy no wall-clock time
    (local writes; a queue drained one item at a time) while making failure counts depend on
    scheduling order. Selection mode ends **before** the work starts; one snackbar reports
    done / failed / skipped.
  - **Performance:** the selection is a separate `StateFlow` (not a `LibraryUiState` field, which
    would subscribe every visible cell to the sort key and filters), passed down as a `State` and
    read per cell inside `remember(selection, id) { derivedStateOf { … } }`, so one toggle
    invalidates one cell. Cards take a plain `Boolean?`, never the set. A card with no `onLongClick`
    keeps its existing plain `clickable`, so the app's other cards get no `combinedClickable`. The
    recent grid work (contentType, no per-cell subcomposition) is untouched.
- **Reason:** user request — "add batch selection to media lists, so that we can batch mark them
  viewed, request download etc". The plan predates both container downloads and the download queue's
  bulk actions; per-item actions on a 500-title library mean one navigation per item. The additive
  shape (every single-item path unchanged, every batch composed from it) is what keeps this from
  being a second code path to keep correct.
- **Tests:** `ItemSelectionTest` (`:core:common`, new, 10) — toggle in/out of mode, insertion order,
  `selecting`, `retaining` including identity when nothing changed, and `runBatch` attempting every
  target after a failure. `ItemDetailSelectionTest` (`:feature:detail`, new, 13) — enter/exit,
  *Select all* over the loaded episodes, clear writing nothing, a refresh keeping the selection minus
  dropped episodes, one `setPlayed` per episode in both directions, mixed-failure counts, download
  skipping downloaded/queued rows and retrying failed ones, a failed enqueue reported, mode ending as
  the batch starts, and an empty selection doing nothing. `LibraryViewModelTest` +14 — the same, plus
  *Select all* ignored on the paged grid, the selection surviving pages and badge changes, cleared on
  sort and on applied filters but **not** on opening the sheet, the one-shot snackbar, and a
  user-data change patching the loaded pages with no re-query. `ItemDetailViewModelTest` lost its
  batch-selection section to the new file (detekt `LargeClass`) — **no assertion was changed,
  removed or weakened**; the tests moved verbatim into `ItemDetailSelectionTest` and every
  pre-existing test in the file is untouched. Full gate green
  (`ktlintCheck detekt testDebugUnitTest assembleDebug`).

<!-- END -->

<!-- BEGIN a pointless transcode is downloaded as the original -->

## 2026-07-30 — a transcode that would not save space is downloaded as the **original** instead

- **Scope:** `:data:downloads` (`DownloadEnqueuer.planQuality`, `ORIGINAL_THRESHOLD`, the new
  `PlannedQuality` holder), `DownloadEnqueuerSizeTest`, `DownloadEnqueuerTest` and
  `SeasonSeedingScenarioTest` fixtures, `docs/features/download-quality.md`. No downstream module
  changes: the planner, the queue and the UI all read the row's `quality` column and were already
  correct for every value of it.
- **Plan said:** docs/PLAN.md line 7 — "**Not v1:** … transcoded downloads" — so the plan says
  nothing about this at all. What it refines is this log's own *"transcoded downloads ship after all,
  as a download quality setting"* (2026-07-29) and the estimate formula settled in *"the transcode
  size estimate uses the source bitrate when it is under the cap"* (2026-07-29): the quality the user
  picked was, until now, stamped on every row unconditionally.
- **Done instead:** at enqueue time, per row, the transcoded size estimate is compared with the
  source file's own size, and when `estimate >= 0.9 × mediaSources[0].size` the row is written with
  `quality = ORIGINAL`. Both figures come from the *same* `sizeEstimate` the row would have been
  stamped with — the transcoded one including the `remuxBytes` stream-copy path, the original one
  being `mediaSources[0].size` — so the comparison is against what would actually be downloaded.
  Either figure being unknown (no reported source size, or no runtime to estimate from) leaves the
  user's preference alone. The swap happens before `toDownloadRow`, so `quality`, `bytesTotal`,
  `sizeIsExact`, the projector/seed gates and the file plan are consistent by construction, and it is
  taken **per row** because `write` is handed a whole season at once and its episodes need not agree.
- **Reason:** a quality step is a ceiling, not a target. A `HIGH` download of a 1080p H.264 source
  already under 20 Mbps is a stream copy that lands within a percent of the file the server already
  has: the user pays a re-encode, the server's CPU for the whole transfer, the loss of byte-level
  resume and of an exact size — and saves nothing. The threshold is `0.9` rather than `1.0` because a
  saving under about a tenth is not a trade either — invisible on a storage bar, next to costs that
  are fixed and certain — and because the estimate being an upper bound means a transcode judged just
  under the line usually saves rather more than the arithmetic promised.
- **Deliberate consequence:** since a real re-encode is estimated at `runtime × min(cap, source
  bitrate)`, *any* source whose own bitrate already sits under the chosen step's cap now downloads as
  the original. That is the rule working as intended — "the source is already at or below the quality
  you asked for" is exactly when a transcode has nothing to do — but it does mean the
  `min(cap, source)` branch of the estimate is, for a row whose size is known, mostly a step on the
  way to this decision rather than a figure that ends up on a row.
- **Tests:** `DownloadEnqueuerSizeTest` 20 → 27, all seven new: the downgrade itself (row `ORIGINAL`,
  exact size, no projection), the 0.89 boundary keeping the transcode, a stream copy that weighs what
  the original does carrying the *original's* size rather than the remux figure the comparison used,
  an unknown source size and an item with no runtime each keeping the preference, an `ORIGINAL`
  preference never reconsidered, and a season where one episode falls back while another keeps the
  transcode. **No assertion was weakened or removed.** Five existing fixtures did have to change, and
  all five were internally contradictory in a way the new rule made load-bearing — they described a
  file size that did not match the bitrate they declared for the same source
  (`movie(sourceBitRate = 6_500_000, sizeBytes = 2_100_000_000, runTimeTicks = 1h)` is a 6.5 Mbps
  hour weighing 4.7 Mbps). Each now states a size consistent with its own bitrate and runtime; one
  (*"a transcoded download of a source under the cap is sized from the source bitrate"*) reports no
  size at all, which is the case that leaves the preference alone; and the assertions on top of them
  are unchanged bar one — *"a source whose video codec is not h264 is not a stream copy"* now expects
  the cap-bound ceiling, because its source had to move above the cap for the transcode to be worth
  making at all. `SeasonSeedingScenarioTest`'s and `DownloadEnqueuerSizeTest`'s episode fixtures
  gained the file size their 30–40 Mbps sources imply, which is what keeps those rows transcoded.
  Full gate green (`ktlintCheck detekt testDebugUnitTest assembleDebug`).

<!-- END -->

## 2026-07-30 — offline track picker tells the truth about transcoded downloads; a local track change is refused, not reopened

- **Scope:** `:data:downloads` (`DownloadedMedia.quality`/`isTranscoded`, `DownloadedMediaProvider`),
  `:player` (`LocalPlaybackResolver`, `PlayerViewModel.selectAudioTrack`/`selectSubtitleTrack` +
  `refuseLocalTrackChange`, `PlayerMessage.TrackUnavailableOffline`, `PlayerScreen`, strings). Tests:
  `TrackSelectionControllerTest` (new, 6), `LocalPlaybackResolverTest` 14 → 20,
  `PlayerViewModelTest` 35 → 37 net, `DownloadedMediaProviderTest` 15 → 17.
- **Plan said:** offline playback builds its pickers from the cached `BaseItemDto` streams so online
  and offline produce identical track lists; when local track selection fails, the ViewModel
  re-resolves with the requested index (the online fallback for tracks the current stream lacks).
- **Done instead:** for a *transcoded* download the resolver now offers only what the file on disk
  holds — one audio track (the source's default, which the server baked in because the download URL
  names no `audioStreamIndex`) and no embedded subtitles; sidecars are unaffected. And a failed
  track selection on any `LocalPlaybackMediaSource` is refused with a message instead of reopening:
  a `file://` re-resolve returns the same file with the same tracks, so the reopen was a visible
  restart that changed nothing (the user-reported bug, repro'd on the device — the MEDIUM Élémentaire
  row's MKV holds exactly one AAC track and zero subtitle tracks, verified by parsing its Matroska
  `Tracks` element, while the cached blob describes 3×AC3 + 5 subtitle streams).
- **Test changed, not weakened:** `PlayerViewModelTest#a track the local file cannot satisfy goes
  back to the resolver` asserted precisely the reopen loop this fix removes. Inverted to
  `#an audio track the local file cannot satisfy is refused instead of reloading it` (+ a subtitle
  twin); its other assertion — the re-request must not invent a bitrate cap — is preserved verbatim
  in the new `#a streamed item still re-requests a track the current stream cannot satisfy`, which
  pins that the online path still reopens.
- **Known imprecisions, accepted:** (1) the transcoded picker entry keeps the source stream's
  `displayTitle` ("FR VFF : AC3 5.1 …") though the bytes are stereo AAC — right language, wrong
  codec name; recording the baked shape needs a schema change, deferred with the enqueue-side
  sketch. (2) The stale-selection clamp (`selectedAudioIndex`/`selectedSubtitleIndex` dropped when
  absent from the offered list) applies at every quality, not only transcoded; it can only fire when
  the requested index is not offered, so no valid ORIGINAL path changes. (3) External-sidecar id
  matching (`external:<n>`) was verified NOT broken — Media3 1.9.0 copies the id onto the synthesized
  `Format` in both subtitle branches (checked in bytecode) and the new controller test pins it — so
  no change was made there.
- **Deferred (needs schema/design sign-off):** pinning `audioStreamIndex` at enqueue, extracting
  embedded text subtitles as sidecars, recording the baked codec/channels, or probing the container's
  own `Tracks` element during the existing MKV header pass. Sketch recorded in STATUS.md.

<!-- END -->

## 2026-07-30 — transient download failures retry instead of cascading the queue into ERROR (STAB-01), with two queue tests re-pointed

- **Scope:** `:data:downloads` (`DownloadFailureClassifier` new, `DownloadQueue` fail/retry path +
  process-wide drain lease, `OrphanSweeper` new, awaited `DownloadScheduler.stop()`, batched
  repository bulk actions), `:core:database` (schema v6 → v7: `downloads.attemptCount`, additive
  AutoMigration; 6 new DAO statements). Suite 1236 → 1275 in the agent's tree.
- **Plan said:** the failure policy was "media file failing marks the item ERROR and moves on";
  two `DownloadQueueTest` cases pinned exactly that. The audit (STAB-01, High, verified) found a
  transient server blip therefore ERRORs an entire queue under copy that promises a retry nothing
  performs.
- **Done instead:** failures are classified against the same `AppError` taxonomy the user-facing
  copy reads. Transient (transport, 408/429/5xx) leaves the row QUEUED with `attemptCount` raised
  and stops the drain (worker → `Result.retry()` on WorkManager's existing exponential backoff);
  ERROR only past `MAX_ATTEMPTS = 5` (~7½ min of blip tolerance) or on permanent failures
  (401/403/404/other 4xx, missing metadata, not-downloadable, unknown). Resume/enqueue reset the
  budget.
- **Tests changed, not weakened:** (1) `a failing media file marks the item ERROR` now starts the
  fixture at `attemptCount = MAX_ATTEMPTS - 1`, pinning the exhaustion case with all assertions
  intact; (2) `a non-403 error on the media file is not retried` → renamed
  `…is not retried on the video stream`, expected drain outcome INCOMPLETE → RETRY (a 500 is now
  transient); its load-bearing assertion — the fallback `videoStreamUrl` is never used — is
  unchanged. Both encoded the pre-fix behaviour the finding is about.
- **Shape divergence from the audit, accepted:** STAB-09's drain lease is a process-wide `Mutex`
  in the `@Singleton DownloadQueue`, not the suggested `claimedAt`/workerId column — one app
  process means a column can record a claimant but never its liveness, and a time-based lease
  either steals from a stalled-but-live transfer or delays crash-resume by the window. Removing
  the mutex fails the two-drains-never-overlap test.
- **Known gap, scheduled:** `DownloadsViewModel` still loops per-row instead of calling the new
  batched `pauseAll`/`resumeAll`/`deleteAll`, and `DownloadErrorCopy.UNKNOWN` still says "will
  retry" although unknown is classified permanent — both go to a follow-up wiring change (the
  copy fix touches one existing assertion and is logged when it lands).

<!-- END -->

## 2026-07-30 — M10 release-build shape: R8 on, new :baselineprofile module, signing fallback, backup rules beyond SEC-04

- **Scope:** `app/build.gradle.kts` (minify + shrinkResources + signing), `app/proguard-rules.pro`
  (new), root/settings gradle + version catalog, `.github/workflows/ci.yml` (authored, unexercised —
  no remote), new `:baselineprofile` module, `AndroidManifest` + `data_extraction_rules.xml` +
  `backup_rules.xml`.
- **Plan said:** M10 DoD names "R8 rules, baseline profile, CI, signing" without specifying shapes;
  the audit's SEC-04 names only `dataExtractionRules`.
- **Done instead / deviations accepted:**
  1. A 17th Gradle module `:baselineprofile` (`com.android.test`), not in the plan's module table —
     current AGP requires the separate test module; generation stays a device-only explicit task.
  2. `androidx.baselineprofile` pinned to **1.5.0-beta01** (pre-release): stable 1.4.1 rejects
     AGP 9.3.1 ("Module ':app' is not a supported android module"); beta01 is the lowest working.
  3. `:baselineprofile` uses **JUnit 4** — `benchmark-macro-junit4` has no JUnit 5 equivalent; the
     module also bypasses the build-logic convention plugins (none fit `com.android.test`).
  4. `isShrinkResources = true` beyond the plan's "R8 rules" wording — safe (no `getIdentifier()`
     anywhere); 382 removed resources audited, splash-screen chain verified kept.
  5. Signing fallback stamps `versionNameSuffix = "-debugsigned"` when no keystore properties are
     configured, so a debug-signed release artefact is visibly not distributable.
  6. `android:fullBackupContent` + `backup_rules.xml` added beyond SEC-04's wording — API 26–30
     symmetry, and it clears lint's DataExtractionRules warning.
  7. Root build declares `com.android.test`/`androidx.baselineprofile` with `apply false`.
- **Keep-rule philosophy recorded in `app/proguard-rules.pro`:** only verified gaps are ruled
  (Coil ServiceLoader fetcher, SLF4J 2.x provider, sdk-model top-level types, crash-trace
  attributes); everything else relies on shipped consumer rules, each verified by reading the AAR.
- **Sizes:** debug 35.6 MiB → minified release 10.3 MiB (dex −90%).

<!-- END -->

## 2026-07-30 — bulk queue actions batched in the ViewModel; UNKNOWN download copy stops promising a retry

- **Scope:** `feature/downloads` (`DownloadsViewModel` pauseAll/resumeAll/confirmCancelAll →
  single batched repository calls), `data/downloads` (`DownloadErrorCopy.UNKNOWN`).
- **Plan said / was:** per-row repository calls in a loop (STAB-09's user-visible half), and
  `UNKNOWN = "Something went wrong. The download will retry."` — pinned by one
  `DownloadErrorCopyTest` assertion.
- **Done instead:** one `pauseAll`/`resumeAll`/`deleteAll` call per bulk action (one scheduler
  touch); observable assertions unchanged, only mock targets adapted. UNKNOWN copy now reads
  "Something went wrong. Try the download again." because unknown failures are classified
  PERMANENT since STAB-01 — the old string promised a retry the queue never performs. The single
  pinned assertion was updated to the new string; nothing else weakened.

<!-- END -->

## 2026-07-30 — offline grid filters filter before paging (ARCH-01), progress-tick hot path closed, credential-store catch split

- **Scope:** `core/database` (`ItemDao.downloadedListKeys` replaces `pagingDownloaded`),
  `data` (`OfflineJellyfinRepository` filter-then-page), `data/downloads`
  (`DownloadRepositoryImpl` per-subscription metadata cache), `feature/downloads`
  (projection + `WhileSubscribed(5s)` state), `core/datastore`/`core/network`/`feature/auth`
  (SEC-03 `EncryptedPreferencesOpener`, involuntary-logout surfacing).
- **Plan said:** docs/PLAN.md line 73 — "Offline: `ItemDao.pagingDownloaded` behind same Pager".
- **Done instead:** `pagingDownloaded` is removed. The offline grid reads a dto-free ordered key
  projection (`downloadedListKeys`, with genres/year/rating/played/favorite via LEFT JOIN),
  filters in Kotlin, pages the filtered list, then loads only the surviving page's blobs — still
  behind the same Pager/ItemPagingSource. Reason: genre membership lives in a newline-joined
  column no SQL bound-list can intersect, and any LIMIT before filtering yields short pages that
  Paging reads as end-of-library. Facet semantics mirror the server (OR within, AND across);
  facets are scoped by parentId.
- **SEC-03 consequence:** a `GeneralSecurityException` opening the encrypted store deletes and
  recreates it AND tells the user (new `server_setup_session_lost` line); an `IOException`
  propagates and deletes nothing — the old code wiped the session on a busy disk against
  `SessionRepository`'s documented contract.
- **Accepted deviations:** (1) `feature/downloads` gains an `implementation(core.network)` edge
  solely for the `@DefaultDispatcher` qualifier — revisit by relocating dispatcher qualifiers to
  `core:common` if the edge bothers anyone; (2) existing tests adapted, not weakened: four
  OfflineJellyfinRepositoryTest grid tests re-pointed at the new DAO seam with assertions
  preserved, two DownloadsViewModelTest tests gained `advanceUntilIdle()` (stateIn makes local
  state land on the next dispatch), the test helper now subscribes on `backgroundScope`
  (WhileSubscribed: no subscriber ⇒ no state); (3) new public API
  `SecureCredentialStore.consumeLostSession()` / `SessionRepository.consumeInvoluntarySignOut()`.

<!-- END -->

## 2026-07-30 — offline multi-track phases 0–1: embedded text subtitles as sidecars, the baked audio track pinned and recorded (user-approved)

- **Scope:** `data/downloads` (`DownloadFilePlanner`, `DownloadUrlFactory`, `DownloadEnqueuer`,
  new `SubtitleSidecarTopUp` + `plan/DownloadAudioSelection`, `DownloadedMetadataRefresher`,
  offline provider), `core/database` (schema **v8**: `downloads.bakedAudioStreamIndex`, nullable,
  `@AutoMigration(7, 8)`), `player/resolve` (`LocalPlaybackResolver`, `toTrack` gains
  `sideLoaded`), feature docs. Spec: `docs/notes/offline-multitrack-design.md` (user approved
  phases 0+1 in-session; deviations recorded in the note's header and here).
- **Plan said:** the file plan fetches sidecars for *external* text subtitles only
  (`stream.isExternal`); a finished download is immutable; the transcode URL names no
  `audioStreamIndex`; the design note said "drop the isExternal filter" unconditionally,
  "selection needs no work", and migration "6→7".
- **Done instead:**
  1. A transcoded download fetches a server-extracted sidecar for **every** text subtitle with
     `supportsExternalStream` — embedded ones included; at ORIGINAL only genuinely external
     streams are fetched (the file already holds the embedded ones; a sidecar would duplicate
     bytes and give the picker two routes to one track, the `external:` id silently winning).
     Bitmap subtitles stay ORIGINAL-only.
  2. **"Downloaded" is no longer immutable:** `SubtitleSidecarTopUp` (behind the metadata
     refresher's once-per-online-stretch gate) fetches missing subtitle sidecars for
     `DOWNLOADED` rows — subtitle files only, absent-or-not-on-disk only, never the media file
     (a transcode ignores `Range`, so re-queueing would re-download the film). Repair-path
     question answered as *silent top-up*, no UI.
  3. The transcode request pins `audioStreamIndex` (item default → first audio → omitted) and
     records it in `bakedAudioStreamIndex`; nulled for ORIGINAL rows including
     fallback-downgraded ones. The offline picker labels the baked track from the row, falling
     back to the legacy default-then-first chain for pre-v8 rows.
  4. `PlaybackTrack.isExternal`'s meaning narrows to "reaches ExoPlayer side-loaded": a
     sidecar-backed *embedded* track is flagged side-loaded so selection routes through the
     `external:<index>` id instead of miscounting container groups ("selection needs no work"
     was wrong upstream of the controller).
  5. Migration is 7→8, not the note's 6→7 — the retry work landed `attemptCount` as v7 first.
- **Tests renamed, not weakened:** `embedded subtitle streams are skipped` →
  `an original download skips embedded subtitle streams` (the fixture's
  `supportsExternalStream` no longer falsely derives from `isExternal`, so the test now passes
  for the right reason); `…the one audio track the server baked in` → `…the one audio track the
  file holds` (now exercises the legacy-NULL path). Assertions preserved.
- **Follow-up owed:** once the queue fence lifts, `DownloadQueue.reconcile` should pass
  `download.bakedAudioStreamIndex` into `plan()` instead of re-deriving it — required the day a
  preferred-language preference exists; today both routes derive the same index from the same DTO.

<!-- END -->

## 2026-07-30 — connectivity-aware track picker for downloaded items (user-requested)

- **Scope:** `player/resolve` (`PlaybackResolveRequest.forceRemote`, honoured by
  `PlaybackSourceResolver` as the second exception to prefer-local),
  `LocalPlaybackResolver` (`allAudioTracks`/`allSubtitleTracks` on
  `LocalPlaybackMediaSource` only — putting unplayable tracks in the playable lists would
  mis-map the controller's positional matching), `PlayerViewModel` (connectivity collected
  live; pickers derive from (source, online); `refuseLocalTrackChange` only fires offline),
  new `PlayerMessage.StreamingForTrackChange`, feature docs.
- **Plan said / was:** a track change on a `LocalPlaybackMediaSource` is always refused
  (2026-07-30 entry above); pickers show only what the file holds.
- **Done instead:** online, the pickers show the source's full track list and a track the
  file cannot supply reopens with `forceRemote` at the current position (snackbar: "That
  track isn't in the download — streaming it from your server"); offline, the pickers show
  only what the file + sidecars can play, reacting live to connectivity; the refusal stays
  as the went-offline-mid-tap backstop. Selecting a track the file does hold while in such a
  stream returns to local playback.
- **Beyond the brief, accepted as correctness for newly-reachable states:** (1) the
  `forcedRemote` flag is sticky across quality changes and decoder fallbacks — otherwise a
  quality change would silently revert to the local file and lose the chosen track; (2) a
  failed forced-remote resolve falls back to reopening the local file instead of erroring
  (server-died-but-connectivity-says-online hole).
- **Tests adapted, not weakened:** the two refusal tests set the connection OFFLINE
  explicitly and are renamed `offline, …` (assertions byte-identical — online the same tap
  is now correctly a stream); 4 tests moved verbatim to the new `PlayerTrackPickerTest`
  (detekt LargeClass). Mutation-checked: always-false `needsServer` fails exactly the 4
  pinning tests.

<!-- END -->
\n\n## 2026-07-30 — MKV batch landing: fixtures, Duration back-fill, transcode-resume fix (MKV-11/04/10/05/07/08/09)

- **Scope:** `MatroskaSeekIndexRepair`, `MkvClusterScanner`, `FileDownloader`,
  `DownloadQueue` (3-line call site), +19 tests incl. a committed 13.8 KB real
  ffmpeg-7.1.1 fixture (`ffmpeg-matroska.mkv`) used as an independent oracle
  (the test reads ffmpeg's own recorded Cues offset and asserts our 26 written
  bytes carry exactly that number); the >2 GiB fixture is runtime-generated
  sparse (8 KiB on disk, 9 ms).
- **Audit said / done instead, per item:**
  - MKV-04 required `walkHeader` to stop short-circuiting at the `SeekHead`; an
    already-indexed file now gets a missing `Duration` back-filled. **One existing
    test's contract moved** (not weakened): `a file that already has a SeekHead is
    not touched` now runs with `runtimeMillis = 0` — nothing owed, byte-identity
    still asserted — and a new `…has both a SeekHead and a Duration…` test pins the
    untouched case with a runtime supplied. Outcome stays `ALREADY_INDEXED` (it
    names the seek index); a failed back-fill is `FAILED` after rollback.
  - New `Outcome.UNSUPPORTED_HEADER` split out of `NOT_MATROSKA` (sanctioned by the
    MKV-01 Tier-3 "improve the label" note); sole consumer ignores the return.
  - **Safety rider not in the audit:** `duration()` refuses an `Info` carrying a
    written `CRC-32` — the back-fill newly exposes ORIGINAL (likelier-checksummed)
    files to a write inside a CRC-covered Void.
  - MKV-10 implemented as `FileDownloader.download(transcoded=)`: a transcode never
    sends `Range` and a `206` answered anyway is truncate-and-restart; the queue
    passes `quality.isTranscoded && type == MEDIA` so sidecars/images still resume.
    Bonus: the chunk sink now survives a transcode restart.
  - MKV-05 windowed backward Cues scan, bounded `MAX_CUES_SCAN_BYTES = 16 MiB`
    (implementation choice); MKV-07/08/09 as specified.
- **Recorded risk, no action:** ffmpeg 7.1.1 on non-seekable output writes an
  upfront `SeekHead` *without* `Cues` — a shape our KDoc claimed no muxer writes;
  such a file earns `ALREADY_INDEXED` and stays unseekable. jellyfin-ffmpeg does
  not write it (verified against the committed transcode header), so nothing
  shipping is affected — revisit if the server's bundled ffmpeg ever changes.

<!-- END -->

## 2026-07-30 — hygiene Lows batch (ARCH-50..56/06/08/12, SEC-05/06/09, STAB-11)

- **Scope:** dead deps/aliases removed (okhttp-logging, lifecycle-process,
  detekt-formatting), `playbackResolveRequest()` wired to its intended call site
  instead of deleted (exact behavioral match verified), dead strings deleted,
  stale `@Suppress` removed (ItemDao 14/20 functions, seedIfUnseeded 5/6 returns),
  `@DownloadHttpClient` on the `Call.Factory` binding + FileDownloader injection
  site, 7 pure-Room catches narrowed to `SQLiteException`, `HomeLayoutStore.clear()`
  on sign-out, username/Quick-Connect-code log hygiene, `LoginUiState.toString()`
  redacts the password, `PlaybackService` null-intent restart → `stopSelf()` +
  `START_NOT_STICKY`.
- **Divergences from the audit text:** (1) ARCH-54 found **8** dead strings, not 7
  — all individually re-verified dead; neither Retry screen hardcodes the string
  (both delegate to core:ui `ErrorState`). (2) ARCH-08's claim that
  `UserDataSyncTrigger.kt:68` lacked the cancellation rethrow was already stale —
  fixed by the Tier-1 STAB-06 pass; the catch was narrowed anyway. (3) ARCH-06
  went one qualifier beyond the ask: new `@MediaHttpClient` on the player's media
  client, so **no** unqualified `OkHttpClient`/`Call.Factory` binding remains.
- **Recorded for the structural batch:** `DownloadEnqueuer`'s `write()` catch and
  `UserDataRepositoryImpl.storeLocally`/`clearPendingFlag` are pure-Room catches
  still missing the `CancellationException` rethrow — same shape as ARCH-08 but
  outside the audited seven.

<!-- END -->

## 2026-07-30 — perf/UI Lows batch (PERF-06/07/08/09/11/12/13, SEC-02/07, ARCH-07/11)

- **Scope:** DownloadsUiState filters computed once per emission; one shared
  `stateIn(WhileSubscribed(5s))` `observeStates()` in the download repository
  (was four duplicate Room observers; `@ApplicationScope` added to the ctor,
  `by lazy` so tests that never touch it need no stub); `contentType` on the two
  heterogeneous LazyColumns; player clock/scrubber `String.format` keyed on the
  displayed second + lambda `offset {}`; property-gated report-only Compose
  compiler metrics (`-Pjellyboost.composeCompilerMetrics=true`); notification
  rebuild guard keyed on user-visible `NotificationProgress`; storage locations
  re-keyed on `downloadShape()`; trickplay Coil requests get token-stripped
  `diskCacheKey`/`memoryCacheKey`; download notification `VISIBILITY_PRIVATE` +
  generic public version; `resolveBatchMessage` extracted with :core:ui's first
  tests; `formatBytes` ×3 consolidated into `core/common/ByteFormat.kt` (the one
  existing test moved verbatim, all 5 assertions intact).
- **Doc corrections made with this landing (SEC-02):** the 2026-07-29 trickplay
  entry above and STATUS.md's M9 known issue both claimed the tokened URL was
  "in-memory only" — it also reached Coil's disk cache as its default key; both
  corrected in place.
- **Divergences:** (1) PERF-11 covers modules on the compose convention plugin
  only — `:app` applies the Compose plugin directly and is left for the
  structural batch; (2) four `observeStates()` tests use
  `runTest(UnconfinedTestDispatcher())` + backgroundScope collectors instead of
  the file's Turbine style (wall-clock timeout vs shared-scheduler conflict), and
  the test helper's `ioDispatcher` default now shares the test scheduler in both
  repository test files — assertions unchanged, nothing weakened; (3) PERF-06
  computed in the UiState constructor rather than in the projection (equivalent:
  once per emission).

<!-- END -->

## 2026-07-30 — structural batch (ARCH-04/05/09/13, reconcile pin, rethrow stragglers)

- **Scope:** `api(projects.data)` → `implementation` (zero-consumer blast radius
  re-confirmed); `:data:downloads` package cycles broken by moves only
  (`FolderItems`→`.plan`; `SiblingSeeder`/`OrphanSweeper`/`SubtitleSidecarTopUp`
  →`.engine`; `DownloadDeleter`/`DownloadEnqueuer`/`DownloadRepositoryImpl`→new
  `.impl`; the `DownloadHttpClient` qualifier →`engine/`, which closed a third
  cycle the audit did not name) with a new `PackageDependencyTest` enforcing a
  strict layer order + acyclicity; `ONLINE_CALL_TIMEOUT_MS` relocated to the
  `JellyfinRepository` companion (a property of the contract; `:player` reuses
  it) before `Online/Offline/DelegatingJellyfinRepository` and `DataModule` went
  `internal`; ARCH-09 delegation test made structural via kotlin-reflect (proved:
  un-routing `getSimilarItems` fails only the new test — the exact audit gap);
  `DownloadQueue.reconcile` + the 403 fallback now pass
  `download.bakedAudioStreamIndex` into `plan()` (closes the multi-track
  follow-up above — the drain can no longer re-pin a half-downloaded transcode
  onto moved server metadata); `DownloadEnqueuer.write` +
  `UserDataRepositoryImpl.storeLocally`/`clearPendingFlag` gained the
  cancellation rethrow and `SQLiteException` narrowing; Compose-metrics flag
  extended to `:app`.
- **Divergences:** (1) only 3 of the 5 `ItemEntityMapper`-exposing classes could
  go `internal` — `DownloadedMetadataRefresher` (`:app`) and
  `DownloadedMediaProvider` (`:player`) are injected cross-module; hiding them
  needs an interface seam (backlog). (2) `DownloadWorker` also went `internal`
  (public class cannot take an internal ctor param; WorkManager resolves by name,
  unaffected). (3) The root package is not a leaf — it keeps the module's public
  API; the enforced property is total layer order + acyclicity, which is what
  "a future cycle fails a test" needs. (4) `kotlin-reflect` added as a
  test-only dependency for the structural test. (5) Two existing tests changed
  their *injected* exception type IllegalStateException→SQLiteException as the
  direct consequence of the narrowing; assertions verbatim. (6) The optional
  dispatcher-qualifier relocation was skipped: `core:common` deliberately has no
  DI dependency, so it is not a mechanical sweep — the accepted
  `feature/downloads → core.network` edge stands.
- **Flagged for a future pass:** `DownloadEnqueuer.removeDoomedContainerRow`
  keeps a broad catch (filesystem + Room mixed) with no cancellation rethrow.

<!-- END -->

## 2026-07-30 — go-home ordering fix for forced-remote track picks (device finding B.3)

- **Scope:** `PlayerViewModel` track-change guards + 6 new `PlayerTrackPickerTest`
  cases. Found by the M10 device session: a forced-remote session that
  direct-plays the ORIGINAL file carries every track, so the in-stream switch
  tried first always succeeded and the documented "a track the file does hold
  goes home" branch was unreachable (transcoded remotes fail the in-stream
  switch, which is why unit tests and the transcoded walk looked fine).
- **Fix:** `goesHome` is asked *before* the player is offered the switch;
  `needsServer` consumes it. Ordering + predicate only, no new plumbing.
- **Strengthening beyond the brief, accepted on review:** the predicate weighs
  BOTH current selections, not just the one being changed — turning subtitles
  off during a session that went remote for a server-only audio track must not
  drag playback home to a file that cannot produce that audio. Mutation-checked:
  restoring the old ordering fails 3 tests; collapsing to the one-track
  predicate fails the subtitles-off test.
- Unit-proven; device re-walk of B.3 owed next session.

<!-- END -->

## 2026-07-30 — baseline profile generated on the test tablet (M10 DoD)

- **Scope:** `app/src/main/generated/baselineProfiles/baseline-prof.txt` (21 497
  rules, 1 278 of them ours — `AppScaffold`, session/connection observation,
  `:core` + `:app` startup path — the rest the Compose runtime it exercises).
  Verified compiled into the release APK as `assets/dexopt/baseline.prof` +
  `.profm`; `assembleRelease` 10.3 MiB, green.
- **Obstacle worth recording (not a code issue):** the OEM ROM/the OEM ROM shows an
  "Install via USB" confirmation (`com.the OEM ROM.securitycenter/
  com.the OEM ROM.permcenter.install.AdbInstallActivity`) for each *new* package, with
  a 9-second auto-decline. Gradle's installer cannot answer it and fails with
  `INSTALL_FAILED_USER_RESTRICTED: Install canceled by user` — which looks like
  a build/device-support failure and is not one. Route used: install
  `baselineprofile-nonMinifiedRelease.apk` and `app-nonMinifiedRelease.apk` by
  hand once (approving the dialog), then re-run `:app:generateBaselineProfile`.
  The rooted-AVD fallback in the M10 plan was NOT needed.
- Disabling the confirmation via `settings put secure adb_install_need_confirm`
  was deliberately not done — device-security setting, out of scope for an
  agent to change on the user's tablet.

<!-- END -->

## 2026-07-30 — a downloaded row plays when you tap it (user-requested)

- **Scope:** `feature/downloads` (`DownloadedRow` gains `onPlay` + row
  `clickable`; new `DownloadItem.playbackStartTicks`), `DownloadsScreen`
  threading, `JellyfinNavHost` wiring to the existing `Routes.Player`.
- **Plan said:** `docs/PLAN.md:76` enumerates the Downloads screen's
  *Downloaded* tab as "grouped, sizes, delete" — Play is listed only for
  ItemDetail.
- **Done instead:** tapping a completed row starts playback, reusing the detail
  page's route and resume rule verbatim (no second path into the player; a
  completed download always resolves locally, so this works offline with no
  server call).
- **Reason:** requested by the user after M10 device testing, where two separate
  agents assumed a download in the Downloads list was tappable and got stuck.
  It also matches the PLAN's own opening promise that downloaded media is
  "visible and playable in the same home/library/detail screens".
- **Constrained deliberately:** only `DownloadedRow` is clickable — `QueueRow`
  has no `onPlay` parameter at all, so queued/downloading/paused/error rows
  cannot become play targets by accident. The delete icon stays an independent
  tap target (same nesting `:feature:detail`'s `EpisodeRow` already relies on).
  The Downloaded tab has no batch-selection mode to conflict with (verified).
- **Tests:** 4 resume-semantics cases in the module's established
  pure-function style (no Compose UI harness exists in this repo; matches how
  `:feature:detail` tests its own Play button). Mutation-checked: dropping the
  `!played` half of `isResumable` fails the fully-watched case.

<!-- END -->

## 2026-07-30 — M11 SyncPlay milestone approved (beyond plan v1 scope)

- **Scope:** new milestone M11 in `docs/PLAN.md`; future package
  `player/src/main/kotlin/dev/jellyboost/player/syncplay/`, a
  `SyncPlaySession` contract in `:core:common`, and a narrow exception in
  `player/.../report/PlaybackReporter.kt`. Full plan:
  `~/.claude/plans/would-it-be-possible-immutable-meadow.md` (M11 summary
  appended to `docs/PLAN.md`).
- **Plan said:** "**v1 scope:** Movies & TV shows only. Extras: Quick Connect
  login. NOT v1 (don't preclude): music, live TV, Chromecast, multi-server UI,
  transcoded downloads, Android TV." SyncPlay was absent from scope entirely;
  M10 (release hardening) was the final planned milestone.
- **Done instead:** user-approved (AskUserQuestion, 2026-07-30) addition of
  **M11 — SyncPlay (server-coordinated group watch)** as a full post-M10
  milestone: in-app group queue management (next/previous/shuffle/repeat), a
  dedicated SyncPlay section plus player integration, and downloaded items
  playing **from disk while in a group** (device online, lockstep with the
  group). Movies & episodes only, matching app scope. Implementation is gated
  on M10 closing; only this governance entry + PLAN/STATUS notes land now.
- **Reason:** user request; feasibility confirmed against the pinned SDK
  1.8.12 (`syncPlayApi` complete, `timeSyncApi`, `SocketApi` with SyncPlay
  subscriptions and built-in reconnect — no version bump needed). The official
  jellyfin-android app has no native SyncPlay to reference; built from the
  protocol via the SDK.
- **Key pre-logged design decisions** (recorded now so implementation
  divergences are measurable against them):
  1. *Group membership survives leaving the player screen* — on host detach
     send `syncPlaySetIgnoreWait(true)` (jellyfin-web's own mechanism) so a
     backgrounded member never gates the group; a later `PlayQueueUpdate`
     re-launches the player via a `launchRequests` flow.
  2. *Local-file-in-group playback DOES report to the server* —
     `PlaybackReporter`'s local-source silence gets exactly one exception
     (local + online + in-group), with a playSessionId minted via one
     `PlaybackInfo` POST (no stream URL fetched, so no encoder starts);
     mint failure tolerated with a null id. `stopTranscoding` stays
     remote-only.
  3. *Confirmed connection loss mid-group → pause + manual solo resume*
     (user decision 2026-07-30, amending the drafted keep-playing-solo
     behavior): pause the player, message "Left SyncPlay — connection lost";
     manual resume plays solo (from disk if downloaded). Trigger only on
     confirmed loss (connectivity offline or socket reconnect exhausted),
     never on a transient blip the SDK socket recovers from. Rationale:
     group watch is social — silently continuing silently drifts from the
     group; an explicit pause + one-tap resume is honest.
  4. *In-group user transport never acts locally* — play/pause/seek/next/
     previous/queue edits become SyncPlay API calls; only the server's
     rebroadcast `SendCommand`/`PlayQueueUpdate` moves the player. Speed
     picker and segment auto-skip disabled in-group; skip-intro routes
     through requestSeek.

<!-- END -->

## 2026-07-30 — M11 Phase 1: SyncPlay protocol shapes follow the SDK, not the plan sketch
- **Scope:** new package `player/src/main/kotlin/dev/jellyboost/player/syncplay/`
  (`model/SyncPlayModels.kt`, `SyncPlayDtoMapping.kt`, `SyncPlayEnumMapping.kt`,
  `api/`, `socket/`, `time/SyncPlayTimeSync.kt`, `di/SyncPlayModule.kt`);
  `data/.../SdkDateTime.kt` `internal` → `public` (already in the plan, listed
  here only for completeness).
- **Plan said:** `docs/notes/syncplay-m11-plan.md`, "New package layout":
  `GroupQueue` keyed on a `playingItemPlaylistId`;
  `SyncPlayCommand(type, when: Instant, positionTicks, playlistItemId)` with
  `emittedAt` optional; `SyncPlayGroupEvent` = Joined, StateChanged,
  QueueChanged, UserJoined/Left, NotInGroup, GroupGone, LibraryAccessDenied;
  socket mappers under `socket/`; "`SocketApi` with `subscribeSyncPlayCommands`
  / `subscribe<SyncPlayGroupUpdateMessage>()`".
- **Done instead:** shapes taken from the decompiled jellyfin-sdk 1.8.12
  artifacts (`javap` over `jellyfin-model-jvm` / `jellyfin-api-jvm`), which
  differ in seven ways:
  1. `PlayQueueUpdate` identifies the playing slot by **index**
     (`playingItemIndex: Int`), not by playlist-item id, and also carries
     `reason`, `lastUpdate`, `startPositionTicks`, `isPlaying`. `SyncPlayGroupQueue`
     mirrors all of it and derives `playingEntry` from the index.
  2. `SendCommand.emittedAt` is **non-null** and `positionTicks` is **nullable**
     — the reverse of the plan's sketch. `positionTicks` stays nullable in the
     domain model: "seek to 0" and "no position given" are different orders.
  3. `SendCommandType` is `UNPAUSE/PAUSE/STOP/SEEK` — there is no `Play`; the
     domain enum uses the protocol's own spelling (`Unpause`).
  4. The SDK has a ninth update, `SyncPlayGroupLeftUpdate`, so
     `SyncPlayGroupEvent.Left(groupId)` was added.
  5. `GroupUpdate` is a **sealed** interface, so the mapper is exhaustive with
     no "unknown update" path — a server-side addition cannot arrive without an
     SDK bump, which breaks the mapping at compile time instead.
     `SyncPlayCommandMessage.data`, by contrast, is nullable, and a payload-less
     command is dropped.
  6. `SocketApi` has **no connect/disconnect** — only `state`, `subscribeAll()`
     and `subscribe(KClass)`, with `DefaultSocketApi` reference-counting its
     subscribers. So `SyncPlaySocket` has no lifecycle methods: "websocket
     connected only while in a group" (key decision 3) is implemented by
     collecting the flows for the lifetime of the group. `SocketApiState`
     mirrors as a sealed `SyncPlaySocketState` whose `Disconnected` carries the
     SDK's `Throwable?`, which Phase 2 needs to tell a dropped connection from
     an orderly close.
  7. Two extra domain enums exist because the SDK carries the information:
     `SyncPlayRequestKind` (`PlaybackRequestType`, 17 values — why the group
     entered a state) and `SyncPlayQueueUpdateReason` (`PlayQueueUpdateReason`).
     Dropping them at the boundary would force Phase 2 to reopen it.
  Additionally the SDK↔domain mapping is **two** files, not one under `socket/`:
  `SyncPlayDtoMapping.kt` (the sole `LocalDateTime` boundary, per key decision 6)
  and `SyncPlayEnumMapping.kt` (enum tables, no timestamps) — detekt's
  per-file function threshold is 11 and the combined file held 15. The
  single-time-boundary rule is unchanged and is now easier to enforce, since the
  file that owns it stays small. Socket message mapping lives there too rather
  than in `socket/`, so `SdkSyncPlaySocket` is pure wiring and every mapper is
  testable without a socket.
- **Reason:** the plan's shapes were written as intent before the artifacts were
  inspected; the plan itself instructs Phase 1 to "verify exact SDK 1.8.12
  subscribe signatures/DTO fields from sources" first and adapt. All 22
  `syncPlayApi` operations, `timeSyncApi.getUtcTime()` and the SyncPlay socket
  subscriptions exist exactly as the feasibility check claimed; only the field
  and lifecycle details above differ.

## 2026-07-30 — M11 Phase 2: the websocket is collected *before* the join call, and re-negotiations are signalled by the host
- **Scope:** `player/.../syncplay/SyncPlayController.kt`,
  `SyncPlayCommandScheduler.kt`, `SyncPlayDriftMonitor.kt`,
  `SyncPlayStatusHolder.kt`, `SyncPlayPlaybackHost.kt`, `SyncPlayState.kt`,
  `time/SyncPlayPinger.kt`, `di/SyncPlayScope.kt`, `di/SyncPlayModule.kt`;
  new `player/di/MainDispatcher.kt` + provider in `PlayerModule.kt`.
- **Plan said:** `docs/notes/syncplay-m11-plan.md`, "Join flow": *"joinGroup REST
  → socket collect → Joined + QueueChanged → …"*, and "Re-negotiations
  (track/quality change, decoder fallback) re-enter the handshake automatically
  because the controller watches `PlayerHandle.events`."
- **Done instead:** four adaptations.
  1. **Order reversed: collect the socket, then call join.** Collecting is what
     opens the socket (Phase 1 established the SDK has no `connect()`), so
     joining first would race the server's own `GroupJoined`/`PlayQueueUpdate`
     against a socket that is not up yet — and those two updates are the entire
     input to the join handshake. The controller now opens the collection,
     waits up to `SOCKET_READY_TIMEOUT_MS` (5 s) for
     `SyncPlaySocket.connectionState` to report `Connected`, and only then
     issues join/create; a group update that still arrives before the REST call
     returns is stashed (`pendingGroup`/`pendingQueue`) and replayed by
     `enterGroup`. Joining without the socket is still allowed after the
     timeout — losing the initial queue update is better than not joining.
  2. **Re-negotiation is signalled, not inferred.** `PlayerEvent` has no
     "buffering" member (only Ready/Ended/IsPlayingChanged/TracksChanged/
     VideoSizeChanged/Error), so a re-resolve that rebuilds the player is
     invisible from the controller and the plan's "automatically" cannot hold as
     written. The controller exposes `onHostBuffering()` for `PlayerViewModel`
     to call when it starts a re-negotiation, and reports `ready` on *every*
     `PlayerEvent.Ready` while in a group rather than only the first — so the
     back half of the handshake is automatic even if a host forgets the front
     half.
  3. **`joinGroup` takes a `SyncPlayGroupSummary`, not a `UUID`.** Every caller
     (the groups screen, Phase 5) already has the summary, and the server's
     `GroupJoined` refreshes it moments later; taking an id would mean a
     `getGroups` round trip purely to fill in a name we already had.
  4. **A `@MainDispatcher` qualifier was added to `:player`.** Media3 requires
     transport calls on the thread the player was built on, and the controller
     drives `PlayerHandle` from its own background `@SyncPlayScope`. It lives in
     `player/di/` rather than `:core:network` next to `@IoDispatcher` because
     only the player needs it; injecting it (rather than using
     `Dispatchers.Main`) is also what makes the scheduler's "apply at exactly
     this instant" behaviour testable at all.
- **Also worth recording (not divergences, but decisions Phase 3 inherits):**
  a `Seek` command repositions without touching play/pause state, per the plan's
  own "SEEK → seek (stay paused)" — the group's WAITING re-handshake and the
  unpause that ends it are what restart playback. Teardown pauses the player
  **only** on a confirmed connection loss (key decision 10 as amended); a user
  leave, a sign-out, `NotInGroup`, `GroupGone` and `LibraryAccessDenied` all
  leave playback exactly as it is, now solo. Loss is detected from the socket
  *collection* ending (normally or with an error) or from
  `ConnectionStateProvider` going offline — never from `connectionState` flaps,
  which the SDK reconnects through.
- **Reason:** the plan's join flow and its re-negotiation claim were written
  before the SDK's socket lifecycle and `PlayerEvent`'s membership were known;
  both adaptations preserve the plan's intent (never miss the group's first
  queue update; always re-enter the handshake) with the API that actually
  exists.

<!-- END -->

## 2026-07-30 — M11 Phase 3: how the player bridges to the group, and what an in-group auto-skip does
- **Scope:** `player/.../ui/PlayerViewModel.kt`, new `player/.../ui/PlayerSyncPlayBridge.kt`,
  `player/.../ui/PlayerUiState.kt`, `player/.../ui/PlayerControls.kt`,
  `player/.../ui/PlayerScreen.kt`, new
  `player/.../syncplay/ui/SyncPlayGroupSheet.kt`, `player/src/main/res/values/strings.xml`.
- **Plan said:** `docs/notes/syncplay-m11-plan.md`, "Phase 3 — Player
  integration": *"Modify `PlayerViewModel.kt` (thin bridge: host attach/detach;
  transport routes to controller when in-group; disable speed; collect state)"*,
  and key decision 11: *"Speed picker + segment auto-skip disabled in-group;
  skip-intro routes through requestSeek."*
- **Done instead:** four adaptations, none of which changes solo behaviour.
  1. **An in-group auto-skip becomes the skip *button*, not nothing.** Key
     decision 11 disables auto-skip because nothing may move this player
     locally — but "disabled" read literally would mean a user whose preference
     is AUTO_SKIP silently loses the ability to skip an intro at all, since the
     button is only offered for the SHOW_BUTTON preference. The decision is
     downgraded rather than dropped: in a group an `AutoSkip` decision is
     published as an offer, and the button routes through `requestSeek` like any
     other in-group skip, so the group moves together and the preference still
     means something.
  2. **The host is attached when the *session* opens, not when the group state
     changes.** The plan's phrasing ("attach while in a group") would need the
     ViewModel to watch the controller's state for an edge the controller
     already owns; `SyncPlayController.attachHost` stores the host in any state
     and only acts on it while `InGroup`, so attaching once — on the first
     successful `SessionOpenResult.Opened` — is the same thing with one moving
     part instead of two. It also gets the Phase 5 case right for free: a group
     joined from the groups screen while a player is open finds a host already
     there. Detach is on `releaseSession()` (the ViewModel's own teardown),
     guarded by the controller's identity check.
  3. **`loadItem` stops the outgoing source before opening the next.** The plan
     describes `loadItem` as "the normal resolve path, opened paused" only. Left
     at that, a group moving from item A to item B would strand A's transcode on
     the server and never report its stop — the exact failure the ViewModel's
     `reopen` ordering exists to prevent. `loadItem` therefore reports A's stop
     (which also kills its encoder, `PlaybackReporter.reportStop`) before
     resolving B.
  4. **No next/previous transport in Phase 3.** The player has no
     next/previous controls today (the group queue and its controls are Phase
     4), so `requestNext`/`requestPrevious` have no call site yet and none was
     invented; `SyncPlayController.onPlaybackEnded` already asks the group to
     advance when an item ends.
- **Also worth recording (not divergences):** the group sheet is an M3
  `ModalBottomSheet` while the player's own pickers are `AlertDialog`s — the
  pickers are one-tap radio lists that must not cover the seek bar, the group
  sheet is a panel (participants, shuffle, repeat, leave) that is dismissed
  before playback resumes. `PlayerUiState.syncPlay` deliberately carries a UI
  phase enum rather than `SyncPlayPhase`, so the drift anchor — which changes on
  every group unpause — cannot invalidate the whole control surface through
  `PlayerUiState` equality.
- **Reason:** each adaptation keeps the plan's intent (nothing in a group moves
  this player locally; the bridge stays thin) while closing a hole the plan's
  wording leaves open.

<!-- END -->

## 2026-07-30 — M11 Phase 4: the group queue, the cross-feature contract, and the ended→next seam
- **Scope:** `player/.../syncplay/SyncPlayController.kt`,
  `player/.../syncplay/model/SyncPlayModels.kt`, new
  `player/.../syncplay/ControllerSyncPlaySession.kt`,
  `player/.../syncplay/di/SyncPlayModule.kt`, new
  `player/.../syncplay/ui/SyncPlayQueueSheet.kt` and
  `player/.../syncplay/ui/SyncPlayQueueViewModel.kt`,
  `player/.../syncplay/ui/SyncPlayGroupSheet.kt`, `player/.../ui/PlayerSyncPlayBridge.kt`,
  `player/.../ui/PlayerViewModel.kt`, `player/.../ui/PlayerUiState.kt`,
  `player/.../ui/PlayerControls.kt`, `player/.../ui/PlayerScreen.kt`,
  new `core/common/.../syncplay/SyncPlaySession.kt`, `core/common/build.gradle.kts`,
  `feature/detail/.../ItemDetailViewModel.kt`, `.../ItemDetailUiState.kt`,
  `.../ItemDetailHeader.kt`, `.../ItemDetailScreen.kt`, both `strings.xml`.
- **Plan said:** `docs/notes/syncplay-m11-plan.md`, "Phase 4 — Group queue
  management": *"New `SyncPlayQueueSheet.kt`; controller queue intents +
  QueueChanged reconciliation (playing entry changed → loadItem; resolver picks
  disk copy per item); `core/common/.../syncplay/SyncPlaySession.kt`;
  `feature/detail` "Play for group"/"Add to group queue"/"Play next" when a
  group is active; queue titles via `JellyfinRepository.getItems`"*, and key
  decision 2: *"Cross-feature contract `SyncPlaySession` in `:core:common`
  (activeGroup StateFlow, playForGroup, addToGroupQueue)"*.
- **Done instead:** five adaptations.
  1. **An item ending in a group no longer pops the player screen when the
     queue has somewhere to go.** `PlayerEvent.Ended` sets
     `PlayerUiState.hasEnded`, and `PlayerScreen` turns that into `onBack()`.
     In a group the controller answers the same event by asking the server for
     the next item, whose `PlayQueueUpdate` reloads *this* session through
     `SyncPlayPlaybackHost.loadItem` — so the screen would pop a beat before the
     next episode arrived in it, and the group would then have to re-launch a
     player it had just closed. `onEnded` therefore leaves `hasEnded` false
     while `syncPlay.isInGroup && syncPlay.hasNextInQueue`
     (`SyncPlayGroupQueue.hasFollowingEntry`: another slot after this one, or a
     repeat mode that will replay one). The stop report is unchanged, so the
     outgoing item is still reported and its encoder still killed. When the
     group's queue really is finished the old behaviour stands and the screen
     pops. **Phase 5 inherits this seam**: the launch-request path
     (`SyncPlayController.launchRequests` → NavHost) still covers every case
     where *no* host is attached, and it is now the only path that has to
     re-open a player after the queue moves.
  2. **The queue sheet resolves its own ViewModel with `hiltViewModel()`.**
     The project convention is that `:app` owns every `hiltViewModel()` call
     and hands ViewModels to screens; the queue sheet is not a navigation
     destination but a panel *inside* the player screen, and threading a second
     ViewModel through `PlayerScreen`'s signature would put a group-only
     collaborator on the solo player's call site in `JellyfinNavHost`. It
     follows `:feature:auth`'s `LoginScreen`/`ServerSetupScreen`, which resolve
     their own for the same reason (a sub-surface, not a destination).
  3. **Queue titles come from `JellyfinRepository.getItem`, one call per entry,
     not from a `getItems(ids)`.** The plan names a method that does not exist:
     `getItems` takes an `ItemQuery`, which has no id list, and adding one would
     mean changing the repository interface, both implementations and the
     delegating decorator for a screen that shows at most a queue's worth of
     rows. `getItem` is also the call that already answers from the Room cache
     when offline, which is what a downloaded item in a group needs. Fetches are
     bounded (`QUEUE_FETCH_CONCURRENCY`) and cached per item id for the life of
     the sheet's ViewModel, so a reorder re-renders without re-fetching.
  4. **An entry this device cannot open is skipped at most once per slot.**
     The plan says "non-video entries skipped with message" but not what stops a
     queue of unplayable items from cycling for ever. The controller cannot know
     an entry's *type* — it holds item ids, not metadata — so "cannot open" is
     defined by what `loadItem` answers, which already covers a non-video item
     (the resolver refuses it), a deleted file and a library this account cannot
     see. On a refusal the controller emits `ItemUnavailable` and asks the
     server to advance, but records the slot: a slot it has already skipped is
     never skipped twice, so the worst case is one pass over the queue and then
     a stop. A successful load clears the record.
  5. **The "movies and episodes only" guard lives in `:feature:detail`, not in
     `SyncPlaySession`.** The contract speaks item ids and nothing else — giving
     it a type parameter would push the app's scope rule into `:core:common`,
     where nothing can enforce it. The detail screen knows the type of what its
     Play button resolves to and offers the group actions only for a movie or an
     episode, which is the same place the rule is already applied to Play.
- **Also worth recording (not divergences):** `SyncPlaySession.activeGroup`
  carries a `SyncPlayGroupHandle` (id as `String`, name, participant count) —
  a `:core:common` type, so `:feature:*` never sees a `:player` model, and
  deliberately not the queue: a feature module has no business rendering one.
  `core/common/build.gradle.kts` promotes `kotlinx-coroutines-core` from
  `implementation` to `api` because the contract's `StateFlow` is part of its
  signature. Queue reorder is up/down buttons rather than drag-and-drop: every
  edit is a server request whose effect arrives asynchronously
  (key decision 11), and a drag whose row does not follow the finger until the
  server answers reads as a broken gesture.
- **Reason:** each adaptation keeps the plan's intent — the queue is the
  group's, the player follows it, and features stay off `:player` — while
  closing a hole the plan's wording leaves open.

## 2026-07-30 — M11 Phase 5: the Groups action lives in `:app`'s combined bar, not `:feature:home`
- **Scope:** `app/src/main/kotlin/dev/jellyboost/app/AppTopBar.kt`, `AppScaffold.kt`,
  `JellyfinNavHost.kt`, new `SyncPlayBadgeViewModel.kt` and `SyncPlayLaunchViewModel.kt`;
  `core/common/.../Routes.kt` (`Routes.SyncPlay`); new
  `player/.../syncplay/ui/SyncPlayGroupsScreen.kt` and `SyncPlayGroupsViewModel.kt`.
  `feature/home` is untouched.
- **Plan said:** `docs/notes/syncplay-m11-plan.md`, "Phase 5 — Dedicated SyncPlay section":
  *"home top-bar Groups icon + active badge via `SyncPlaySession.activeGroup`"*. The phase
  briefing additionally floated a specific mechanism: *"`:feature:home` may inject
  `SyncPlaySession` (it's a `:core:common` type bound from `:player` — verify the Hilt graph
  resolves; `assembleDebug` proves it)"*.
- **Done instead:** the Groups action (a `BadgedBox`-wrapped icon, badge lit by
  `SyncPlayBadgeViewModel`'s view of `SyncPlaySession.activeGroup`) was added to `:app`'s
  single `AppTopBar`, not to any composable inside `:feature:home` — that module was not
  touched at all. Since M9 (DECISIONS.md 2026-07-29, "the top bar and the bottom navigation
  bar are one combined bar"), `HomeScreen` has carried no top bar of its own; the combined
  `AppTopBar` in `:app` *is* what the codebase already calls "the home top bar" (see
  `ConnectionViewModel`'s own KDoc: "the offline-mode toggle in the home top bar"). `:app`
  already depends on `:player` directly (it resolves `PlayerScreen`'s `hiltViewModel()`
  there), so the new badge/launch ViewModels inject `SyncPlaySession`/`SyncPlayController`
  at that same layer rather than threading the state through `:feature:home` and back out
  through a new callback — `:feature:home` has no top-level chrome to attach the action to
  post-M9. `Routes.SyncPlay` is a plain pushed destination (like `Routes.Settings`), and
  `SyncPlayGroupsScreen` owns its own back+home `TopAppBar` the same way `SettingsScreen`
  does. `./gradlew assembleDebug` confirms the Hilt graph resolves the injection.
- **Reason:** faithfulness to the already-recorded M9 architecture rather than to the phase
  briefing's speculative mechanism — adding a per-screen top bar inside `:feature:home` would
  itself have been the divergence, since that pattern was deliberately removed in M9 and nothing
  in `docs/PLAN.md` or the M11 plan calls for reinstating it.

## 2026-07-30 — M11 Phase 6: a downloaded file reports to the server while, and only while, it is in a group
- **Scope:** `player/.../report/PlaybackReporter.kt`, `player/.../resolve/PlaybackInfoResolver.kt`,
  new `player/.../syncplay/SyncPlayLocalSession.kt`, `player/.../ui/PlayerSyncPlayBridge.kt`,
  `player/.../ui/PlayerViewModel.kt`; new tests `PlaybackReporterSyncPlayTest`,
  `SyncPlayLocalSessionTest`, `PlayerSyncPlayReportingTest`.
- **Plan said:** `docs/PLAN.md` M8 made local playback silent by design ("no `playSessionId` by
  construction … no progress report is keyed on anything the server issued"), and
  `docs/notes/syncplay-m11-plan.md` key decision 9 + Phase 6 require the opposite inside a group:
  *"Local-in-group playback DOES report start/progress/stop … mint a `playSessionId` via one
  `PlaybackInfo` POST at load time … tolerate mint failure with `playSessionId = null`"*, replacing
  the `RemotePlaybackMediaSource?` narrowing with a `ServerReportTarget`. The plan itself calls for
  this entry.
- **Done instead:** exactly that, plus four choices the plan leaves open:
  1. **`ServerReportTarget` is a private data class built from either variant of the sealed source**,
     not an interface on the model. The reporter is the only thing that needs the union of "item id,
     media source id, play method, session id, stream indices, start position", and putting it on
     `PlaybackMediaSource` would have given `LocalPlaybackMediaSource` a nullable `playSessionId`
     field that nothing but reporting could ever set. `stopTranscoding` narrows to
     `RemotePlaybackMediaSource` *before* asking for a target: a file on disk is direct play by
     construction and started no encoder, so being in a group must not produce a
     `DELETE /Videos/ActiveEncodings` for a session the server has no transcode for.
  2. **The mint is placed in a new `SyncPlayLocalSession`, driven from `PlayerViewModel.publish`,
     not in the resolve/session path.** The plan says "at load time"; the resolver and
     `PlaybackSessionController` cannot see group membership, and giving them a SyncPlay dependency
     would put a group concern on every solo open. `publish` is the one point that knows the
     resolved source, has a snapshot, and runs immediately before the start report the minted id has
     to be in. Placing it there also makes the "joined a group ten minutes into a downloaded film"
     case fall out of the same call rather than needing a path of its own — the ViewModel reconciles
     on session open **and** on every membership change (`PlayerSyncPlayBridge.membership`), so mint
     and close are one idempotent reconciliation instead of four event handlers.
  3. **Leaving a group mid-playback sends one final stop report and then goes silent.** The plan
     does not say. Playback continues solo off the same file (key decision 10's manual resume), so
     the alternatives were to keep reporting (a lie — this device is no longer part of anything the
     server knows about, and the session was opened as a group member) or to fall silent with the
     session left open (the dashboard would show the tablet frozen at the leave position until the
     server reaped it). The stop is **server-only**: it does not write a local position or mark the
     item played, because the film is still playing and the progress ticker keeps the resume
     position current. It needs its own entry point (`reportGroupExitStop`) because by the time
     anything can observe a group ending, `SyncPlayStatusHolder.inGroup` is already `false` and the
     controller has cleared the minted id — so both are passed in explicitly.
  4. **`PlaybackReporter`'s new `SyncPlayStatusHolder` parameter carries a default.** Hilt always
     passes the singleton; the default exists so that constructing a reporter has the M8 meaning
     (never in a group ⇒ local playback silent) without every existing test of the solo paths having
     to name a SyncPlay collaborator. `PlaybackReporterTest` is therefore byte-for-byte unchanged,
     which is the point: it is the regression test for the behaviour this change must not alter.
- **Reason:** the exception is narrow and its three terms are all load-bearing — local **and**
  online **and** in a group. Anything wider would resurrect the M8 failure mode (five-second connect
  timeouts and a log full of warnings for an offline session); anything narrower would leave a group
  member invisible on the dashboard, which is what the plan's decision 9 exists to prevent.

## 2026-07-31 — M11 fix batch: `ready` is reported only when the group is waiting for one
- **Scope:** `player/.../syncplay/SyncPlayController.kt` (handshake, `readyOwedFor`),
  `player/.../syncplay/SyncPlayCommandScheduler.kt` (applied-once), `SyncPlayControllerTest`,
  `SyncPlayCommandSchedulerTest`, `SyncPlayTestDoubles`.
- **Plan said:** `docs/notes/syncplay-m11-plan.md`, join flow: *"on `PlayerEvent.Ready` send
  `syncPlayReady`"*, and `docs/features/syncplay.md`: *"Every readiness, not only the first"* —
  i.e. every `PlayerEvent.Ready` reports readiness to the server.
- **Done instead:** a `ready` goes out only when one is **owed**: when this member has loaded or
  adopted a queue slot, has told the group it is buffering, has been handed a group `Seek`, or has
  been sent a queue update whose reason resets every member to buffering (`NewPlaylist`,
  `SetCurrentItem`, `NextItem`, `PreviousItem`). A readiness with nothing owed is silence. In
  addition the scheduler applies a command **once**: a re-send with the same type, instant,
  position and slot is a no-op, and a command emitted before the one already taken on is dropped.
- **Reason:** the plan's rule is a closed loop against the real server, confirmed against
  jellyfin 10.11.x sources. `PausedGroupState.HandleRequest(ReadyGroupRequest)` and
  `PlayingGroupState`'s equivalent both answer a `ready` from a group that is *not* waiting by
  re-sending that group's current state command to the reporting session alone ("Client got lost,
  sending current state"). Applying that command seeks the player, which makes ExoPlayer emit
  another `STATE_READY`, which under the old rule reported readiness again: on device this ran at
  ~13 requests/second, 306 `POST /SyncPlay/Ready` in 24 s, stopping only on unpause (STATUS.md DoD
  session #1, B1) and re-applying one past-due `Unpause` about once a second for minutes (B2, and
  the ~28 s forward jump it caused). Owing is also strictly more faithful to the protocol than
  "every readiness" was: the server's `SetAllBuffering(true)` is precisely the set of moments a
  `ready` is expected, and it is now the set of moments one is sent.
- **Tests updated to the new specification:** none removed. `the join handshake buffers, opens the
  item paused, then reports ready` and the rest of the handshake suite are unchanged and green,
  because the join *is* an owed handshake; new tests pin the silence
  (`applying the group's pause is not answered with a ready report`,
  `the same pause sent again moves nothing, so the loop has nothing to feed on`,
  `the group going to waiting from playing pauses this member, and says nothing`) and the two
  places where owing is not driven by a player event (`a group seek is answered with a ready even
  when the player never re-buffers`, `a queue update that puts everyone back to buffering is
  answered, slot unchanged or not`).

## 2026-07-31 — M11 fix batch: WAITING pauses this member
- **Scope:** `player/.../syncplay/SyncPlayController.kt` (`onGroupStateChanged`).
- **Plan said:** `docs/notes/syncplay-m11-plan.md` Phase 2 lists "WAITING pauses" as a pinned
  behaviour, but the implementation only mapped the group's `Waiting` onto this member's *phase* —
  which draws an overlay and nothing else.
- **Done instead:** the group entering `Waiting` from a state where this member was `Playing` also
  pauses the player, holding the position for the resume the server will schedule. It is a
  command-like application: nothing is reported, so it cannot feed the loop above.
- **Reason:** the overlay was cosmetic on device — the member played on behind it, 755 s -> 762 s
  over eight seconds, ending up ahead of a group that was stalled on somebody else (B5).
  jellyfin-web pauses here. (The server does send a `Pause` to non-buffering members in this case;
  what undid it was B2's re-applied past-due `Unpause`, whose catch-up seek put this member
  *further* ahead each time. Both ends are now fixed, and the explicit pause is the one that does
  not depend on the server choosing to send anything.)

## 2026-07-31 — M11 fix batch: one loss mechanism, with a grace window and a freeze
- **Scope:** `player/.../syncplay/SyncPlayController.kt` (`confirmLoss`, `watchConnectivity`,
  `onPingOutcome`), `player/.../syncplay/time/SyncPlayPinger.kt` (`run(onOutcome)`),
  `SyncPlayControllerTest`.
- **Plan said:** key decision 10 as amended (2026-07-30): a confirmed connection loss pauses the
  player, leaves the group and says so; *"a momentary socket flap the SDK reconnects through is not
  a loss"*. The implementation confirmed a loss from two signals — the socket collection ending, and
  `ConnectionStateProvider` reporting offline — the second of them instantly.
- **Done instead:** three signals through one `confirmLoss()`:
  1. the socket collection ending (unchanged, immediate);
  2. `PING_FAILURE_STREAK` = 3 consecutive failed ping cycles (~15 s at the 5 s cadence), which is
     new;
  3. connectivity offline for `CONNECTIVITY_GRACE_MS` = 5 s, which was instant before.
  During the grace window playback is **frozen** — paused, group kept — and connectivity returning
  inside it re-enters the buffering/ready handshake so the server re-syncs this member. All three
  constants are `public const` so they can be tuned without touching the logic.
- **Reason:** two device findings that are really one design question. `svc wifi disable; sleep 2;
  svc wifi enable` ejected the group on the transition edge (B9) — the plan's "never on a transient
  blip" was unmet because the *connectivity* signal, unlike the socket one, has no recovery of its
  own to ride out. Meanwhile the opposite failure also existed: with the app backgrounded and the OEM ROM
  cutting its network while the OS still reported "online", every REST call timed out for three
  minutes and the server disposed the group, with nothing here noticing until a foreground
  `NotInGroup` (B8). The ping loop is the only fixed-cadence conversation with the server, so its
  failures are the honest signal for the second, and a window is the honest answer to the first.
  **Freezing rather than playing on during the window** is the choice the brief left open: five
  seconds of playback with no way to hear a pause is five seconds of invisible drift, and a member
  that stops for a moment and resumes in step is easier to understand than one that quietly ends up
  ahead. It also keeps the M11 DoD's Wi-Fi-kill PASS intact — the player pauses immediately on the
  offline edge, and the "Left SyncPlay — connection lost" message follows 5 s later (measured on
  device 2026-07-31: freeze at t+0.00 s, teardown at t+5.03 s).
  **What the grace cannot buy back:** on jellyfin 10.11.x the websocket closing ends the *server's*
  session (`SessionManager.SessionEnded` -> `SyncPlayManager.OnSessionEnded` -> `LeaveGroup`), so a
  real two-second Wi-Fi drop removes this member from the group server-side whatever the client
  does — observed as `403` on the first SyncPlay REST call (all of them are
  `[Authorize(Policies.SyncPlayIsInGroup)]`) followed by a `NotInGroup` update. The change is
  therefore that the client no longer *causes* the ejection and reports the accurate reason when the
  server does; a blip that the server rides out now keeps the group.
- **Test updated to the new specification:** `going offline while in a group is a confirmed loss
  too` became `going offline freezes at once, and is a confirmed loss once the grace window is out`
  — same guarantee, now with the window in it. Two new tests pin the blip (`a connectivity blip
  shorter than the grace window keeps the group and re-negotiates`) and the streak (`a streak of
  failed ping cycles is a confirmed loss, once`).

## 2026-07-31 — M11 fix batch: a completed handshake that hears nothing syncs itself
- **Scope:** `player/.../syncplay/SyncPlayController.kt` (`armSelfSync`, `selfSyncToGroup`,
  `groupPlayingAnchor`), `player/.../syncplay/socket/SdkSyncPlaySocket.kt` (a warning where a
  command used to vanish silently), `SyncPlayControllerTest`.
- **Plan said:** nothing. The plan's model is that the player moves only when the server
  rebroadcasts a command (key decision 11), with the drift monitor as the only safety net and only
  *after* playback has started.
- **Done instead:** after every `ready`, and whenever the group reports itself `Playing`, a
  `SELF_SYNC_TIMEOUT_MS` = 3 s timer is armed. If it fires while the group is known to be playing,
  this member is not, and a player is attached, the controller seeks to the group's inferred
  position and starts playback itself — then hands over to the drift monitor. Any applied command
  disarms it. The path deliberately reports nothing (another `ready` is what the storm above is made
  of).
- **Reason:** device B3, reproduced again on 2026-07-31 *after* the storm was fixed, so it is not
  merely a symptom of it. The handshake completes, the server's own state update says
  `StateChanged(Playing, reason=Ready)` — which it can only send from the branch that has already
  broadcast an `Unpause` — and no `SendCommand` ever reaches this client. Ruled out as causes: the
  broadcast filter (`WaitingGroupState.HandleRequest(ReadyGroupRequest)` uses `AllGroup`, not
  `AllExceptCurrentSession`, whenever the reporting client says `IsPlaying = false`, which this
  client always does) and the contents of our `ready` (right playlist item, position 0,
  `isPlaying = false`, inside the server's 2 s `TimeSyncOffset`). What is left is the one websocket
  frame not arriving or not being decoded; the new warning in `SdkSyncPlaySocket` will say so if it
  is a null payload. A group `Unpause` request cannot recover it either, because the group already
  *is* playing and the request no-ops. This is a bounded, deliberate exception to key decision 11:
  it only fires when the group says it is playing and has said nothing else for three seconds, and
  the alternative is a member stuck at 0:00 until the user taps play — which then jumps to the
  anchor anyway, so the exception only moves who does it and when.

## 2026-07-31 — Connectivity: two recovery signals beyond the plan's enumerated triggers
- **Scope:** `core/network/.../connectivity/ConnectionStateProvider.kt`,
  `data/.../ConnectivityRefresher.kt` (+ their tests). Fixes the launch bug "app opened online
  shows the offline home until offline mode is toggled off and on".
- **Plan said:** "`ServerReachabilityProbe` (3s `getPublicSystemInfo` on network change/app
  resume/reported failure; rotates `ServerAddressEntity` candidates)", and screens refresh only on
  the online-ness *edges* of `ConnectionState` (M9 / `onlineStateChanges`' both-edges-never-initial
  contract).
- **Done instead:** two additional signals. (1) While the state is
  `OFFLINE_SERVER_UNREACHABLE` with a usable network, the provider re-probes every 15 s — a wrong
  "unreachable" verdict is otherwise permanent inside a foreground session, because an offline
  state routes every repository call straight to Room, so the "reported failure" trigger can never
  fire again. (2) A probe that answers "reachable" *without changing the state*, after a
  transport failure was reported, emits a "server reconfirmed" tick that
  `ConnectivityRefresher.connectivityChanged` merges in — a call that fell back to offline data
  while the state read `ONLINE` otherwise leaves the screen on downloads-only data with no edge
  ever coming to refresh it. Also fixed (not a divergence): a probe requested before session
  restore has answered no longer demotes the launch optimism — probing with no session used to
  report "unreachable" and put every cold start on the offline home for at least the 2 s debounce.
- **Reason:** reported 2026-07-31 and reproduced on the test tablet: the cold-start probe ran
  before `SessionRepository.restoreSession()` ("No server address to probe" at launch), so Home
  loaded from Room while the state wrongly said the server was unreachable; whether the screen
  ever recovered depended on timing races the user loses often enough that "toggle offline and
  back" had become their workaround. The two new signals close the two no-recovery holes; both
  are cheap (one unauthenticated `getPublicSystemInfo` per tick, refresh only when a fallback
  actually happened).

## 2026-07-31 — SyncPlay: a membership the server drops is taken back, not reported (user-requested)
- **Scope:** `player/.../syncplay/SyncPlayController.kt`, `SyncPlayState.kt` (new
  `SyncPlayState.Rejoining`, new `SyncPlayMessage.Rejoined`), `ui/PlayerSyncPlayBridge.kt`,
  `ui/PlayerUiState.kt`, `ui/PlayerScreen.kt`, `syncplay/ui/SyncPlayGroupsViewModel.kt`,
  `syncplay/ui/SyncPlayGroupsScreen.kt`, `res/values/strings.xml`, `SyncPlayControllerTest`,
  `SyncPlayTestDoubles`, `docs/features/syncplay.md`.
- **Plan said:** key decision 10 as amended on 2026-07-30 — a connection drop mid-group pauses the
  player, leaves the group, says "Left SyncPlay — connection lost", and **"rejoining the group is
  manual via the groups UI"**.
- **Done instead:** manual only when the group is genuinely unrecoverable. Losing the membership
  *server-side without anyone here asking* now stands the session down into `Rejoining` and takes it
  back automatically. Precisely:
  - the group is remembered (`rejoinTarget`) from the moment it is entered, and forgotten by every
    deliberate exit — `leaveGroup()`, sign-out, `LibraryAccessDenied`, `GroupGone`, and a
    `NotInGroup`/`Left` that arrives with the connection healthy. None of those ever auto-rejoin.
  - "healthy" is `recentlyTroubled()`: connectivity going offline, a failed ping cycle, or the
    socket leaving `Connected` stamps `troubledAt`, and a removal within
    `REJOIN_TROUBLE_WINDOW_MS` (30 s) of one is blamed on it. The window exists because the removal
    is discovered by the *next* request, not at the moment of the trouble.
  - **a confirmed loss goes the same way.** `confirmLoss()` (socket collection ended,
    `PING_FAILURE_STREAK`, grace window expired) no longer tears the group down: with a group
    remembered it hands over to the rejoin, and reaches the old `Idle` + `ConnectionLost` ending
    only if the attempts fail. This is a delta from the requested scope and it is the one the
    device forced — see the reason below.
  - the attempt is "list the groups; if ours is still there, run the ordinary join flow" — socket
    re-collected, join REST, handshake with a `ready`, the existing self-sync net behind it. Up to
    `REJOIN_MAX_ATTEMPTS` (3) attempts `REJOIN_RETRY_DELAY_MS` (2 s) apart, the retries covering a
    server still reaping the old session, and each attempt gated on `awaitOnline()` — a bounded
    wait of the same 2 s, because the radio comes back several seconds after `svc wifi enable`
    returns and an attempt fired into a dead network is an attempt thrown away. Group absent from
    the list → it dissolved (we were its last member) → `GroupEnded`. Attempts exhausted → the old
    ending, `ConnectionLost`. No background loop afterwards: once at `Idle`, we stay out until the
    user acts.
  - the player is **paused** for the whole of it and is never started by the rejoin; the group's
    answer to this member's `ready` is what resyncs it. A success says "Rejoined SyncPlay group".
  - `Rejoining` is deliberately not a kind of `InGroup`, because the server really does not have
    this session in the group: membership falls and rises, which is what re-mints the server-visible
    session of a downloaded file (`SyncPlayLocalSession`, key decision 9). A test collects the exact
    flow `PlayerSyncPlayBridge.membership` is built from and pins `false → true` on the rejoin, so
    a `StateFlow` conflating the two writes would fail rather than silently skip the mint.
  - two supporting changes: the sign-out watcher moved from the group session to the controller's
    own scope (a rejoin cancels the session scope, and a sign-out mid-rejoin has to be able to abort
    it), and `enterGroup` re-sends `setIgnoreWait(true)` when the rejoin lands with no player
    attached, because the new server session knows nothing of the old one's ignore-wait.
- **Reason:** user decision, 2026-07-31. On Jellyfin 10.11 a websocket drop is fatal to the
  membership and to nothing else: `SessionManager` raises `SessionEnded`,
  `SyncPlayManager.OnSessionEnded` calls `LeaveGroup` on this client's behalf, and the next REST
  call arrives on a fresh session that belongs to no group (verified against
  `Emby.Server.Implementations/SyncPlay/SyncPlayManager.cs`, release-10.11.z). So a two-second Wi-Fi
  blip that the client survives — the grace window already keeps the group locally — still ended the
  group *on the server*, and the honest-but-useless answer was "Left SyncPlay — connection lost"
  followed by the user opening the Groups screen and rejoining by hand, every time. The bounds are
  what keeps decision 10's spirit: the client never quietly plays on out of step, never retries for
  ever, and never re-enters a group anybody meant to leave.
- **Deltas from the request, and why:**
  1. **`confirmLoss()` rejoins instead of ending the group.** The request scoped the trigger to
     "membership turns out to be lost server-side" (a `NotInGroup` or a `403` after recovery) and
     left `confirmLoss` alone. The first device run showed that path is unreachable on this
     hardware: `svc wifi disable; sleep 3; svc wifi enable` costs **~5.0 s** of reported-offline
     once association, DHCP and the reachability probe are counted (offline at 06:25:45.2, grace
     expired at 06:25:50.2, server reachable again at 06:25:53.1), so the grace window expires
     before anything has the chance to discover the removal and the user gets the very
     "Left SyncPlay — connection lost" the decision exists to remove. Routing `confirmLoss` through
     the rejoin costs nothing when the connection really has gone — the player is frozen from the
     same instant, every attempt is gated on being online, and the ending is the same message a few
     seconds later — and it is what makes the feature work on the device. Three existing loss tests
     were updated to the new spec accordingly (they now model a dead connection by failing
     `getGroups` too, and assert "frozen at once, given up on after the attempts").
  2. **`GroupGone` is definitive** rather than routed through an attempt — the id a rejoin would ask
     for is the one the server has just said does not exist.
  3. A `403` on the first call after a blip is honoured as specified, though on 10.11 the server's
     actual answer is a `SyncPlayNotInGroupUpdate` on the websocket (the SyncPlay REST endpoints
     return 204 whether or not the session is in a group), and the ping loop's five-second cadence
     is what discovers it when nothing else is happening.

## 2026-07-31 — *Play for group* sends an episode with the rest of its series
- **Scope:** `core/common/.../syncplay/SyncPlaySession.kt`, `player/.../syncplay/ControllerSyncPlaySession.kt`,
  `feature/detail/.../ItemDetailViewModel.kt`, `data/.../JellyfinRepository.kt` (+ online/offline/delegating
  implementations), `core/database/.../dao/ItemDao.kt`
- **Plan said:** `docs/notes/syncplay-m11-plan.md` Phase 4 specifies *Play for group* as "set the group queue to
  **this item**" — `SetNewQueue` with a one-entry playlist and the item's resume position.
- **Done instead:** `SyncPlaySession.playForGroup` now takes `itemIds: List<String>`, and the detail screen expands
  an **episode** into that episode plus every following episode of its series (`getSeriesEpisodes`, a new
  season-spanning repository read) before sending. Movies, and anything else, still send exactly one id. A failed
  lookup, or an episode absent from its own series listing, falls back to the lone id.
- **Reason:** A one-entry queue holding an episode makes the real jellyfin-web client throw the update away, so
  *Play for group* never started playback for anyone on web — reproduced live today with jellyfin-web 10.11 and
  captured from its console:
  `SyncPlay updatePlayQueue: TypeError: Cannot read properties of undefined (reading 'PlaylistItemId')`.
  The mechanism, read out of `jellyfin-web` `release-10.11.z`: `QueueCore.onPlayQueueUpdate` passes the group's
  playlist through `Helper.translateItemsForPlayback`, whose
  `else if (firstItem.Type === 'Episode' && items.length === 1)` branch replaces a single episode with that episode
  plus every later one of the series whenever `EnableNextEpisodeAutoPlay` is set — the default. It then runs
  `for (let i = 0; i < items.length; i++) items[i].PlaylistItemId = playQueueUpdate.Playlist[i].PlaylistItemId`,
  indexing the **server's** playlist by the **expanded** length; with one entry sent, `Playlist[1]` is `undefined`,
  the promise rejects, `startPlayback()` is never reached, and the user gets *"couldn't play the media"*.
  jellyfin-web never trips this against itself because it expands *before* it calls `SetNewQueue` — verified in the
  same session: one episode clicked in web arrived at this app as a ~100-entry playlist. The counter-case was
  verified too — a single-item queue holding a **movie** completes the handshake on web (`Ready` → `Unpause` →
  `Playing`), so the defect is specific to a lone episode that has successors, and the fix is scoped to exactly that.
- **Why match web rather than treat it as their bug:** the failure is in a client we cannot patch and that the user
  is running today, the shape we now send is the one the reference client itself produces for the same gesture, and
  the resulting behaviour — a group that rolls on into the next episode — is what SyncPlay viewers expect anyway.
  A season-scoped expansion was rejected: it would still send a single entry for the last episode of a season, and
  web expands across seasons, so the mismatch would survive at exactly the boundary.
- **Note on the seam:** `playForGroup` deliberately has no `startIndex` — callers pass a list that already begins at
  the item the group should play, so the playing position is always 0.

## 2026-07-31 — a group with no playback holds a `specialUse` foreground service
- **Scope:** `player/src/main/AndroidManifest.xml`, `player/.../syncplay/presence/` (new package:
  `SyncPlayPresenceService`, `SyncPlayPresenceCoordinator`, `SyncPlayGroupPresence`,
  `SyncPlayPresenceNotificationReceiver`), `player/.../session/PlaybackServiceState.kt`,
  `app/.../JellyboostApplication.kt`, `gradle/libs.versions.toml`, `player/build.gradle.kts`
- **Plan said:** `docs/PLAN.md` gives `:player` exactly one service — `PlaybackService`, the Media3
  `MediaSessionService` that keeps *playback* alive in the background. `docs/notes/syncplay-m11-plan.md`
  key decision 5 says membership outlives the player screen, but names no mechanism for keeping the
  process's network alive when there is no player at all.
- **Done instead:** while `SyncPlayController` is in `Joining`/`InGroup`/`Rejoining` **and**
  `PlaybackService` is not running, the app holds a second, lightweight foreground service —
  `SyncPlayPresenceService`, `android:foregroundServiceType="specialUse"` — showing an ongoing
  notification ("In a SyncPlay group / Waiting for the group") with a **Leave** action. It is released
  the moment playback takes over, the state returns to `Idle`, or the user signs out.
- **Reason:** the confirmed device failure. On the test tablet (the OEM ROM, Android 16) backgrounding
  the app *without* playback cuts its network within ~40 s: the ping loop starts failing, three failures
  confirm a loss, the rejoin cannot reach the server either, the client gives up — and because the app
  was the group's only member the **server disposes the group**. The user's primary usage is this app and
  jellyfin-web side by side on the same tablet, so the app is backgrounded exactly when the group matters
  most. A foreground service is the only thing Android offers that keeps a process's network up while it
  is not on screen; `PlaybackService` already proves the mechanism works here, it just does not run when
  nothing is playing.
- **Why `specialUse` and not the alternatives** (targetSdk 36):
  - **`mediaPlayback`** — the tempting one, since `:player` already holds the permission and Media3 uses it.
    Rejected as dishonest: this service exists *because* nothing is playing. The platform would accept it,
    but the type is defined as "continuing playback when the app is in the background", and a media FGS
    with no `MediaSession` and no audio is exactly the misuse Play policy names. It would also collide
    conceptually with the real media FGS the two states hand over between.
  - **`connectedDevice`** — from API 34 the platform *requires* one of a fixed permission set
    (`BLUETOOTH_CONNECT`, `NFC`, `CHANGE_NETWORK_STATE`, `UWB_RANGING`, …) that this app neither holds nor
    wants, and there is no external device involved: the peer is a server over the ordinary network.
  - **`dataSync`** — deprecated in Android 15 and capped at 6 hours per 24 on targetSdk 35+, after which
    the system stops the service. A watch-party evening can outrun that, and the whole point of the change
    is durability, so it fails the "durable" half of the test. (`:data:downloads` still uses `dataSync`
    legitimately — a transfer *is* a data sync, and it is short.)
  - **`specialUse`** — the honest description: keeping a real-time group-membership session alive is not
    any of the enumerated categories. It carries no runtime timeout, and the cost is a declaration —
    `FOREGROUND_SERVICE_SPECIAL_USE` plus the `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` `<property>` the platform
    asks of API 34+ — which is a statement of intent rather than a workaround. The Play Console
    justification that would accompany it does not apply: this client is built and installed directly.
  - Network access is identical whichever type is chosen — the exemption comes from being a foreground
    service at all — so the choice is purely one of honesty and longevity.
- **Device finding, folded in:** the service promotes itself in `onCreate`, not in `onStartCommand`, and the
  coordinator only acts on a demand that has held for `DEMAND_SETTLE_MS` (400 ms). The first device run
  crashed the process with `ForegroundServiceDidNotStartInTimeException`: a foreground re-check raised the
  demand, found its group dissolved 250 ms later, and the `stopService` beat the service's own
  `startForeground` — which the platform treats as a missed deadline and kills the app for. Promoting in
  `onCreate` closes the deadline however fast the demand is withdrawn; the debounce stops the notification
  flashing up for a quarter of a second in the first place.
- **Residual risk, accepted:** the OEM ROM's own aggressive process management may still kill the service; the
  foreground-resume re-check below is the net for that, and for process death (which loses the singleton
  and its memory entirely — out of scope, and the service is `START_NOT_STICKY` so the system does not
  resurrect a notification with nothing behind it).
- **Seams:** `PlaybackServiceState` (a `@Singleton` `StateFlow<Boolean>` written by `PlaybackService`'s
  `onCreate`/`onDestroy`) is how the presence service learns that playback has taken over;
  `syncPlayPresenceDemanded(state, playbackRunning)` is a pure function so the whole start/stop rule is
  unit-tested without the framework. The coordinator is started from `JellyboostApplication.onCreate`,
  the same seam `userDataSyncTrigger` and `downloadedMetadataRefresher` already use, because it has to run
  whether or not any screen is showing.

## 2026-07-31 — an involuntarily lost membership is remembered past `Idle`, and retried on foreground
- **Scope:** `player/.../syncplay/SyncPlayController.kt`, `player/.../syncplay/time/SyncPlayPinger.kt`,
  `player/.../syncplay/presence/SyncPlayPresenceCoordinator.kt`
- **Plan said:** the auto-rejoin entry above ("2026-07-31 — a membership the server drops is taken back")
  scopes the memory to "for as long as membership is not given up deliberately", and ends the story at
  `teardown` to `Idle` after `REJOIN_MAX_ATTEMPTS`: *"There is no background retry loop after that — once
  out, we stay out until the user acts."*
- **Done instead:** the group identity now **survives** that teardown, in a new `lostMembership` memory
  that `teardown` deliberately does not clear, bounded by `FOREGROUND_REJOIN_WINDOW_MS` (10 minutes) from
  the moment of the loss. Returning the app to the foreground (`ProcessLifecycleOwner`, `ON_START`) with
  the controller at `Idle` and a memory still inside the window runs the ordinary rejoin flow once —
  list, join, handshake, and the `pendingQueue`-derived launch request that opens a player if the group
  has moved on. The memory is cleared by every intentional exit (`leaveGroup`, sign-out,
  `GroupGone`/`RemovedFromGroup`/`LibraryAccessDenied`), by entering any group, and by the window expiring.
- **Reason:** the same device failure seen from the other end. Once the background kick has happened, the
  controller sits at `Idle` for ever while the group is still there and the user is still watching it in
  web — the app *knew* which group it was and threw that away at the moment it could no longer act on it.
  "Once out, we stay out until the user acts" is kept in spirit: returning to the app **is** the user
  acting, it is the only moment a rejoin can succeed after an OEM network cut, and it happens exactly once
  per foreground rather than as a background loop.
- **Deltas worth naming:**
  1. **The foreground attempt is silent.** `runRejoinAttempts(quiet = true)` emits no `ConnectionLost` and
     no `GroupEnded` — a failed or dissolved re-check must not put a message on screen every time the user
     opens the app. A *successful* one still says `Rejoined`, because that is news. A dissolved group
     clears the memory; a failed attempt keeps it, so the next foreground may retry inside the window.
  2. **The window is measured on the device clock** (`Clock`, newly injected into the controller) rather
     than `SyncPlayTimeSync.serverNow()`, because `teardown` calls `timeSync.reset()` between the write and
     the read and a discarded offset would move the deadline.
  3. **The loss instant is not refreshed** by a failed foreground retry (`rememberLoss` keeps the first
     one for the same group id), so the 10 minutes are counted from the loss and cannot be walked forward
     indefinitely by repeated foregrounding.
  4. **`SyncPlayPinger.sampleNow()`** (a conflated wake channel that short-circuits the cadence delay) is
     fired on foreground while `InGroup`, so a connection that died unnoticed in the background starts its
     three-failure streak immediately instead of up to five seconds later.
- **Why `ProcessLifecycleOwner` and not a Compose `ON_RESUME` hook in `AppScaffold`:** the controller is a
  `@Singleton` that deliberately outlives every screen, and the state it is recovering exists while no
  scaffold is composed at all (backgrounded, player closed, group lost). A process-level observer is the
  same altitude as the thing it drives; a composable hook would also fire on rotation and on every
  navigation-driven recomposition of the scaffold. It costs one new dependency,
  `androidx.lifecycle:lifecycle-process`, added to the version catalog.

## 2026-07-31 — a paused group that sends no command pauses this member (the pause net)
- **Scope:** `player/.../syncplay/SyncPlayState.kt` (`InGroup.groupState`),
  `player/.../syncplay/SyncPlayController.kt` (`armPauseNet`, `pauseToGroup`, `setGroupState`,
  `onGroupStateChanged`), `SyncPlayControllerTest` (+ the `InGroup` fixtures in five other test files).
- **Plan said:** in-group transport never acts locally — the server's rebroadcast `SendCommand` is what
  moves this player (key decision 11). The one exception logged so far is the self-sync net above, which
  covers the *play* direction only.
- **Done instead:** the group's own state is now carried in `SyncPlayState.InGroup.groupState`, seeded at
  group entry and updated by every `StateChanged`; a `groupState` of `Paused` arms a
  `PAUSE_NET_TIMEOUT_MS` = 3 s timer, and if it fires with no command applied in the meantime and the
  player still running, this member pauses itself. Any applied command, a `StateChanged(Playing)` and
  teardown all disarm it. Two smaller fixes ride with it: the WAITING hold now asks the *player* whether
  it is running instead of reading the member phase, and a state change out of `Playing` cancels the
  self-sync job structurally rather than relying on `groupPlayingAnchor` being null.
- **Reason:** the device report (`syncplay-bugreport.md`, 2026-07-31): "Pause from browser: app continues
  playing", after which nothing ever recovers — the phase goes to `Paused` on the group's state update,
  which is also the phase the drift monitor refuses to run in, so the member free-runs with no measurement
  and no net for the rest of the session. It is the same missing `SendCommand` as B3, in the direction
  that has no floor under it.
- **Why it is a smaller exception than the play net:** the pause net *only pauses*. It never seeks, never
  plays, and reports nothing, so firing it at a player that is already stopped costs exactly nothing —
  which is what lets it be armed from the group's state alone (including a group found already paused at
  join) instead of from proof that this member is out of step. For the same reason it is deliberately
  **not** gated on an attached host, unlike the play net: pausing a detached background player that the
  group has paused is right, where starting one would be sound from nowhere.
- **Why `groupState` and not the phase:** the member phase is precisely the value a lost command
  falsifies — `Paused` over a player that is still playing is the bug — so a net measured against it
  would be measured against the lie. The group's state is the server's own broadcast, and it is a public
  `val` because a later phase surfaces it through the player UI bridge.

## 2026-07-31 — SyncPlay hygiene: an honest anchor, honest reports, a detach that keeps the group's reach, and a warm clock
- **Scope:** `player/.../syncplay/SyncPlayController.kt` (`inferredGroupAnchor`, `detachHost`,
  `reportReady`, `reportedIsPlaying`, `warmClock`/`performJoin`, `onHostBuffering`, `reconcile`,
  `onSameSlotUpdate`, `onPlayerReady`, `oweReady`, `renegotiate`),
  `player/.../syncplay/time/SyncPlayPinger.kt` (`sampleClock`), `SyncPlayCommandScheduler` KDoc,
  `SyncPlayControllerTest`, `docs/features/syncplay.md`.
- **Plan said:** M11 key decision 1 / DECISIONS.md 2026-07-30 — *"on host detach send
  `syncPlaySetIgnoreWait(true)` so a backgrounded member never gates the group"*, which the
  implementation had grown into "detach also cancels the command scheduler and forces the member
  phase to `Paused`". `docs/features/syncplay.md` documented the ignore-wait half of it.
- **Done instead:** four hygiene fixes, all of them in the direction of telling the truth.
  1. **The inferred group anchor carries the queue's own instant.** `inferredGroupAnchor()` paired
     `startPositionTicks` with `timeSync.serverNow()`; it now pairs it with `queue.lastUpdate`, which
     is when that position was actually true.
  2. **`buffering`/`ready` reports carry the player's real `isPlaying`.** All four call sites
     hardcoded `false`; they now read the host's snapshot where one is attached and the shared
     player otherwise (`reportedIsPlaying`).
  3. **`detachHost` no longer cancels the scheduler nor forces the phase.** Only `teardown` and
     `standDown` cancel now. Everything else detach did — clearing `loadedPlaylistItemId` and
     `skippedSlots`, sending `setIgnoreWait(true)` — is unchanged.
  4. **The clock is measured before the join call.** `performJoin` takes one `GET /GetUtcTime`
     sample (`SyncPlayPinger.sampleClock`, split out of `sampleOnce` because it is the half that
     needs no group — `POST /SyncPlay/Ping` from a session in no group is answered `NotInGroup`).
     A failure is logged and the join carries on.
- **Reason:** `syncplay-bugreport.md`, browser-initiated resume: *"app resumes after a few seconds,
  keeping a desynchronization of a few seconds initially, somehow growing from there"*.
  - (1) is the "few seconds initially": `startPositionTicks` was true at `lastUpdate`, so pairing it
    with *now* claims the group has not moved since. `selfSyncToGroup` then seeks short by exactly
    the age of the queue update, and the drift monitor — handed the same anchor as
    `SyncPlayPhase.Playing`'s — spends the rest of the session defending that short timeline instead
    of closing the gap. That is the "growing from there".
  - (2) is what the *server* schedules from. `WaitingGroupState.HandleRequest(ReadyGroupRequest)`
    extrapolates the reported position over the round trip only `if (request.IsPlaying)`, and the
    delay it computes from the result is what the group's next unpause is scheduled with. A member
    that always says `false` makes the group schedule around a client it believes is parked.
    jellyfin-web sends `!player.paused()` here.
  - (3) is the free-running background member. `PlaybackService` keeps the shared ExoPlayer alive
    across leaving the player screen, so cancelling the scheduler left the group's commands landing
    nowhere, and forcing the phase to `Paused` took the drift monitor (which runs in `Playing` only)
    down with it — a detached member played on with nothing measuring anything and nothing able to
    stop it. The `setIgnoreWait(true)` that key decision 1 is actually about is untouched: the group
    still stops *waiting* on a member with no screen; it just keeps *reaching* it.
  - (4) `SyncPlayTimeSync.offset` is `Duration.ZERO` until a sample records one, and the pinger only
    starts in `enterGroup` — so the first `SendCommand`, which can arrive the instant the join
    returns, was converted to local time against an assumed offset.
- **Re-attach after (3):** `attachHost` reconciles from the queue, and since commit 87312aa the
  scheduler forgets a *never-applied* pending command on `cancel()` while remembering the applied
  one. With `cancel()` gone from detach, both memories now survive a detach — and neither can replay
  anything. `lastApplied` is only ever consulted to make a **repeat** of the identical command a
  no-op, so keeping it can only *suppress* work, never cause it; and suppressing it is right,
  because the player never left the state that command put it in (it was the same ExoPlayer
  throughout). The applied-side dedupe is exactly what absorbs the server's "client got lost,
  sending current state" re-send that our re-attach `ready` earns. A pending command surviving the
  detach is the fix itself, not a hazard: it belongs to the timeline the player is still on. And a
  re-attach that has to *reload* (the group moved on while we were detached) gets a fresh
  `playlistItemId`/`when` from the server's re-handshake, so it is a different identity and applies
  normally. The staleness guard is unaffected — it only ever drops commands emitted *before* the
  newest known one, which is the direction the group's timeline never goes.
- **Known consequence of (2), recorded deliberately:** the 2026-07-31 self-sync entry above ruled
  out the broadcast filter as a cause of the missing unpause *because* "this client always says
  `IsPlaying = false`". That is no longer true. In `WaitingGroupState`, a ready-with-`IsPlaying=true`
  from a member more than `2 × highestPing` behind is answered with
  `SyncPlayBroadcastType.AllExceptCurrentSession` — the group is told to resume when we catch up,
  and we are deliberately sent nothing, because a client that is already playing will get there by
  playing. That is the protocol working as designed for a member that really is running, and the
  self-sync net (3 s, `SELF_SYNC_TIMEOUT_MS`) is the floor under it if it ever is not.
- **Amended 2026-07-31, same day — (2) is withdrawn for the `ready` report: a member reporting
  `ready` is *parked* first, and reports `isPlaying = false`.** The "known consequence" above turned
  out to be the bug, not a footnote. `WaitingGroupState.cs`:484-498 (server 10.11), resuming a group:
  when the reporting session's computed delay exceeds `2 × highestPing` **and `request.IsPlaying` is
  true**, the unpause goes out as `SyncPlayBroadcastType.AllExceptCurrentSession` — the reporter is
  sent nothing at all. Only `IsPlaying == false` widens the filter to `AllGroup`. jellyfin-web never
  meets this because it pauses before reporting ready, so the honest-reports change put us on a path
  no other client takes. Several of ours report `ready` from a genuinely running player — the
  post-seek rebuffer settle, the adopt path, the connectivity re-negotiation — and on device (second
  DoD run, 2026-07-31) that was an app-initiated seek leaving this member stuck under "Waiting for
  group" until somebody else resumed, and an app-initiated resume desyncing further and further
  (the self-sync net fired on the coarse inferred anchor, because the real unpause never arrived).
  - **Done instead:** `SyncPlayController.reportReady` — the single choke point every ready report
    already went through — now calls `parkForReady()` on the main dispatcher before the call: it
    reads the host's snapshot (the shared player's when detached), and if the player is running it
    logs *"Parking the player to report ready"* and pauses it. The report then carries
    `isPlaying = false`, which is both what the design says a ready member is
    (docs/notes/syncplay-m11-plan.md:49 — open-paused → buffering → ready → *the server's unpause
    starts playback*) and, now, the truth. The position reported is unchanged: where the player is
    parked. `reportedIsPlaying` survives for the **buffering** reports only, which keep the honest
    value from (2) — the server's buffering handling uses it benignly.
  - **Idempotent by construction:** the park is a no-op on a player that is already stopped, which
    is what lets it coexist with the two other things that pause this member — the pause net
    (`pauseToGroup`, itself gated on `snapshot().isPlaying`) and the WAITING hold (gated on
    `isPlayerRunning()`). After a park both simply find nothing to do.
  - **The self-sync net is unchanged and still the floor.** `reportReady` arms it exactly as before,
    after the park; a group that answers the ready with an unpause disarms it, and a group that
    answers with nothing has this member seek to the group anchor and play 3 s later. Parking makes
    that net *reachable* — the stranded case above is precisely where the member was left playing,
    which is the one state `selfSyncToGroup` refuses to correct.
  - **Tests:** `SyncPlayControllerTest` gains *a ready report parks a running player, and is
    reported from a stopped one* and *a ready report from an already stopped player touches
    nothing*. The two assertions from (2) that pinned a `ready` carrying `isPlaying = true` are
    rewritten to the new contract (the adoption test now asserts `false`, and *buffering and ready
    reports say what the player is really doing* is narrowed to *buffering reports say what the
    player is really doing*) — a deliberate semantic change recorded here, not a weakened test: the
    buffering half it pinned is untouched and still asserted in both directions.
- **Also 2026-07-31 — diagnostics, no behaviour change:** `SyncPlayTimeSync.record` logs every clock
  sample (`offset ms / rtt ms → estimate ms`), and `SyncPlayCommandScheduler.apply` logs how many ms
  after its local instant a command actually ran. Between them, "whose clock was wrong" and "the
  command was late" stop being questions a device log cannot answer.

<!-- END -->

## 2026-07-31 — in a group, the ordinary Play button plays *for the group*; the separate "Play for group" button is gone (user decision)
- **Scope:** `feature/detail/.../ItemDetailViewModel.kt`, `.../ItemDetailUiState.kt`,
  `.../ItemDetailScreen.kt`, `.../ItemDetailHeader.kt`, `feature/detail/.../res/values/strings.xml`,
  `ItemDetailGroupActionsTest`; `player/.../ui/PlayerViewModel.kt` (session open);
  `player/.../syncplay/SyncPlayController.kt` (`reconcile`, the adoption branch),
  `PlayerSyncPlayTest`, `SyncPlayControllerTest`; `docs/features/syncplay.md`,
  `docs/features/item-detail.md`.
- **Plan said:** `docs/notes/syncplay-m11-plan.md`, Phase 4 — *"`feature/detail` 'Play for
  group'/'Add to group queue'/'Play next' when a group is active"* — implemented (DECISIONS.md
  2026-07-30, M11 Phase 4) as three buttons *beside* an unchanged Play button, with the rationale
  recorded in `ItemDetailHeader.GroupActionButtons`: *"They join the Play button rather than replace
  it: being in a group does not stop someone watching something on their own, and a Play button that
  silently changed meaning would be the worst of both."* That solo escape hatch is what is
  superseded here.
- **Done instead:** three changes, one rule — **in a group, everything this page does is done as a
  group.**
  1. **Every play entry point on the detail page routes through the group when there is one.** The
     header Play/Resume button and each episode row's play button now call
     `ItemDetailViewModel.onPlay(target)`, which — while `SyncPlaySession.activeGroup` is non-null
     and the target is a movie or an episode — calls `playForGroup` with the same series-tail
     expansion and the same resume `startPositionTicks` the old *Play for group* button used
     (DECISIONS.md 2026-07-31, "*Play for group* sends an episode with the rest of its series"), and
     **does not navigate**: the server's `PlayQueueUpdate` comes back through
     `SyncPlayController.launchRequests` and `JellyfinNavHost` opens the player. Solo, and for
     anything a group cannot play, it emits the same navigation it always did (a one-shot
     `playRequests` channel, the `:feature:auth` `LoginViewModel` pattern). The button labels itself
     *Play for &lt;group&gt;* / *Resume for &lt;group&gt;* so the changed meaning is on screen rather
     than implied, and the snackbar still says the ask went out.
  2. **`GroupAction.PLAY_FOR_GROUP` and its button are removed.** *Play next* and *Add to queue*
     stay: they are additive queue operations with no solo counterpart, so nothing about them is
     ambiguous once Play means "play for the group".
  3. **A session that opens into a group opens paused, and an adopted item owes a `ready`.**
     `PlayerViewModel`'s initial open is now `playWhenReady = sessionStore.playWhenReady &&
     !syncPlay.isInGroup`, and `SyncPlayController.reconcile`'s adoption branch (a fresh join, or a
     launch request, finding the host already on the right item) reports `buffering` and owes the
     `ready` through the existing `oweReady`/`SETTLED_READY_FALLBACK_MS` machinery instead of
     reporting `ready` immediately.
- **Reason:** `syncplay-bugreport.md`, app-initiated scenario: *"Press resume on a media in app: app
  starts playing, showing overlay 'Waiting for group'. Browser never react."* The normal Play path
  navigated straight to `Routes.Player`, and nothing on it ever sent the group a queue — only the
  separate *Play for group* button called `SetNewQueue` — so the group had no idea, and the member
  sat under the WAITING overlay for a handshake that could not complete. The user's decision on the
  fix (recorded verbatim): *"It should play for the group, we don't need the separate button — if we
  are in a group, we do everything as a group."* Two buttons that both say "play" and mean different
  things is the ambiguity the original rationale accepted in exchange for a solo escape hatch; in
  practice the escape hatch is *leave the group*, which is one tap away in the player and on the
  Groups screen, and the ambiguity cost the group every time.
  - (3) is what makes the launch-request route work end to end. Opening with `playWhenReady = true`
    started this member before the group had said anything — the very desync the documented
    open-paused → buffering → ready → server-unpause handshake exists to prevent (key decision 11) —
    and the adoption branch's immediate `ready` claimed a readiness for a player that was, at that
    exact moment, still preparing the item it had just been handed. Reporting `buffering` first is
    also what puts the group back into WAITING on our behalf, which is what earns the unpause that
    clears the overlay. The fallback is `SETTLED_READY_FALLBACK_MS` rather than `null` (the
    `loadItem` branch's choice) precisely because the player is *already* prepared here: it may have
    passed its readiness before the host was attached and would then never announce itself again,
    which would wedge the whole group.

<!-- END -->

## 2026-07-31 — SyncPlay does not use the SDK websocket: `OkHttpSyncPlaySocket` is our own lossless transport
- **Scope:** new `player/.../syncplay/socket/OkHttpSyncPlaySocket.kt` and its test;
  `player/.../syncplay/di/SyncPlayModule.kt` (binding + a dedicated `WebSocket.Factory`);
  `player/.../syncplay/socket/SdkSyncPlaySocket.kt` kept, now documented as the reference
  implementation of the bug. `SyncPlaySocket` (the seam), `SyncPlayController` and every existing
  SyncPlay test are unchanged.
- **Plan said:** `docs/PLAN.md`:110 — *"Full feature via SDK 1.8.12 (`syncPlayApi` + `timeSyncApi` +
  `SocketApi` websocket, no version bump)"* — and `docs/notes/syncplay-m11-plan.md`:7 —
  *"`apiClient.webSocket: SocketApi` with `subscribeSyncPlayCommands(...)` /
  `subscribe<SyncPlayGroupUpdateMessage>()`, **reconnect + keep-alive built in**"*. This extends the
  M11 Phase 1 record of SDK surface deltas (DECISIONS.md 2026-07-30, item 6), which took the SDK's
  socket lifecycle as given.
- **Done instead:** SyncPlay opens its **own** OkHttp websocket to `/socket`, behind the unchanged
  `SyncPlaySocket` seam. The SDK's `SocketApi` is no longer used for SyncPlay.
  - **The bug (jellyfin-sdk-kotlin 1.8.12, and master as of 2026-07-31): the SDK's socket drops
    messages by design.** `SocketConnection.state` is a **`StateFlow`** (`SocketConnection.kt`) whose
    values include *received messages*: `OkHttpSocketConnection.kt`:39-43 does
    `onMessage → _state.value = SocketConnectionState.Message(text)`. `DefaultSocketApi.messages`
    then decodes JSON in a `.map` over that state flow. A `StateFlow` is **conflated**: any two
    frames that arrive faster than the decode of the first, lose the first — and two *identical*
    consecutive frames are dropped outright by `StateFlow`'s equality check.
  - **Why it lands on SyncPlay specifically:** the server sends every transport action as a
    back-to-back **pair** — `SendCommand` then `GroupStateUpdate`, ~2 ms apart. The pair is exactly
    the race above, and the frame that loses is the first one: the command. Device evidence
    (logcat run 3, 2026-07-31): repeated `StateChanged` arrivals with no accompanying command, and
    **zero** command frames in the last minute of a session in which group updates kept flowing —
    the member sat still while the rest of the group played.
  - **The transport.** `OkHttpSyncPlaySocket` builds the URL from the same `ApiClient` the SDK impl
    used (`api.createUrl("/socket")`) and authenticates with the SDK's own public
    `AuthorizationHeaderBuilder.buildHeader(clientName, clientVersion, deviceId, deviceName,
    accessToken)` — same device id and same token, so the server attaches this socket to the *same*
    session and SyncPlay messages are addressed to us. `onMessage` does one thing: `trySend` the raw
    text into an **unbounded** `Channel<String>`. No decoding, no conflation, nothing slow on
    OkHttp's reader thread. A consumer coroutine decodes with the SDK's public
    `ApiSerializer.decodeSocketMessage` and routes: `SyncPlayCommandMessage` → `commands`,
    `SyncPlayGroupUpdateMessage` → `groupUpdates`, `ForceKeepAliveMessage` → a keep-alive ticker
    that replies with `InboundKeepAliveMessage` every *timeout/2* (what `DefaultSocketApi`
    did for us), everything else ignored. The DTO mapping is the existing
    `SyncPlayDtoMapping`/`SyncPlayEnumMapping` — unchanged and still the only time boundary.
  - **Lifecycle is identical to the seam's existing contract** (no `connect()`/`disconnect()`):
    `groupUpdates`/`commands` are cold, one shared connection opens on the first collector and
    closes when the last one goes (`shareIn` + `WhileSubscribed`, in place of the SDK's subscriber
    reference counting), so "connected only while in a group" still holds. `connectionState` is the
    same hot `Disconnected(error?)`/`Connecting`/`Connected`, now backed by our own connection, so
    `awaitSocketReady` and `watchSocket` work unchanged. Reconnect is 1 s → 2 s → 4 s → capped 10 s,
    reset once a connection opens, and — as with the SDK — the *streams never end* while a collector
    is attached, which is what keeps `collectStream`'s "a finished stream is a confirmed loss" rule
    meaning what it meant. Nothing is re-sent on reconnect: SyncPlay needs no subscription message,
    the server pushes to group members unconditionally.
  - **Diagnostics.** Every SyncPlay frame is logged at `Timber.d` (type, and `when`/`emittedAt` for
    commands) and every decode failure at `Timber.w` with the frame's raw `MessageType`. The field
    evidence for this bug was the *absence* of log lines; the replacement says what it received.
  - **Credentials.** Credentials are read from the `ApiClient` on **every** connection attempt, so a
    server switch or a re-issued token is picked up by the next reconnect. This matches the SDK,
    which recomputes its `SocketCredentials` per connect; the SDK's `notifyApiClientUpdate()` —
    which forces an immediate reconnect on a credentials change — was never called anywhere in this
    app, so no behaviour is lost. Gap recorded rather than fixed: neither implementation drops a
    *live* socket when the token changes underneath it; in practice a server switch ends the group.
  - **`SdkSyncPlaySocket` stays in the tree**, unbound, with its tests, documented as the reference
    implementation of the defect. It is what a future SDK bump has to be re-verified against.
- **Reason:** the plan's "reconnect + keep-alive built in" was an argument for using the SDK socket,
  written before the conflation was known; it is not worth a systematically lost transport command.
  Keeping the seam means the change is confined to one class plus one Hilt binding — the controller,
  the mappers and every existing test are untouched — and the alternative (patching the SDK, or
  pinning a fork) costs more and ships later. The SDK socket remains correct for anything that only
  cares about the *latest* state; SyncPlay cares about every frame.

## 2026-07-31 — SyncPlay: both safety nets ask the server to repeat itself before guessing
- **Scope:** `player/.../syncplay/SyncPlayController.kt` (`armSelfSync`, `armPauseNet`,
  `elicitRepeat`, `elicitUnpauseRepeat`, `elicitPauseRepeat`, `NetStage`,
  `COMMAND_REPEAT_TIMEOUT_MS`), `SyncPlayControllerTest`, `docs/features/syncplay.md`.
- **Plan said:** the two safety nets logged above — the self-sync net (2026-07-31, "a completed
  handshake that hears nothing syncs itself") and the pause net (2026-07-31, "a paused group that
  sends no command pauses this member") — act **locally** when their 3 s window expires: seek to the
  group's inferred position and play, or pause. Both were logged as bounded exceptions to key
  decision 11 ("nothing this client does moves this client's player").
- **Done instead:** each net now has two stages. At the existing 3 s timeout it sends the *matching
  redundant group request* — `requestUnpause()` for the self-sync net, `requestPause()` for the pause
  net, through the ordinary `request { }` helper — logs it (`"...asking the server to repeat
  itself"`) and re-arms itself once for a second window of `COMMAND_REPEAT_TIMEOUT_MS` = 2 s. Only
  when that window expires with still no command applied does the old local behaviour run, unchanged.
  Every existing disarm condition covers both stages, because the re-armed net is the same job field
  (`selfSyncJob` / `pauseNetJob`) that `onCommandApplied`, the opposite `StateChanged`, `teardown`
  and `standDown` already cancel.
- **Reason:** the server has a protocol-native recovery for a lost `SendCommand` and we were not
  using it. A group request that asks for the state the group is *already in* is read as a member
  that lost the thread and is answered by re-sending the current command **to that session alone**,
  verbatim: `PausedGroupState.HandleRequest(PauseGroupRequest)` with `prevState == Paused`
  (`PausedGroupState.cs`:88-93, *"Client got lost, sending current state"*) and
  `PlayingGroupState.HandleRequest(UnpauseGroupRequest)` with `prevState == Playing`
  (`PlayingGroupState.cs`:80-86). The scheduler applies a re-sent command that never applied locally
  (its applied-once guard remembers only what actually reached the player, DECISIONS.md 2026-07-31),
  so the repeat lands and the ordinary command path — exact `When`, exact `PositionTicks`, anchor,
  phase, drift monitor — does the rest.
  The local nets are the weaker recovery and device run 3 (2026-07-31) showed why: their inferred
  anchor comes from the queue's `startPositionTicks`/`lastUpdate`, which goes stale the moment the
  group pauses and resumes without publishing a queue, so the self-sync landed seconds off and the
  desync compounded across cycles. The elicited command carries the group's own timeline instead.
  (The transport-level cause — the SDK websocket conflating `SendCommand` frames away while
  `GroupStateUpdate` frames arrive — is being fixed separately; this is the client-side floor under
  it, and it is worth having whatever the transport does.)
- **Loop guards, because a request that produces a command that produces a request is a storm:**
  1. **One elicit per episode.** The stage is carried by the re-arm (`NetStage.Elicit` →
     `NetStage.Fallback`) rather than remembered in a field, so the second window can only fall
     through to the local action. A fresh `StateChanged` or `ready` is a new episode and gets its own
     single ask.
  2. **Only where the group is still what the net was armed for.** `elicitRepeat` compares
     `SyncPlayState.InGroup.groupState` against `Playing` / `Paused` at *fire* time. An
     `UnpauseGroupRequest` sent to a group that has moved to WAITING would not be a repeat — it would
     be this member starting everyone — so a mismatch falls straight through to the local fallback.
  3. **Only where the local stage would have acted anyway.** The self-sync net does not ask while
     this member's phase is already `Playing`, and the pause net does not ask while the player is
     already stopped. Without these, a `StateChanged` that merely trails its own applied command
     would cost a request every time the two arrived in that order.
  4. A failed ask changes nothing: it is fire-and-forget with a logged failure, and stage two fires
     on schedule.
- **Cost when the server does not answer:** the local fallback now fires at 5 s rather than 3 s.
  Accepted deliberately — landing on the group's real position two seconds later is better than
  landing seconds off the group's real position on time, and the elicit is what makes the difference.
- **Why this is *less* of an exception to key decision 11, not more:** the first stage is a request
  to the server like every other intent, and the player still moves only when a command arrives. The
  local stage that remains is exactly the exception already logged, now reached only after the
  protocol's own recovery has been tried and has failed.

## 2026-07-31 — SyncPlay: applied-command memory is scoped to the player's continuity

- **Scope:** `SyncPlayCommandScheduler.forgetApplied()`, called from `SyncPlayController` at the
  three places the player's continuity breaks while the group's timeline does not:
  `onHostBuffering` (track/quality/decoder rebuild), `reconcile`'s load branch (a new slot), and
  `renegotiate` (connectivity blip).
- **Plan said:** the applied-repeat dedupe is permanent for the session (B1/B2 storm guard;
  re-affirmed in the 87312aa redesign, which scoped forgetting to `cancel()` = teardown only).
- **Done instead:** the *applied* half of the memory alone is dropped when the player is rebuilt or
  the timeline's delivery is known to have gapped. The pending slot and the staleness floor survive.
- **Reason:** "applied" describes the player, not the scheduler. Device evidence (run 3 follow-up,
  2026-07-31 11:16 logcat): a track change at 6:35 re-ran the buffering→ready handshake; the server
  answered with the standing Unpause verbatim (same `when`, fresh `emittedAt` — its documented
  "client got lost" recovery); the dedupe logged "Ignoring a repeated SyncPlay Unpause"; the blind
  fallback then seeked to a stale-queue guess of 27:27. The storm guard loses nothing: within one
  continuous playback the repeat is still dropped, and a re-send after a rebuild re-applies a state
  the player genuinely is not in.

## 2026-07-31 — SyncPlay: a pause-to-playing transition anchors on the parked player first

- **Scope:** `SyncPlayController.onGroupStateChanged` / new `parkedPlayerAnchor()`.
- **Plan said:** the coarse anchor for the self-sync fallback is inferred from the queue
  (`startPositionTicks` at `lastUpdate` — itself amended earlier today).
- **Done instead:** when the group leaves `Paused` for `Playing`, the anchor is read off this
  member's own parked player (`snapshot.positionMs` at `serverNow()`), falling back to the queue
  only when nothing is loaded or the player is (wrongly) still running. Any other transition —
  including a fresh join into a playing group, where the member has no in-step position — keeps the
  queue inference, which the `a self-sync measures from the instant…` test pins.
- **Reason:** a group resumes from the position it froze at, and every pause path parks this member
  exactly there; the queue's reading goes stale the moment a pause/resume happens without a queue
  update. Device run 3: a seek to 6:03 + a lost resume command turned into a fallback seek to 23:17,
  computed off a seventeen-minute-old queue.

## 2026-07-31 — Offline multi-track Phase 2: all audio tracks, via /Videos fetch + local strip

- **Scope:** `:data:downloads` (planner, url factory, queue, new Transformer strip stage,
  offline surface), `:player` (LocalPlaybackResolver, PlaybackMediaItemSpec, ExoPlayerHandle,
  TrackSelectionController), `:core:common` (`DownloadFileType.AUDIO`); design study
  `docs/notes/offline-multitrack-design.md` Phase 2.
- **Plan said:** `docs/PLAN.md:7` scopes v1 without transcoded downloads (already diverged —
  see the download-quality entries); the Phase 2 design study specified fetching each extra
  track as `/Audio/{itemId}/stream.mka?audioStreamIndex=N…` and flagged that endpoint as its
  one load-bearing unverified assumption. STATUS.md carried Phase 2 as "awaiting user design
  decision".
- **Done instead:** Phase 2 is implemented (user decision 2026-07-31), with an amended fetch:
  1. **`/Audio` is unusable** — on 10.11 the server hard-codes the stream index to null for
     non-video requests (`EncodingHelper.AttachMediaSourceInfo`, release-10.11.z: video branch
     uses `videoRequest.AudioStreamIndex`, else `GetMediaStream(mediaStreams, null, Audio,
     true)`). Verified empirically on the dev server (item `e1a3302888b0d5fa1dfcc68a09a0208b`,
     requested idx 3 = eng, got the default French: decoded-audio cross-correlation 0.977 vs
     the original French track, 0.756 vs English; language tag `fre`).
  2. **Fetch via `/Videos/{id}/stream.mkv`** — which honors `audioStreamIndex` (verified:
     English, corr 0.983) — with minimal junk video (`videoCodec=h264&videoBitRate=50000&`
     `maxFramerate=4&maxHeight=144`, measured ~54× realtime server-side), then **strip the
     video locally** with a Media3 Transformer transmux (`setRemoveVideo(true)`, no re-encode)
     into the final `audio.<index>.<lang>.m4a` sidecar; the fetch mkv is deleted. The m4a has
     a complete moov, so sidecars need no Matroska seek repair; a failed strip fails only that
     non-essential file row.
  3. **MediaSource assembly moves into `ExoPlayerHandle`** — `MediaItem` has no audio analogue
     of `SubtitleConfiguration`, so the sidecar merge (`MergingMediaSource(adjustPeriodTimeOffsets
     = false, clipDurations = true, primary, audio…)`) can only be built where a
     `MediaSourceFactory` lives. Everything decidable stays in the pure spec (`audioSidecars`
     list; its order IS the merge-child order, ascending streamIndex); the handle performs only
     mechanical assembly, and the child-order↔Jellyfin-index mapping is pinned by
     `TrackSelectionControllerTest`.
  4. **Always on, no setting** (user decision) — every transcoded download fetches every audio
     language (~165 MB per extra 2-hour track, AAC stereo 192 kbps).
  5. **New downloads only** (user decision) — no retroactive audio top-up of finished rows; the
     existing `SubtitleSidecarTopUp` `type == SUBTITLE` filter is left as-is and pinned by test.
  6. **Sidecars + merge, not a local remux into one mkv** — Android has no Matroska muxer
     (Media3/MediaMuxer cannot; ffmpeg-kit retired Jan 2025); an ffmpeg-based remux remains a
     possible later optimization on the same fetch side.
- **Reason:** a transcoded download currently keeps exactly one audio language (the server maps
  one `audioStreamIndex` per transcode — the design study's "hard ceiling"), losing every other
  dub/VO offline. The user asked for all tracks; the amended fetch is the only track-accurate
  route the server offers, and the local strip keeps the on-disk and playback shape identical
  to the originally designed audio-only sidecar.

## 2026-07-31 — Audio sidecars fetch concurrently with the media file

- **Scope:** `data/downloads/.../engine/DownloadQueue.kt` transfer loop (+ tests).
- **Plan said:** the queue transfers one file at a time, in plan order — the property the
  drain loop was built around (and the multi-track Phase 2 entry above inherited it: sidecars
  landed after the media file, sequentially).
- **Done instead:** the AUDIO rows of an item are drained by a second, concurrent lane —
  sequential among themselves — while the ordinary lane handles everything else, so an item's
  wall time is max(media, sidecars) instead of their sum. A media (essential) failure cancels
  the audio lane; an audio failure still costs only its row. At most two live server
  transcodes per item, by construction.
- **Reason:** user request, from the first device walk (2026-07-31): a sidecar fetch is a
  live transcode whose wire rate is its tiny stream bitrate times encode speed (~500 KB/s
  observed), so two of them added ~11 minutes after the film itself had finished. Overlapping
  them with the much longer media transcode hides that time; capping the lane at one audio
  job keeps the server's CPU for the media encode.

## 2026-07-31 — Project and app renamed to Jellyboost (`dev.jellyboost`)

- **Scope:** whole repo — `settings.gradle.kts` (`rootProject.name`), all 18 module
  `namespace`s and `app/build.gradle.kts` `applicationId`, the 34 `dev/jellyfinnative`
  source directories, the `jellyboost.android.*` convention-plugin IDs, the Room schema
  directory, `baseline-prof.txt`, every doc (`docs/PLAN.md`, `README.md`, `STATUS.md`,
  `CLAUDE.md`, `.claude/skills`, CI/detekt configs) and the user-visible strings.
- **Plan said:** the project is named **jellyfin-native**, `applicationId`
  `dev.jellyfinnative.app` (docs/PLAN.md, throughout).
- **Done instead:** the product is **Jellyboost**. `applicationId` /
  namespace root `dev.jellyfinnative` → `dev.jellyboost`; `JellyfinNative*` types →
  `Jellyboost*` (incl. `JellyboostApplication`, `JellyboostTheme`); Gradle project name
  `jellyboost`; `app_name` and the auth-screen title now read "Jellyboost"; the
  server-facing `CLIENT_NAME` / device-profile `PROFILE_NAME` (shown in Jellyfin
  Dashboard→Devices) are "Jellyboost"; the Room file is `jellyboost.db`. The on-disk
  repo directory stays `jellyfin-native` (user decision) — only the identity changed;
  `docs/PLAN.md`'s Location line is annotated accordingly.
  Names referring to **Jellyfin the server/protocol** are deliberately untouched:
  `JellyfinRepository`, `JellyfinApiFacade`, `JellyfinItem`, `JellyfinDatabase`,
  `JellyfinAuthInterceptor`, `JellyfinAsyncImage`, `JellyfinColors`/`Gradients`,
  `JellyfinNavHost`, and the Quick Connect instruction string ("Open Jellyfin on a
  device you are already signed in on…"), which names the other app on purpose.
- **Consequence:** the new `applicationId` makes this a distinct install — an existing
  debug/release build is not upgraded in place, and its downloads
  (`Android/data/dev.jellyfinnative.app/files`) and database are not migrated. Any
  device with the old build must be uninstalled or will simply co-exist. The captured
  baseline profile was rewritten mechanically (class descriptors only), so it stays
  valid without a re-capture.
- **Reason:** user request — the product is being named Jellyboost.

## 2026-07-31 — Phone-size verification and polish pass (outside M9's tablet-only scope)
- **Scope:** UI polish across `:app` (AppTopBar), `feature/library` (LibrariesScreen),
  `feature/detail` (ItemDetailScreen/EpisodeRow), `:player` (PlayerControls, PlayerScreen,
  SyncPlay sheets) + phone-width `@Preview` variants, sizing unit tests, docs.
- **Plan said:** "**M9 Polish:** trickplay scrubber, segment skip, PiP, gestures,
  speed/quality, full settings, tablet/landscape." (docs/PLAN.md:108) — no phone/compact
  form factor appears anywhere in the plan; all verification history is test tablet only.
- **Done instead:** a standalone phone-size (compact-width/compact-height) sweep and
  polish pass during M11, user-requested: simulate a 360×800dp / 800×360dp phone viewport
  on the test tablet via `adb shell wm size`/`wm density`, screenshot-audit every screen,
  fix compact-viewport layout defects in the existing hand-rolled `BoxWithConstraints`
  idiom (no WindowSizeClass/material3-adaptive migration), and leave 360dp previews +
  JVM sizing tests as regression guardrails. Individual fixes that amend prior
  DECISIONS entries get their own entries below.
- **Reason:** user request ("test the app on smaller screen (smartphone size) and ensure
  it always looks good"); the app was only ever verified on one tablet, and several
  tablet-calibrated constants provably misbehave at phone sizes.
- **Note (screenshot frameworks rejected):** Roborazzi/Paparazzi sit on
  layoutlib/Robolectric builds pinned to stable SDKs — compileSdk 37.1 is a preview, so
  neither can be adopted now; an emulator for connected screenshot tests is ruled out by
  disk (~12 GiB free). Guardrails are previews + Dp-math unit tests instead.

## 2026-07-31 — M12 Chromecast milestone approved (beyond plan v1 scope)
- **Scope:** new milestone M12 in `docs/PLAN.md`; future package
  `player/src/main/kotlin/dev/jellyboost/player/cast/`, a `RoutingPlayerHandle` in
  `player/.../session/`, a `CastDeviceProfile` in `player/.../deviceprofile/`, and the
  project's first Google Play Services dependency. Detailed phase plan:
  `docs/notes/chromecast-m12-plan.md` (M12 summary appended to `docs/PLAN.md`).
- **Plan said:** "**v1 scope:** Movies & TV shows only. Extras: Quick Connect login.
  NOT v1 (don't preclude): music, live TV, Chromecast, multi-server UI, transcoded
  downloads, Android TV." Chromecast was explicitly deferred with a don't-preclude note;
  no milestone owned it.
- **Done instead:** user-approved (AskUserQuestion, 2026-07-31) addition of
  **M12 — Chromecast (Google Cast)** as a post-M11 milestone: cast button (home top bar +
  player), direct-play/transcode casting, full control parity where feasible
  (play/pause/seek, audio/subtitle selection, quality, resume, progress reporting),
  local↔cast transfer. Only this governance entry + PLAN/STATUS/plan-note docs land now.
- **Reason:** user request. The official jellyfin-android app offers no native reference
  (its cast support is a Cordova-plugin JS bridge driven entirely by jellyfin-web), so
  Jellyboost builds casting natively on `media3-cast`.
- **Key pre-logged design decisions** (recorded now so implementation divergences are
  measurable against them):
  1. *Phone-orchestrated architecture, NOT the Jellyfin web receiver* — media3-cast
     `CastPlayer` + Google's default media receiver. The phone negotiates PlaybackInfo
     with a Cast-specific device profile, hands stream URLs to the receiver, and reports
     progress itself. The Jellyfin Cast receiver's custom-namespace JSON protocol is
     undocumented, version-coupled to the server, and lives only in jellyfin-web —
     rejected. Styled-receiver branding deferred (one-line app-id swap later).
  2. *First GMS dependency, taken directly — no product flavors* (user decision). The
     reference app's libre/proprietary split doubles build variants forever; Jellyboost
     is not distributed via F-Droid. All GMS types are confined to the `cast/` package
     behind a `GoogleApiAvailability` guard so GMS-less devices never class-load them.
  3. *Conservative static cast profile, 4K/HEVC detection deferred* — H.264 High L4.2
     ≤1080p + AAC/MP3 direct, HLS-ts transcode otherwise, VTT external subs, image subs
     burn in. `CastDevice` capability APIs don't reliably expose 4K/HEVC support and a
     wrong guess is a black TV screen; the quality picker already gives user control.
  4. *Cast and SyncPlay are mutually exclusive* — the cast button hides while in a
     group; a session connected via system UI leaves the group with a message.
  5. *Decoder fallback ladder bypassed while casting* — `DecoderFallbackHandler`'s
     errorCode ladder diagnoses local decoders; a receiver error surfaces as one
     `CastPlaybackFailed` message and stops.
  6. *App killed mid-cast: receiver keeps playing, reporting stops* — the server session
     goes stale until its own timeout. Accepted for v1; reattaching to a live cast
     session after process death is an explicit M12-phase-2 candidate.
  7. *Casting always streams from the server* — a downloaded item is re-resolved
     remotely (`castTarget` joins `forceRemote`); serving the on-disk copy to the
     receiver via a local HTTP server is explicitly out of scope.

## 2026-07-31 — Libraries grid: compact-width column floor (amends 210dp decision)
- **Scope:** feature/library/.../libraries/LibrariesScreen.kt
- **Plan said:** nothing for this screen (only `LibraryGrid` has a spec); the 210dp floor was
  a screen-local decision ("Libraries tiles anchored to ThumbWidth", DECISIONS 2026-07-30,
  calibrated on the test tablet: 3 portrait / 5 landscape columns).
- **Done instead:** the floor now branches on viewport width: below 600dp the adaptive floor
  is 150dp (→ 2 columns of ~160dp on a 360dp phone), at 600dp and above it stays
  `Dimens.ThumbWidth` (210dp) exactly — tablet rendering unchanged.
- **Reason:** phone-size sweep (simulated 360×800dp viewport, 2026-07-31): `Adaptive(210.dp)`
  yields ONE ~328dp column on a phone — a full-width tile per row reads as a banner list,
  not a grid. The tablet rationale in the earlier entry still holds where it was measured;
  it simply never considered sub-600dp widths.

## 2026-07-31 — Item detail: height guard on the wide layout and landscape backdrop
- **Scope:** feature/detail/.../ItemDetailScreen.kt (isWide predicate, backdropHeight)
- **Plan said:** docs/PLAN.md:75 gives the detail screen "backdrop header, poster, metadata…"
  with no size rules; the 720dp `WIDE_BREAKPOINT` and fixed landscape banner heights were
  M9 polish decisions verified on the tablet only (DECISIONS 2026-07-30, portrait-banner fix).
- **Done instead:** the wide (side-by-side) header now additionally requires
  `maxHeight >= 480.dp`, and on landscape viewports shorter than 480dp the banner is
  `0.5 × maxHeight` instead of the fixed 220/320dp. Viewports at least 480dp tall (every
  tablet orientation) keep byte-identical behavior — guarded, not coerced.
- **Reason:** phone-size sweep (800×360dp): the 320dp wide banner filled ~90% of the
  viewport and the 200dp poster landed on a ~330dp-tall screen. Width alone cannot
  identify a tablet; phone landscape crosses 720dp wide while being 3× shorter.

## 2026-07-31 — Player bottom bar: icon-only sheet buttons below 840dp (changes tablet portrait)
- **Scope:** player/.../ui/PlayerControls.kt (SheetButton, BottomBar)
- **Plan said:** M9 "speed/quality" controls with no layout spec; the labelled TextButton row
  dates from M9 and was verified on the tablet.
- **Done instead:** below an 840dp bar width the sheet buttons (audio/subtitles/speed/group/
  queue/quality) render as icon-only `IconButton`s (contentDescription keeps the label for
  a11y). Tablet landscape (bar capped at 1000dp) keeps labels; **tablet portrait (711dp)
  intentionally becomes icon-only too** — the five-button worst case (in-group + queue +
  streaming) was already crowding the clock there.
- **Reason:** phone-size sweep (800×360dp): the fullest bar fits at 800dp with zero slack;
  common narrower phone-landscape widths (640–780dp) would squeeze the weight(1f) clock
  toward nothing. One width threshold handles both form factors.

## 2026-07-31 — Downloads queue rows: two-tier layout under 480dp
- **Scope:** feature/downloads/.../DownloadRows.kt, DownloadsScreen.kt
- **Plan said:** M7 "Downloads (full pipeline + UI …)" with no row-layout spec; the
  single-row [thumb|text|4 actions] layout was designed and verified on the tablet.
- **Done instead:** below 480dp viewport width a queue row stacks in two tiers — artwork +
  title/progress/status full-width, the four action buttons end-aligned underneath — so
  touch targets stay 48dp and the title keeps the row's width. At 480dp+ the original
  single-row layout is untouched. (`DownloadedRow` is fine at phone width — unchanged.)
- **Reason:** phone-size sweep (360×800dp): the four 48dp actions left ~64dp for the title,
  which rendered as "Hous…" — unusable for distinguishing four queued episodes of one show.

## 2026-07-31 — M12 Phase 1: `MainActivity` becomes a `FragmentActivity`, the app theme becomes AppCompat-based
- **Scope:** `app/src/main/kotlin/dev/jellyboost/app/MainActivity.kt`, `app/src/main/res/values/themes.xml`, `app/build.gradle.kts`, `gradle/libs.versions.toml`
- **Plan said:** `docs/notes/chromecast-m12-plan.md` decision 9 / Phase 1 — the cast button is a `MediaRouteButton` in a `ContextThemeWrapper` over an AppCompat-derived theme overlay, *because* "the app is pure M3", implying nothing outside `:player` has to change.
- **Done instead:** Two further changes, both in `:app`. (1) `MainActivity` extends `androidx.fragment.app.FragmentActivity` instead of `androidx.activity.ComponentActivity`. (2) `Theme.Jellyboost`'s parent moves from `android:Theme.Material.NoActionBar` to `Theme.AppCompat.NoActionBar` (same items, plus `colorAccent` = the Jellyfin blue). `:app` consequently declares `androidx.appcompat` and `androidx.fragment` directly.
- **Reason:** The theme overlay on its own does not make the button work; the plan's mitigation was written without the two hard requirements MediaRouter actually imposes, both verified against the mediarouter 1.8.1 bytecode.
  1. `MediaRouteButton.showDialogForType()` calls `getFragmentManager()`, which returns `null` unless the host activity is a `FragmentActivity`, and then **throws** `IllegalStateException("The activity must be a subclass of FragmentActivity")`. Under a plain `ComponentActivity` the first tap on the cast button crashes the app — not a styling problem. `FragmentActivity` is the minimal fix; `AppCompatActivity` would also satisfy it, but drags `AppCompatDelegate` into every lifecycle callback of a Compose-only activity for no further gain.
  2. The chooser and controller dialogs are `DialogFragment`s hosted by the *activity*, so they are themed from the *activity's* theme: `MediaRouterThemeHelper.createThemedDialogContext` copies it and applies `Theme.MediaRouter` — a `ThemeOverlay.AppCompat.Dark` — on top. An overlay over a `Theme.Material` base does not define the `AppCompatTheme` attributes `AppCompatDialog` demands, and our `ContextThemeWrapper` cannot reach them: it themes the *button*, never the dialog. An AppCompat window theme is what the ecosystem assumes, and it costs nothing here — `Theme.Jellyboost` exists only for the window background and the pre-Compose splash frame (all in-app colour is Compose), and `Theme.AppCompat.NoActionBar` is dark, matching the app's dark-only design. Deliberately **not** `DayNight`, for the reason already recorded for the splash theme.
- **Not done:** no `mediaRouteTheme` attribute on the app theme. With an AppCompat window theme the dialogs fall back to `Theme.MediaRouter` by themselves, which is the standard and best-tested path; custom dialog styling can be added later without touching `:app` again.

## 2026-07-31 — Phone polish round 2: compact Home cards (amends ThumbWidth anchoring)
- **Scope:** feature/home/.../HomeScreen.kt (thumb/library card width in rows)
- **Plan said:** docs/PLAN.md M2 gives Home its rows but no card sizes; 210dp
  (`Dimens.ThumbWidth`) became the anchor on the tablet, and the Libraries entry
  (2026-07-30) reasons from "Home's *My Media* row draws … at a fixed 210dp".
- **Done instead:** below 600dp viewport width the thumb-shaped home cards (My Media,
  Continue Watching, Next Up) draw at 160dp; poster rows keep 120dp. 600dp+ keeps 210dp
  exactly, so the tablet render and the Libraries entry's anchor are untouched there.
- **Reason:** user feedback on the phone-size sweep — at 360dp a 210dp card leaves ~1.6
  cards per row and the home screen reads as zoomed-in rather than browsable; 160dp gives
  two full cards plus a peek of the third (16+160+12+160 = 348 ≤ 360).

## 2026-07-31 — Phone polish round 2: aligned detail action grid + smaller compact banner
- **Scope:** feature/detail/.../ItemDetailHeader.kt (DetailActions), ItemDetailScreen.kt
  (backdropHeight portrait fraction)
- **Plan said:** docs/PLAN.md:75 lists the detail actions with no layout spec; the
  FlowRow wrap and the 0.40 portrait banner fraction were M9 decisions verified on the
  tablet (portrait-banner entry, 2026-07-30).
- **Done instead:** below 480dp width the actions render as an aligned two-row grid —
  [Play (weighted) | favorite] over [Mark watched (weighted) | Download (weighted)] —
  every row spanning the full content width; 480dp+ keeps the FlowRow byte-identically.
  The compact-width portrait banner fraction is 0.32 (≈256dp at 800dp tall) instead of
  0.40; tablet portrait (711dp wide) keeps 0.40. The existing phone-portrait sizing test
  is updated to the new expected value alongside the change (behavior change, not a
  weakened assertion).
- **Reason:** user feedback — the FlowRow wraps into ragged left-aligned rows ("buttons
  feel misaligned") and a 320dp banner is tablet-tuned dead art on a 360dp phone.

## 2026-07-31 — Phone polish round 3: icon-only secondary actions + clamped overview
- **Scope:** feature/detail/.../ItemDetailHeader.kt (DetailActions compact branch,
  MarkWatchedButton/DownloadButton `iconOnly`, new ExpandableOverview)
- **Plan said:** (as round 2 — no layout spec for the detail actions or overview.)
- **Done instead:** supersedes round 2's two-row compact grid before it ever shipped: on
  compact widths the actions are ONE edge-to-edge row — Play keeps the only label and
  stretches; watched/favorite/download are icon-only circles with the label as
  contentDescription (download keeps its state icons and progress spinner). The overview
  clamps to 5 lines on compact and expands/collapses on tap (tappable only when it
  actually overflows; expansion survives rotation via rememberSaveable). Wide layouts
  unchanged.
- **Reason:** direct user feedback on the round-2 build: "reduce the text usage? same
  with the movie description, it's long" — and the two-row grid wrapped "Mark watched"
  onto two lines at 360dp anyway.

## 2026-07-31 — M12 Phase 2: the cast profile asks for WebVTT only, and what the live server actually returns
- **Scope:** `player/.../deviceprofile/CastDeviceProfile.kt`, `player/.../cast/CastSpecMapper.kt`
- **Plan said:** `docs/notes/chromecast-m12-plan.md` decision 2 — "subtitles `vtt` external-delivery,
  image subs (PGS/DVB) burn in". The Phase 2 brief additionally listed `srt`/`subrip` alongside `vtt`
  among the profile's subtitle formats.
- **Done instead:** the profile declares **`vtt` and `webvtt` and nothing else** as
  `SubtitleDeliveryMethod.EXTERNAL`, and `CastSpecMapper` announces every side-loaded cast track as
  `text/vtt` regardless of the codec the local spec named.
- **Reason:** probed against the dev server (10.11.11, item `e1a3302888b0d5fa1dfcc68a09a0208b`,
  2026-07-31). A subtitle profile's format list decides what the server **converts a stream into**,
  not which sources it accepts. With `srt,subrip,vtt` declared, a `subrip` stream comes back as
  `…/Subtitles/4/0/Stream.subrip`; with only `vtt`/`webvtt` declared, the very same stream comes back
  as `…/Stream.vtt`. The Cast Application Framework parses WebVTT and TTML and has no SRT parser, so
  the wider list is strictly worse — it hands the receiver a file it silently ignores. The mapper's
  forced MIME type follows from the same fact: `PlaybackInfoResolver` derives the spec's MIME type
  from the *source* codec (`application/x-subrip`), which is right locally and wrong for a URL that
  now serves `.vtt`.
- **Also recorded from the same probe** (the plan note asked for it):
  - `TranscodingUrl` already carries `&ApiKey=<token>`, and so does every external-subtitle
    `DeliveryUrl`. Only the SDK-built direct-play / direct-stream URLs lack one. `withApiKey` is
    therefore applied to all of them and is idempotent, rather than being a table of which endpoint
    needs it.
  - The transcode is `/videos/{id}/master.m3u8?…&SegmentContainer=ts` with
    `TranscodingSubProtocol: hls` — the HLS-ts flavour the cast profile asks for, end to end.

## 2026-07-31 — M12 Phase 2: `PlayerHandle` gains a `prepare` overload that carries the resolved source
- **Scope:** `player/.../session/PlayerHandle.kt`, `player/.../session/PlaybackSessionController.kt`
- **Plan said:** nothing about how the negotiated `PlaybackMediaSource` reaches `CastPlayerHandle`;
  the note only fixes `CastSpecMapper`'s signature as
  `PlaybackMediaItemSpec + RemotePlaybackMediaSource → CastMediaSpec`, and `PlayerHandle.prepare`
  takes the spec alone.
- **Done instead:** `PlayerHandle` has a second `prepare(source, spec, startPositionMs, playWhenReady)`
  whose **default body drops the source and calls the three-argument one**;
  `PlaybackSessionController.open` — the one place that holds both — calls the new overload.
  `ExoPlayerHandle` and every test double are untouched and behave identically.
- **Reason:** a receiver fetches its own bytes, so it needs what the URL alone does not say: the
  runtime (`MediaInfo.streamDuration`), the container the server settled on (the content type, which
  a receiver does not sniff) and the Jellyfin stream indices behind the side-loaded subtitles (the
  Cast track ids). The alternatives were worse: a fourth parameter on the existing `prepare` breaks
  every implementation and every fake; a `currentSource` setter makes the load order-dependent;
  caching the source in the coordinator couples it to the handle in both directions. The overload
  leaves the local path a literal no-op, which is what keeps the regression gate — every pre-existing
  test passing byte-unchanged — intact.
- **Carry into the converter:** the `CastMediaSpec` rides to `CastMediaItemConverter` as the
  `MediaItem`'s `localConfiguration.tag`, because media3-cast hands a converter a `MediaItem` and
  nothing else. Everything decidable is settled in `CastSpecMapper`'s plain data (and tested there);
  the converter is mechanical `MediaInfo` assembly that could not run off a device anyway.

## 2026-07-31 — M12 Phase 2: `CastSessionCoordinator` is started by `JellyboostApplication`
- **Scope:** `app/.../JellyboostApplication.kt`, `player/.../cast/CastSessionCoordinator.kt`, `player/.../ui/PlayerViewModel.kt`
- **Plan said:** the coordinator is a `@Singleton` that "owns session state, flips routing, and keeps
  the progress ticker on the detached scope after the screen closes", and the Phase 2 brief has
  `PlayerViewModel` read `coordinator.isCasting`. Phase 1 put the Cast stack's own initialisation in
  `MainActivity.onCreate`. Nothing said who constructs the coordinator.
- **Done instead:** an `@Inject lateinit var` in `JellyboostApplication` plus `start()` in
  `onCreate`, exactly as `userDataSyncTrigger`, `downloadedMetadataRefresher` and
  `syncPlayPresenceCoordinator` already are. The class is public with an **internal constructor**, so
  `RoutingPlayerHandle`, `CastSessionMonitor` and `CastPlaybackHost` all stay module-internal.
  `PlayerViewModel` reads a new GMS-free `CastStatusHolder` instead of the coordinator.
- **Reason:** a Hilt `@Singleton` is lazy, and every other candidate to construct this one is a
  screen. Constructing it from `PlayerViewModel` would mean the routing handle is only correct once a
  player has been opened — and the everyday case is connecting from the home top bar and *then*
  tapping Play, where the first resolve would be negotiated with the local profile. The application
  is the only place whose lifetime matches what the object is for: a cast session outlives every
  screen, and its final stop report and encoder kill have to be sent whether or not one exists. The
  holder (modelled on `SyncPlayStatusHolder`, which `PlaybackReporter` takes for the same reason) is
  what keeps every `com.google.android.gms` type out of the ViewModel and lets the existing ViewModel
  fixture construct one unchanged.

## 2026-07-31 — M12 Phase 2: a cast playback failure reuses `PlayerMessage.PlaybackFailed`
- **Scope:** `player/.../ui/PlayerViewModel.kt`
- **Plan said:** decision 8 — "a receiver error surfaces as one `CastPlaybackFailed` message and
  stops."
- **Done instead:** the fallback ladder is bypassed while casting exactly as specified, but the
  failure surfaces as the existing `PlayerMessage.PlaybackFailed` and the ladder's own error copy.
- **Reason:** a new message means a new `PlayerMessage` case, its string, and the `when` in
  `PlayerScreen` that renders it — all of which is Phase 4's cast UI work, arriving alongside
  `PlayerCastState`, "Casting to <device>" and the two transfer messages. Adding one message here
  would touch the UI layer this phase deliberately does not, for copy that is about to be written
  with three others. The *behaviour* the decision is about — no retry ladder, one message, stop — is
  in place.

## 2026-07-31 — M12 Phase 2: `StreamUrlFactory.withApiKey` defaults to the identity
- **Scope:** `player/.../api/StreamUrlFactory.kt`
- **Plan said:** "`StreamUrlFactory.withApiKey(url)` (idempotent)", with nothing about the
  interface's other implementations.
- **Done instead:** the interface method has a default body returning the URL unchanged;
  `SdkStreamUrlFactory` overrides it and is the only implementation that holds a token.
- **Reason:** two existing test files implement the interface as an anonymous object
  (`ExoMediaSourceFactoryTest`, `TrickplayResolverTest`), and the M12 regression gate is that every
  pre-existing test passes **byte-unchanged**. The default is also the honest answer for a factory
  with no credentials: a `file://` URI has nothing to sign. An implementation that forgot to override
  would fail loudly and immediately — a 401 on the television on the first cast.

## 2026-07-31 — M12 Phase 2: the Cast framework's media session is the one that survives while casting
- **Scope:** `player/.../cast/CastPlayerHandle.kt`, `player/.../di/PlayerModule.kt`
- **Plan said:** decision 1 — "Local player stops while casting → local media notification
  disappears; the Cast framework's own notification (`NotificationOptions`) takes over." Phase 1
  additionally found that `CastMediaOptions.setMediaSessionEnabled` defaults to `true`.
- **Done instead (stated explicitly, since it is a choice not to act):** the default is left alone,
  so the framework publishes its own `MediaSession` and notification while casting; `CastPlayerHandle`
  deliberately does **not** start `PlaybackService`, and `PlaybackService` keeps injecting the
  concrete `ExoPlayerHandle` rather than the routing one.
- **Reason:** exactly one media session should describe what is playing. `PlaybackService`'s session
  is the *local* player's, and while casting that player is stopped — a notification with transport
  controls for a player that is not playing is worse than none. Routing `PlaybackService` through
  `RoutingPlayerHandle` would have made the local notification follow the cast player instead, which
  duplicates the framework's own and puts two sessions in the system's media controls.

## 2026-07-31 — M12 Phase 3: the transfer edges are pushed to the screen with a snapshot, not collected
- **Scope:** `player/.../cast/CastPlaybackHost.kt`, `player/.../cast/CastSessionCoordinator.kt`,
  `player/.../ui/PlayerCastBridge.kt`
- **Plan said:** `docs/notes/chromecast-m12-plan.md`, Phase 3 — the ViewModel's cast bridge "collects
  `coordinator.connection`" and performs the two transfers off it.
- **Done instead:** `CastPlaybackHost` gained two default-bodied callbacks, `onCastStarted(deviceName,
  from)` and `onCastEnded(at)`, each carrying a `PlaybackSnapshot` the coordinator takes itself. The
  connection flow is still collected — but only to draw `PlayerUiState.cast`.
- **Reason:** the position a transfer resumes at is only readable for an instant. A session start
  flips `RoutingPlayerHandle` to the cast player and stops the local one, so by the time *any*
  collector of a `StateFlow` runs, the only player anyone can ask is a receiver sitting at zero;
  symmetrically, a disconnect routes back to a local player that has never played this film. The
  coordinator is the one object present at both edges with the outgoing player still in charge, so it
  reads the snapshot and hands it over. Collecting the flow for the transfer would have needed the
  coordinator to publish the position *through* the flow — putting a number that changes every tick
  into a state the control surface recomposes on — or the ViewModel to keep its own shadow position,
  which is the same reading taken less accurately.

## 2026-07-31 — M12 Phase 3: `CastPlaybackHost` becomes public, and the bridge — not the ViewModel — implements it
- **Scope:** `player/.../cast/CastPlaybackHost.kt`, `player/.../ui/PlayerCastBridge.kt`,
  `player/.../ui/PlayerViewModel.kt`, `player/.../di/PlayerModule.kt`
- **Plan said:** the Phase 2 entry above records that `RoutingPlayerHandle`, `CastSessionMonitor` and
  `CastPlaybackHost` "all stay module-internal"; the Phase 3 brief has `PlayerViewModel` implement
  `CastPlaybackHost` directly, mirroring `SyncPlayPlaybackHost`.
- **Done instead:** `CastPlaybackHost` is `public`, joined by a `public` `CastPlaybackCoordinator`
  (the two-method attach/detach seam `CastSessionCoordinator` now implements) and by
  `NoCastPlaybackCoordinator`, the default `PlayerViewModel` takes. `PlayerCastBridge` is the host,
  forwarding `castSource` and the two callbacks to the ViewModel.
- **Reason:** Kotlin does not allow it any other way. `PlayerViewModel` is public, and a public class
  can neither implement an internal interface nor take one as a constructor parameter — both are
  visibility-exposure errors, and the ViewModel needs *both* (the host to be attached, and something
  to attach it to). The coordinator itself cannot be the parameter type: it has to be defaultable,
  because every pre-M12 test fixture constructs this ViewModel without one and the regression gate is
  that they keep compiling byte-unchanged, and a coordinator cannot be constructed without the Cast
  framework's session manager behind it. Nothing GMS crosses the new boundary — `CastPlaybackHost`
  names only `PlaybackMediaSource` and `PlaybackSnapshot` — so the confinement the Phase 2 entry was
  actually about is intact. The bridge implementing the interface is the same trade
  `PlayerSyncPlayBridge` already makes for its own vocabulary, one level further.

## 2026-07-31 — M12 Phase 3: a transfer is a stop-then-open, and while casting the screen's teardown does neither
- **Scope:** `player/.../ui/PlayerViewModel.kt`
- **Plan said:** decision 11 — local→cast is "snapshot → stop report → `reopenSession(castTarget =
  true)`", cast→local is "reopen locally at the receiver's last position, paused".
- **Done instead:** both transfers go through `openSession(request, playWhenReady, message,
  endingAt = snapshot)`, a new parameter that closes the outgoing session — `endCurrentSource(at)`,
  which is the stop report — inside the same coroutine, before the next negotiation. `reopenSession`
  is untouched and still owns every *re-negotiation*. `releaseSession` additionally skips the stop
  report **and** `stop()`/`release()` while casting.
- **Reason:** `reopenSession` reads the player twice — for the resume position and for
  `playWhenReady` — and across a routing flip both readings are the wrong player's: the receiver has
  not started (position 0, not playing), so the television would have opened at the beginning,
  paused. It would also have sent a second `stopTranscoding` behind the stop report, which already
  carries one. What decision 11 is about — one snapshot, one stop report, then one negotiation, in
  one coroutine so the encoder dies before the next `PlaybackInfo` — is exactly what the new
  parameter does. The teardown half is the other side of decision 5's invariant: a television is not
  the screen's to end, so the stop report belongs to the coordinator from the moment the host
  detaches, and `playerHandle` is the *routing* handle — stopping or releasing it while casting would
  stop the receiver from a screen the user merely backed out of.

## 2026-07-31 — M12 Phase 3: `RoutingPlayerHandle.stopInactive`, because nothing was stopping the local player
- **Scope:** `player/.../session/RoutingPlayerHandle.kt`, `player/.../cast/CastSessionCoordinator.kt`
- **Plan said:** decision 1 — "Local player stops while casting → local media notification
  disappears". Nothing in the plan says who performs it, and Phase 2 landed nothing that did.
- **Done instead:** `RoutingPlayerHandle` gained `stopInactive()`, which stops whichever handle is
  *not* in charge, and the coordinator calls it immediately after `setActive(Cast)`. The cast handle
  is remembered when it is first routed to, so this can silence one that exists without asking the
  `Provider` for one that does not.
- **Reason:** without it a cast session starts with the phone still playing the same film out loud,
  and the local media notification still offering transport for it. It is not folded into
  `setActive` for two reasons: an existing `RoutingPlayerHandleTest` pins that a switch touches
  nothing on the handle it leaves (which is what makes the pass-through claim testable), and the
  order matters in a way only the caller knows — the flip has to come *first*, so the local player's
  shutdown events land on a subscription `flatMapLatest` has already discarded, and stopping it
  before the flip would deliver `IsPlayingChanged(false)` to a screen that is opening a session, not
  closing one.

## 2026-07-31 — M12 Phase 3: `PlayerMessage.CastTransferred` carries no device name
- **Scope:** `player/.../ui/PlayerUiState.kt`, `player/.../ui/PlayerScreen.kt`,
  `player/src/main/res/values/strings.xml`
- **Plan said:** the Phase 3 brief lists the message as `CastTransferred(deviceName)`.
- **Done instead:** `PlayerMessage` stays the plain enum it has been since M5. The three new cast
  messages are plain entries, and `PlayerScreen` formats *every* message with the receiver's name
  taken from `PlayerUiState.cast.deviceName` (falling back to `player_cast_device_unnamed`, "your
  TV"); a string with no placeholder simply drops the argument.
- **Reason:** the enum exists so that the ViewModel never handles copy — the whole point of the type,
  stated in its own KDoc — and a parameterised case would have made it a sealed hierarchy, rewritten
  every `PlayerMessage.X` reference in the module and both exhaustive `when`s, for a value the screen
  already holds. The name is on `PlayerUiState.cast` because Phase 4 needs it there anyway for
  "Casting to <device>", so the message reads it from the same place at the moment it is drawn, which
  is also the moment it is correct.

## 2026-07-31 — M12 Phase 4: whether a rate exists is the *handle's* answer, not the screen's guess
- **Scope:** `player/.../session/PlayerHandle.kt`, `player/.../session/RoutingPlayerHandle.kt`,
  `player/.../cast/CastPlayerHandle.kt`, `player/.../ui/PlayerUiState.kt`,
  `player/.../ui/PlayerViewModel.kt`, `player/.../ui/PlayerControls.kt`
- **Plan said:** `docs/notes/chromecast-m12-plan.md`, Phase 4 — "hide speed when unsupported";
  decision 7 — "Speed only behind `COMMAND_SET_SPEED_AND_PITCH`". Neither says who is asked.
- **Done instead:** `PlayerHandle` gained `val supportsPlaybackSpeed: Boolean get() = true` — a
  defaulted member, so `ExoPlayerHandle` and every test double are untouched — overridden by
  `CastPlayerHandle` with the same `isCommandAvailable(COMMAND_SET_SPEED_AND_PITCH)` check its
  `setPlaybackSpeed` already makes, and delegated by `RoutingPlayerHandle`.
  `PlayerUiState.canSetSpeed` carries it to the bar, republished at the two moments the answer can
  change: a receiver arriving or leaving, and `PlayerEvent.Ready`.
- **Reason:** the alternative was to hide the picker whenever `cast.isCasting`, which is a guess in
  both directions — it takes the control away from the many receivers that *do* have a rate, and it
  would still have been a guess on the ones that do not. The property is the only honest source, and
  putting it on the seam rather than reaching into the cast package keeps `PlayerViewModel` free of
  `com.google.android.gms` exactly as `CastStatusHolder` does for `isCasting`. The `Ready` refresh is
  not optional: a `CastPlayer` only learns its receiver's commands once something is loaded, so the
  reading taken when the session connects is pessimistic by construction, and a control that never
  came back would be worse than one that appears a second late.

## 2026-07-31 — M12 Phase 4: the casting artwork is fetched with the title, and its label sits above centre
- **Scope:** `player/.../ui/PlayerUiState.kt`, `player/.../ui/PlayerViewModel.kt`,
  `player/.../ui/PlayerScreen.kt`, `player/src/main/res/values/strings.xml`
- **Plan said:** decision 10 — "poster/backdrop + 'Casting to <device>' replaces the surface".
  Nothing about where the image comes from or where the words go.
- **Done instead:** `PlayerUiState.artworkUrl` is populated by the ViewModel's existing title fetch
  (renamed `loadTitleAndArtwork`), preferring `backdropImageUrl`, then `thumbImageUrl`, then
  `primaryImageUrl`; `CastingBackdrop` draws it through `JellyfinAsyncImage` with `ContentScale.Fit`
  and no placeholder icon, under a 0.45 scrim, with the label in a chip offset **88 dp above
  centre**.
- **Reason:** three separate judgements, each with a cheaper-looking alternative that is wrong.
  *Fetched with the title*, not when a receiver connects: the image is needed at the instant the
  surface goes, and a round trip started then leaves the screen black at exactly the moment the user
  is looking for confirmation that something happened — meanwhile the fetch costs nothing on the
  ordinary path, since a film playing here covers every pixel of it. *Fitted, not cropped*: the
  fallback chain can end at a 2:3 poster, and cropping one to a landscape screen shows a hand-span of
  somebody's chin. *Above centre*: the transport row owns the middle of this screen — a 64 dp play
  button — and the bottom bar owns the last hundred dip, so the only clear band is between them;
  measuring from the centre rather than from the top edge is what keeps the chip clear of the top bar
  on a phone in landscape (~360 dp of height) and still attached to the artwork on the tablet.

## 2026-07-31 — M12 Phase 4: casting disables the *swipes*, not the gesture layer
- **Scope:** `player/.../ui/PlayerGestureLayer.kt`, `player/.../ui/PlayerScreen.kt`
- **Plan said:** decision 10 and the Phase 4 brief — "disable brightness/volume gesture layer (cast
  device volume rides hardware keys via `CastContext`)".
- **Done instead:** `PlayerGestureLayer` takes `swipesEnabled` (default `true`) and, when it is
  `false`, is composed without its vertical-drag `pointerInput` at all. The tap and double-tap
  handler is unconditional.
- **Reason:** the layer is two gestures, and only one of them is about this device's hardware. The
  swipes are: one moves this phone's media volume, which is inaudible while a television is playing,
  and the other dims a still image. The taps are the *controls'* — a single tap is the only way to
  bring them back once they auto-hide, and a double tap seeks, which a receiver honours as readily as
  ExoPlayer does. Disabling the whole layer would have produced a remote control with no buttons the
  moment its controls timed out. It is left out of the modifier chain rather than branched inside the
  drag handler so that an unoffered swipe is never *detected*, leaving those touches to the system.

## 2026-07-31 — M12 Phase 5: the receiver's title and poster travel in a holder, and a cast open waits for them
- **Scope:** `player/.../cast/CastMetadataHolder.kt` (new), `player/.../cast/CastPlayerHandle.kt`,
  `player/.../cast/CastSpecMapper.kt`, `player/.../ui/PlayerViewModel.kt`
- **Plan said:** `docs/notes/chromecast-m12-plan.md` gives `CastSpecMapper` the signature
  `PlaybackMediaItemSpec + RemotePlaybackMediaSource → CastMediaSpec` and lists "metadata (title,
  poster URL)" among `CastMediaSpec`'s fields, without saying where either comes from. Phase 2 landed
  the `metadata` parameter with a default of `CastMetadata()`, and Phase 4 flagged the consequence:
  every load reached the receiver anonymous, so the television and the Cast notification showed an
  unlabelled stream.
- **Done instead:** a fourth `cast/` holder, `CastMetadataHolder` — `@Singleton`, no Cast type, keyed
  by media id — written by `PlayerViewModel.loadTitleAndArtwork` (the fetch that already exists for
  the top bar and the casting backdrop) and read by `CastPlayerHandle.prepare` under `spec.mediaId`.
  Two supporting changes: `openSession` **joins** that fetch when `request.castTarget` is set, and
  `CastSpecMapper` runs `metadata.posterUrl` through `StreamUrlFactory.withApiKey` alongside the media
  and subtitle URLs.
- **Reason:** four separate judgements, each with a cheaper-looking alternative that is wrong.
  1. *A holder, not a wider spec.* The two objects that already travel to `prepare` are the resolved
     `PlaybackMediaSource` and the `PlaybackMediaItemSpec`, and neither can carry this honestly: a
     `PlaybackInfo` response has no item name and no image, and `ExoMediaSourceFactory` — the pure URL
     table that builds the spec — holds a `StreamUrlFactory` and nothing else. Putting the item's
     display fields on either would have meant an item fetch inside the *resolve* path, a second round
     trip on every local open, for a caption only a television ever reads. The holder is the shape
     `CastStatusHolder` already established for exactly this direction of dependency, and it leaves
     the mapper pure with its metadata still an argument — so the decisions stay where
     `CastSpecMapperTest` can read them.
  2. *Keyed by media id.* A `@Singleton` outlives every session, and a group advancing to the next
     episode publishes a second item over the first. The mismatch case answers `CastMetadata()`: an
     unlabelled receiver is a cosmetic loss, while the wrong title on the television is a lie nobody
     can correct from the phone.
  3. *A cast open waits, a local open does not.* A receiver is loaded exactly once, so metadata that
     arrived after the load could only be applied by loading the film a second time; a title that
     arrives after the first frame on this device is invisible. The wait is bounded by the
     repository's own `ONLINE_CALL_TIMEOUT_MS` ceiling and its offline fallback, and it is the only
     ordering in `PlayerViewModel` that a deliberately cosmetic fetch is allowed to impose.
  4. *The poster is signed in the mapper.* It is a third URL the receiver fetches itself, and the
     class whose first paragraph is "the token has to travel in the URL" is where that belongs — an
     exception for one of the three is the one nobody remembers. Probed against the dev server
     (2026-07-31): `GET /Items/{id}/Images/Primary` answers `200` with **no** credentials and `200`
     with `ApiKey` appended, so today the token changes nothing. That is the server's current policy
     rather than a property of the URL, and the cost of being wrong about it is a blank card on the
     television.
- **Test change, stated because it is a change to an existing test:** `CastSpecMapperTest`'s
  "passes the screen's metadata through untouched" pinned pass-through of a *poster* that is now
  signed. It is replaced by four tests that pin more than it did — the words passing through
  untouched, the poster signed, an already-signed poster and an absent one both left alone, and the
  no-metadata default — alongside a new `CastMetadataHolderTest` and three `PlayerViewModelCastTest`
  cases. Nothing was weakened, and no pre-M12 test was touched.

## 2026-07-31 — M12 Phase 5: the minified build needs no cast keep rule (verified, not assumed)
- **Scope:** `app/proguard-rules.pro` (deliberately unchanged), `docs/features/chromecast.md`
- **Plan said:** Phase 1 — "No speculative proguard rules"; Phase 5 — "Minified-build cast smoke
  (targeted R8 keeps only if broken, with DECISIONS entry)".
- **Done instead:** nothing was added, and this entry records the verification rather than a change.
  `assembleRelease` (R8 in full mode, `isMinifyEnabled` + `isShrinkResources`) was inspected:
  `dev.jellyboost.player.cast.JellyboostCastOptionsProvider` is present in the release dex under
  exactly the name the merged manifest's
  `com.google.android.gms.cast.framework.OPTIONS_PROVIDER_CLASS_NAME` meta-data gives, the meta-data
  and the framework's own Cast components survive the merge, and R8 reported no missing-class
  warnings for `com.google.android.gms.cast.*` or `androidx.media3.cast.*`. The APK was installed on
  the test tablet and cold-started with no crash in its process.
- **Reason:** the framework instantiates the provider reflectively off a manifest *string*, which is
  precisely the shape R8 cannot see — but `play-services-cast-framework` ships consumer rules that
  keep it, and this file's own stated rule is that a keep belongs there only when it was shown to be
  missing. A rule added "to be safe" would be indistinguishable, six months from now, from one that
  is load-bearing.


## 2026-07-31 — Full app localization (not in plan)
- **Scope:** all 10 modules' `res/values*/strings.xml`, `app/build.gradle.kts`
  (`generateLocaleConfig`), `app/src/main/res/resources.properties`, remaining hardcoded
  strings in `core/ui` components (DownloadBadge, MediaRow, MediaCardArtwork).
- **Plan said:** nothing — `docs/PLAN.md` does not mention i18n, localization, or
  translations anywhere; all milestones assume the existing English-only resources.
- **Done instead:** completed string externalization, enabled AGP `generateLocaleConfig`
  for Android 13+ per-app language selection, and added translated `values-<locale>/`
  resources for the 68 locales shipped by the official jellyfin-android client (its
  `values-*` set minus `chn`/`lzh`, which are not valid Android locale qualifiers).
  Translations are machine-generated (Claude), flagged for future review via Weblate or
  native speakers. No in-app language picker: on 33+ the OS per-app setting is used; below
  33 the app follows the system locale (a picker would require migrating MainActivity off
  FragmentActivity or adding AppCompat — out of proportion for this feature).
- **Reason:** direct user request ("Add translation support across the app, translate into
  all the officially supported languages from jellyfin"); the jellyfin-android locale set
  is the closest definition of "officially supported" for an Android client.


## 2026-08-01 — 2026 design refresh: navigation chrome becomes glass bottom pill + glass top nav
- **Scope:** `:app` (`AppScaffold`, `AppTopBar` split into `GlassTopNav`/`GlassBottomNav`/`ConnectionStatus`/`AppChrome`), contentPadding wiring in `:feature:home`, `:feature:library`, `:feature:search`, `:feature:downloads`
- **Plan said:** "**Navigation:** bottom nav bar Home / Libraries / Search / Downloads; Settings behind top-bar avatar." (docs/PLAN.md:13) — subsequently amended by DECISIONS 2026-07-29 "M9: the top bar and the bottom navigation bar are one combined bar".
- **Done instead:** the M9 single combined `AppTopBar` is reversed per the claude.ai/design "2026 refresh" mocks: compact widths (<560dp) get a floating glass bottom-nav pill (60dp, 20dp margins, selected tab = white pill with icon+label), ≥560dp gets a 64dp glass top nav (brand mark + 36dp pill tab bar + trailing glass icon buttons hosting the existing connection-status/Cast/SyncPlay/overflow actions). Same four destinations, same nav options and tests; only the chrome changes. Partially returns to the plan's original bottom-nav intent on phones.
- **Reason:** user-approved integration of the modernized design system (explicit confirmation via plan review, 2026-08-01); the mock chrome is the centerpiece of the refresh.

## 2026-08-01 — 2026 design refresh: Haze dependency for backdrop blur
- **Scope:** `gradle/libs.versions.toml`, `core/ui/build.gradle.kts` (api), glass surfaces app-wide via `core/ui` `GlassDefaults`/`LocalHazeState`
- **Plan said:** "Key versions (verify exact patches at M0 via a real dependency resolution; record deltas in DECISIONS.md): AGP …, Kotlin …, Hilt …, Room …, Media3 …, jellyfin-core 1.8.12, Coil 3.4.0, Compose BOM current, detekt + ktlint, JUnit5/Kotest/MockK/Turbine." (docs/PLAN.md:54) — no other third-party UI dependencies contemplated.
- **Done instead:** added `dev.chrisbanes.haze:haze` (1.7.2; 2.0.0-alpha03 as fallback if BOM-incompatible) for real backdrop blur behind the glass chrome. Blur renders on API 31+; below that Haze falls back to a scrim and the design's 6%-white fill + 9%-white hairline carry the glass look (minSdk 26 unaffected).
- **Reason:** the refresh's glass language specifies backdrop blur(18); the user explicitly chose the Haze library over a translucent-only approximation or hand-rolled RenderEffect.

## 2026-08-01 — 2026 design refresh: primary action buttons are white, colorScheme.primary stays #00A4DC
- **Scope:** `core/ui/component/Buttons.kt` (new `JellyfinButtons`), all screens' primary/ghost action buttons
- **Plan said:** "`:core:ui` | Theme (`#101010` bg, `#202020` surface, `#00A4DC` primary, `#AA5CC3→#00A4DC` gradient), …" (docs/PLAN.md:45)
- **Done instead:** primary action buttons (Play/Resume/Sign in/Connect/Retry) become 44dp white-fill pills with `#101010` content per the refresh; `colorScheme.primary` remains `#00A4DC` for progress, selection, accents and links. Implemented as `ButtonDefaults`-wrapper composables in `core/ui`, not an extended color scheme.
- **Reason:** the modern layer's strongest visual signature; wrappers keep the change greppable and reversible without touching the M3 color scheme that dozens of call sites rely on.

## 2026-08-01 — 2026 design refresh: card metrics and radii leave the jellyfin-web footprint
- **Scope:** `core/ui/theme/Dimens.kt` (`PosterWidth` 120→128, `ThumbWidth` 210→232, `CardCornerRadius` 8→12), `feature/detail` backdrop constants (`COMPACT_PORTRAIT_BACKDROP_FRACTION` 0.32→0.52, `PORTRAIT_BACKDROP_FRACTION` 0.40→0.46, floor 220→320, `WIDE_BACKDROP_HEIGHT` 320→360), `ItemDetailSizingTest` re-pinned to the new expected values (416/468/414/165/360/523.48dp for the existing viewports)
- **Plan said:** "**M2 Design system + Home (online).** Verify: side-by-side vs jellyfin-web home — same rows/items/order." (docs/PLAN.md:101); `:core:ui` card specs per docs/PLAN.md:45. Card widths were chosen to match jellyfin-web's home rows (M2 DoD).
- **Done instead:** poster cards become 128×192, thumbs 232×130, artwork corner radius 12dp with soft shadow + inner hairline, and the detail backdrop grows to carry the title lockup — per the 2026-refresh mocks. Sizing tests are updated to pin the NEW values in the same commits as the changes (values change, assertions and coverage do not — not a test weakening).
- **Reason:** the refresh supersedes the M2 "reads as the same product as jellyfin-web" definition; most sizing tests assert against the `Dimens` symbols and follow automatically, `ItemDetailSizingTest` pins literals and is re-pinned deliberately.

## 2026-08-01 — 2026 design refresh (Phase 3): app-wide actions on compact become a floating cluster, and chrome insets become a composition local
- **Scope:** `:app` (`AppActions.kt`, `AppScaffold.kt`, `AppChrome.kt`), `core/ui/theme/AppChromePadding.kt`, `core/ui/res/drawable/ic_jellyboost_logo.xml` (moved from `feature/auth`), contentPadding wiring in `:feature:home`, `:feature:library`, `:feature:search`, `:feature:downloads`
- **Plan said:** nothing about where the app-wide actions live on a phone; the 2026-08-01 nav-chrome entry above places them in the ≥560dp `GlassTopNav` only, and the refresh mocks show no persistent top bar at all below that width. docs/PLAN.md:13 puts "Settings behind top-bar avatar".
- **Done instead:** three points the nav-chrome entry left open.
  (1) **Compact actions.** Below 560dp the connection-status icon, Cast, SyncPlay groups and the overflow menu (Settings + the offline-mode toggle) are drawn as a right-aligned cluster of 36dp glass circles floating over the top-right corner of every top-level destination (`AppActionCluster`), status-bar padded, content passing under it. The alternative — pushing each action into the four screens' own headers — would have made four feature screens depend on connection state and SyncPlay membership; this keeps every feature exactly as reachable as it was under the combined bar and needs nothing from the screens. It is also what the mocks show (the home hero's floating glass circles).
  (2) **Inset contract.** The chrome reserves no layout space at all: the bars are siblings of the nav host inside a `Box`, and how much of the window they cover is published as `LocalAppChromePadding` — a `PaddingValues` composition local that top-level screens add to their scrollable `contentPadding`. It lives in `:core:ui` rather than `:app` because feature modules cannot depend on `:app`. Compact `top` is the status bar plus the action cluster (not zero), so a screen's non-scrolling first row — the search field — never comes to rest under the Cast button; everything below it still scrolls under the glass.
  (3) **`GlassTopNav` is glass in pieces, not one slab.** The 64dp row is transparent; the tab capsule and each action carry their own blur. A full-width blurred bar would nest a `hazeEffect` inside another `hazeEffect`, which Haze does not composite (it samples a backdrop, not an effect). The in-app fin-mark vector moved from `feature/auth` to `core/ui` so `:app` can draw it; `ServerSetupScreen` references it as `CoreUiR.drawable.ic_jellyboost_logo`, same resource name.
- **Reason:** the mocks specify the two bars but not the compact home of the actions or the inset mechanism, and none of the three could be deferred without either losing a feature on phones or double-padding every top-level screen.

## 2026-08-01 — 2026 design refresh (Phase 4a): the home hero is the first resume card, it plays, and *My Media* becomes chips on a phone
- **Scope:** `:feature:home` (`HomeScreen.kt`, new `HomeHero.kt`, `strings.xml`, `HomeSizingTest`), `:app` (`JellyfinNavHost` Home wiring, `AppScaffold.navigateToTab` visibility), `core/ui/component/LibraryCard.kt` (`libraryIcon` extracted)
- **Plan said:** "**M2 Design system + Home (online).** Verify: side-by-side vs jellyfin-web home — same rows/items/order." (docs/PLAN.md:101); Home's rows are *My Media*, *Continue Watching*, *Next Up*, *Latest …* in the server-configured order (docs/PLAN.md:72). Nothing about a hero, and no play affordance outside the detail, downloads and player screens.
- **Done instead:** four things the mocks' home screen needs.
  (1) **Hero.** The first *Continue watching* item is promoted out of its row into a full-bleed banner at the top of the list (460dp portrait / 400dp wide, both capped at 0.6 × viewport height); the row then draws `resume.drop(1)` and disappears when that is empty. No item is added or duplicated — the hero *is* the first card — and with no resume items the screen is exactly the pre-refresh column. The banner sits above the section list rather than in the RESUME section's configured slot, because a banner that runs under the status bar has to be the first thing in the column; the *rows* keep the server's order exactly as before.
  (2) **The hero's Resume pill plays.** It navigates to `Routes.Player` with the item's resume position — the same navigation `ItemDetailScreen` and `DownloadsScreen` already emit, wired through a new `HomeActions.onPlay` lambda that `:app` owns. The ghost *Details* pill is the card's existing `onItemClick`. Caveat recorded deliberately: like the downloads screen's play, this is a *solo* play and does not consult SyncPlay membership (only `ItemDetailViewModel` does), so during an active group the detail page remains the group-aware entry point.
  (3) **Quick-access chips.** Below 600dp the *My Media* tile row is drawn as one scrolling line of 38dp glass pills — one per library, plus an *Offline* pill that switches to the Downloads tab through `AppScaffold`'s existing `navigateToTab` (now `internal`). Same destinations, a sixth of the height. At and above 600dp *My Media* stays a row of the new 232×64 `LibraryCard` tiles.
  (4) **Shape breakpoint.** The hero/tiles-vs-chips branch is `maxWidth ≥ 600dp && maxHeight ≥ 560dp` (`isWideHome`), not the chrome's 560dp: 600 is the width the screen's own card sizing has always used (`homeThumbCardWidth`, unchanged and still width-only), and the height guard keeps a phone in landscape — wide but ~360dp tall — on the compact banner. `HomeSizingTest` keeps every existing assertion and gains coverage of the two new pure functions.
- **Reason:** the approved refresh plan lists the home hero as one of the user-approved convenience displays; a *Resume* button that opened a page instead of playing would be the one affordance on the screen that does not do what it says, and the play navigation it uses is the app's existing one rather than a new playback path.

## 2026-08-01 — 2026 design refresh (Phase 4b): the library grid's first page asks for the total record count
- **Scope:** `core/common/model/ItemQuery.kt` (`includeTotalCount`), `data/paging/ItemPagingSource.kt` (`ItemPage`, `onTotalCount`), `data/mapper/QueryMapper.kt`, `OnlineJellyfinRepository`/`OfflineJellyfinRepository`/`DelegatingJellyfinRepository`/`JellyfinRepository.getItemsPaged`, `:feature:library` (`LibraryUiState.totalCount`), `docs/features/library-grid.md`
- **Plan said:** docs/PLAN.md:73 specifies the LibraryGrid query without a total record count, and
  docs/features/library-grid.md records the deliberate consequence: "The end of the list is detected
  by a **short page** … which is why the request can leave `enableTotalRecordCount` off and save the
  server a COUNT per page." `ItemPagingSource`'s KDoc says the same.
- **Done instead:** the count is requested on the **first load of a paging source only** (a Paging
  `Refresh`; appends and prepends never ask), surfaced through an `onTotalCount` callback on
  `getItemsPaged` into `LibraryUiState.totalCount`, and drawn as the "N items" subtitle of the
  refreshed grid header. Every other consumer of `getItems` — search, the home rows, the offline
  grid — still sends `enableTotalRecordCount=false`; it is opt-in per query
  (`ItemQuery.includeTotalCount`, default `false`), so `QueryMapper`'s default and the tests pinning
  it are unchanged. The offline grid reports no count at all (Room holds only what was downloaded,
  and "23 items" over a 500-item library would be a lie); the header then simply omits the line.
- **Reason:** the 2026-refresh mock's library header is a title plus an item count, and the count
  has no other source — a separate `COUNT` request would cost strictly more than the one the first
  page already pays for. The "one COUNT per *page*" cost the original decision avoided is preserved:
  a full scroll of a 520-item library still costs exactly one count, on page one.

## 2026-08-01 — 2026 design refresh (Phase 4d): Downloads gets a wide-layout queue summary
- **Scope:** `feature/downloads/src/main/kotlin/dev/jellyboost/feature/downloads/DownloadsUiState.kt` (new `QueueStats` data class + `DownloadsUiState.queueStats` computed val), `DownloadsScreen.kt` (new `WideSummary`/`OnDeviceStatPanel`/`QueueStatPanel`/`NetworkStatPanel` composables replacing the compact `StorageCard` on wide layouts), `DownloadRows.kt` (m-surface card restyle of `DownloadedRow`/`QueueRow`, `ETA_GUARD_SECONDS` made `internal` so `queueStats` reuses the same ceiling-division guard a row's own ETA does), `values/strings.xml` (new stat-panel strings)
- **Plan said:** "Downloads | Room-only: *Downloaded* tab (grouped, sizes, delete) + *Queue* tab (progress %, speed, pause/resume/cancel, reorder); header storage used/free |" (docs/PLAN.md:76) — a single storage-used/free header, nothing about a queue-wide stats summary or three tablet stat panels.
- **Done instead:** on the wide layout (`!queueRowCompact(maxWidth)`, the screen's existing 480dp breakpoint — no new one invented), the compact storage card is replaced by three "m-surface" stat panels: on-device storage (unchanged data), a new "QUEUE" panel (item count, total remaining bytes, an aggregate transfer speed and a ceiling-division ETA — all summed from fields `DownloadsUiState` already carries: `queue`'s `displayTotalBytes`/`bytesDownloaded` and `speeds`), and the Wi-Fi-only toggle. Everything else on the screen — every row action, both dialogs, every ViewModel method — is unchanged; this is otherwise a pure restyle to the approved claude.ai/design "2026 refresh" mocks (spec "4d Downloads").
- **Reason:** user-approved integration of the modernized design system (per the design-refresh governance entries above); "downloads tablet stats" is explicitly named as a pre-approved "convenience display" in STATUS.md's design-refresh entry, alongside the home hero, card overlay metadata, library count tiles and detail cast rail — this entry formalizes exactly what that display consists of and where its numbers come from, since PLAN.md's own Downloads line predates the refresh and does not describe it.

## 2026-08-01 — 2026 design refresh (Phase 5): the unmocked surfaces sweep to the established system
- **Scope:** `core/ui/theme/GlassDefaults.kt` (new public `Modifier.mSurface`, hoisted from `:feature:downloads`' private copy), `core/ui/component/JellyfinTextField.kt` (new `leadingIcon` param, additive), `:feature:settings` (`SettingsScreen.kt`, `SettingsRows.kt`), `:feature:search` (`SearchScreen.kt`), `:player` (`SyncPlayGroupsScreen.kt`, `SyncPlayGroupSheet.kt`, `SyncPlayQueueSheet.kt`, `PlayerSheets.kt`), `:feature:library` (`LibraryFilterSheet.kt`, `LibrarySortMenu.kt`, plus a `SnackbarHost` straggler in `LibraryGridScreen.kt`), `:feature:detail` (a `SnackbarHost` straggler in `ItemDetailScreen.kt`), `:player` (`PlayerScreen.kt` `SnackbarHost` straggler)
- **Plan said:** docs/PLAN.md describes Settings, Search and SyncPlay only in terms of behaviour ("prefs, account, storage location picker, sign out"; "500ms debounce … sectioned"; the SyncPlay milestone notes) and predates the refresh entirely — it says nothing about `TopAppBar` vs. a glass header, `OutlinedTextField` vs. `JellyfinTextField`, or `Card`/`AlertDialog` vs. "m-surface"/panel treatment. The 2026-08-01 nav-chrome and Phase 4b/4d entries above already establish that this refresh supersedes the plan's stock-M3 widget choices screen by screen; this entry is Phase 5 doing the same for the four surfaces the mocks never rendered.
- **Done instead:** a pure restyle of every surface the Phase 1-4 mocks did not cover, to the idiom those phases already landed — no navigation, state or string-content changes anywhere.
  (1) **`Modifier.mSurface` hoisted to `core/ui`.** SyncPlay's group/queue rows wanted the identical "m-surface" card fill `:feature:downloads` built privately in Phase 4d; a second private copy would drift the moment either screen's card language moved half a step, so it moved to `GlassDefaults.kt` (same file `glassSurface` lives in) and `:feature:downloads`' copy now delegates to it. Signature and behaviour unchanged.
  (2) **`JellyfinTextField` gains `leadingIcon`.** `:feature:search`'s field is the first `JellyfinTextField` call site that wants a leading glyph; the parameter is additive (`null` default) so every existing caller is unaffected.
  (3) **Settings and SyncPlay Groups trade their `TopAppBar` for the `LibraryGridScreen` glass header** (back + home `GlassIconButton`s, `ScreenTitle`) — SyncPlay Groups keeps its trailing *Create* action as a third glass circle where the old bar's `actions` slot sat. `SettingsSection`'s heading moves to the shared `JellyfinTypeExtras.SectionTitle` style but **keeps its primary accent colour** (the spec left this an open choice): a scrolling preference list has no artwork to orient by, so the accent stays the one piece of wayfinding a thumb flicking past divider lines gets.
  (4) **Every `AlertDialog` reached from a Phase 5 file** (Settings' sign-out and storage-switch dialogs, SyncPlay's create-group and leave-confirmation dialogs, the player's audio/subtitle/quality/speed picker) gets the same panel treatment `LoginScreen`'s Quick Connect dialog established in Phase 4f: `containerColor = colorScheme.surface` plus a `GlassDefaults.PanelHairline` border on `shapes.extraLarge` — dialog internals (radios, `TextButton`s) are untouched, per the spec's own "do not rebuild dialog internals" note.
  (5) **SyncPlay's now-playing queue-row tint becomes primary@12%**, replacing `colorScheme.secondaryContainer` — the spec named this an open choice ("stays `secondaryContainer` or primary@12%, choose one") and resolved it in the sweep-scope section itself; this entry just records where the constant lives (`SyncPlayQueueSheet.kt`'s `NOW_PLAYING_TINT_ALPHA`).
  (6) **Every remaining stock-M3 control gets its refresh equivalent**: `OutlinedTextField` → `JellyfinTextField` (search field, SyncPlay's create-group field), `Card`/`OutlinedButton`/`Button` → m-surface panel + `PrimaryPillButton`/`GhostPillButton` (SyncPlay's active-group card and group rows), `FilterChip` → `PillChip` (SyncPlay's repeat-mode picker, the library filter sheet's genre/year/played chips), plain `TextButton`/`Button` sheet actions → `GhostPillButton`/`PrimaryPillButton` (the filter sheet's Clear/Apply row), default-styled `CircularProgressIndicator` → the shared inline-hint spinner colours (SyncPlay's "joining" row), and `ModalBottomSheet`/`DropdownMenu` gain an explicit `containerColor = colorScheme.surface` (plus a hairline border on the sort menu).
  (7) **Three `SnackbarHost`s that had slipped through earlier phases without a `PillSnackbar` builder** — `LibraryGridScreen.kt`, `ItemDetailScreen.kt`, `PlayerScreen.kt` — now pass one, so no snackbar anywhere in the app still draws the stock M3 shape. The app-wide connection-status/offline messaging already routed through `PillSnackbar` (Phase 3); there is no separate persistent "offline banner" component left to restyle, since the refresh replaced it with the chrome status icon + snackbar in that same phase.
- **Reason:** user-approved integration of the modernized design system (per the design-refresh governance entries above); Phase 5's own brief is exactly "sweep the surfaces the mocks did not cover so nothing in the app reads legacy," and every item above is either dictated by the sweep spec verbatim or a straggler the spec's own greps named.

## 2026-08-01 — 2026 design refresh (chrome readability): a protective top scrim, darker chrome glass, and buttons drawn at the size they declare
- **Scope:** `core/ui/theme/JellyfinGradients.kt` (new `TopChromeScrim`), `core/ui/theme/GlassDefaults.kt` (new `ChromeFill`, new `tint` parameter on `Modifier.glassSurface`), `core/ui/theme/Dimens.kt` (new `MinTouchTarget`), `core/ui/component/JellyfinButtons.kt` (all three buttons rebuilt off `Button`), `:app` (`AppScaffold.kt`, `AppChrome.kt`, `AppActions.kt`, `GlassTopNav.kt`, `GlassBottomNav.kt`, `AppChromeTest`), `:player` (`CastRouteButton.kt`, `PlayerControls.kt` call site)
- **Plan said:** the approved 2026-refresh mocks specify the chrome as glass *pieces* over a transparent bar with **no scrim of any kind** behind them, filled with white@6% (`GlassDefaults.Fill`) throughout, and specify the app-wide action circles at 36dp with the pill buttons at 44dp / 36dp. The 2026-08-01 nav-chrome entry above records that arrangement verbatim ("the row between them is transparent"), and docs/PLAN.md says nothing about chrome contrast at all.
- **Done instead:** four departures, all user-reported defects on the test tablet.
  (1) **A protective band behind the top chrome.** `JellyfinGradients.TopChromeScrim` (background@80% → @45% → transparent) is drawn by `AppScaffold` as a **sibling** between the nav host and the bars, sized to the top inset plus the chrome band, gated on the same `isTopLevel` condition and faded on the same clock as the bar it protects. It is deliberately *not* a background on `GlassTopNav`'s row: that row's glass samples the `hazeSource` around the nav host, so a scrim inside the source would be blurred into the very surfaces it protects, and a scrim inside a `hazeEffect` would be sampling an effect rather than a backdrop, which Haze does not do. The mocks' transparent bar is preserved in every other respect — the pieces still float, and the page still shows through between them.
  (2) **Chrome-level glass is tinted dark, not white.** `GlassDefaults.ChromeFill` (background@45%) replaces `Fill` on the top nav's tab capsule, the four app action circles, the compact action cluster and the floating bottom pill; `Modifier.glassSurface` gained an optional `tint` parameter to carry it. White@6% over a blurred *bright* backdrop leaves white glyphs and `onSurfaceVariant` tab labels sitting on a near-white surface — the reported "logo and tabs unreadable over the hero". Card-level and in-content glass (overlay badges, metadata pills, panels) is untouched and still `Fill`, because it already sits on artwork its own card has scrimmed.
  (3) **The buttons are rebuilt off `Box`/`Row` rather than M3 `Button`.** `Surface` applies `minimumInteractiveComponentSize()` *inside* the caller's modifier chain, so a caller's `.size(36.dp).glassSurface(…)` clipped, blurred and outlined the 48dp node underneath it: every glass circle in the app drew at 48dp regardless of the 34/36/44dp it declared, and `GhostPillButton`'s glass overflowed its own 44dp pill. Each button now puts the caller's modifier outermost, then a `Dimens.MinTouchTarget` (48dp) frame, then the visual at its declared size, then the click target inside the visual's clip. **Touch targets are not shrunk** — the frame reserves 48dp on both axes so Compose's automatic touch slop has room and neighbours cannot crowd it; what changes is that a row of these buttons is now 48dp tall around a 36dp circle. Arrangement spacing at the call sites this agent owns is adjusted to suit (`AppActions` drops to a zero gap, since the frames already leave the mocks' 12dp between circles).
  (4) **Consequences of (3) that the mocks do not cover.** `ActionClusterHeight` becomes *derived* (`ActionClusterTopGap + Dimens.MinTouchTarget` = 56dp, was a literal 44dp that matched nothing that was drawn), `LocalAppChromePadding` gains `Dimens.SpaceSmall` of clearance over the bar height on both variants, both top bars consume `safeDrawing` top+horizontal instead of `statusBars` alone (a landscape display cutout is a horizontal inset), the top nav's tab capsule is weighted and ellipsises so a 560–740dp window cannot push the trailing actions off the edge, the chrome's *exit* animation is halved (`NAV_TRANSITION_MILLIS / 2`) so the fading cluster stops overlapping a pushed screen's own top-right buttons — the padding animation stays on the full clock, which is all `AppScaffold`'s KDoc reasoning requires — and `CastRouteButton` is finally given `glassContainer = true` by `:app`, which is what stops it drawing an empty glass ring while there is no receiver to route to.
- **Reason:** all four are user-reported visual defects on device, not preferences: the brand mark and tab labels were unreadable over a bright hero frame, a screen's first row overlapped the action cluster, the cluster overlapped pushed screens' own buttons through the whole 300ms cross-fade, the trailing actions ran off a 560dp window, and an empty glass circle appeared where Cast had nothing to offer. The mocks were drawn over a single dark still; none of them describes what the chrome has to do over arbitrary library artwork.
- **Test pins updated in the same commit:** `AppChromeTest` gains a pin on the derived `ActionClusterHeight` (56dp). No existing assertion was removed or relaxed.

## 2026-08-01 — Top-nav tabs: labels only on the selected tab
- **Scope:** `app/src/main/kotlin/dev/jellyboost/app/GlassTopNav.kt`
- **Plan said:** (2026-refresh mock spec, `screens/home-landscape.html` / integration plan Phase 3) "GlassTopNav: 64dp, brand mark, 36dp labeled pill tabs" — all four tabs labelled.
- **Done instead:** unselected tabs draw icon-only (the icon takes the label as its content description); only the selected tab keeps the icon+label white pill.
- **Reason:** user-reported after the device walk — on a portrait tablet (~1066dp) the four French labels ("Bibliothèques", "Téléchargements"…) never fit and every tab showed cut-off text; the user asked for icons instead. Ellipsised-by-design degradation read as broken, and icon-only unselected tabs fit every width ≥560dp with no truncation in any locale.

## 2026-08-01 — library tiles count their titles with a per-library COUNT request, not `ChildCount`
- **Scope:** `core/common/model/LibraryView.kt` (`childCount` → `itemCount`), `data/mapper/ItemMapper.kt` (`toLibraryView` no longer reads `dto.childCount`), `data/OnlineJellyfinRepository.kt` (`getUserViews` + new `itemCountOrNull`), `data/cache/ItemEntityMapper.kt` (KDoc only), `feature/home/HomeScreen.kt`, `feature/library/libraries/LibrariesScreen.kt`, tests in `OnlineJellyfinRepositoryTest` / `ItemMapperTest` / `ItemEntityMapperTest`
- **Plan said:** docs/PLAN.md:72 lists the home screen's server calls exactly — `getUserViews` (MOVIES/TVSHOWS only), `getResumeItems(limit=20)`, `getNextUp(limit=20)`, `getLatestMedia(parentId, 16)` per library — with no per-library count request. The tile's "N items" subtitle was implemented off the `ChildCount` field `getUserViews` already returns.
- **Done instead:** `getUserViews` now issues one extra `getItems` request per *supported* library — `parentId=<library>`, `includeItemTypes=[Movie, Series]`, `recursive=true`, `limit=0`, `enableTotalRecordCount=true`, images and user data off — and reports its `totalRecordCount` as `LibraryView.itemCount`. The requests are launched together under one `coroutineScope`, so the home load pays one extra round trip in total rather than one per library, and a failing count is swallowed per library (logged, `itemCount = null`, the tile draws its name alone) instead of failing the whole libraries row and with it the home screen. `ChildCount` is no longer read for library views at all; the offline path is unchanged (Room stores no count, `itemCount` stays `null`).
- **Reason:** `ChildCount` on a `CollectionFolder` is **not** the number of titles in the library — it counts the folder's direct children, i.e. its configured media folders. Verified against the dev server (10.11.11) on 2026-08-01: `/UserViews` reports `ChildCount=3` for the *Films* library and `6` for *Séries*, while `/Items?ParentId=…&IncludeItemTypes=Movie&Recursive=true&Limit=0` answers `TotalRecordCount=177` and the same query with `IncludeItemTypes=Series` on *Séries* answers `20`. The user's own server showed the same defect ("1" for 177 movies, "9" for 20 series). No field on `/UserViews` carries the real number, so a count query is the only source. `[Movie, Series]` + `recursive=true` mirror `LibraryUiState.GRID_ITEM_TYPES` so a tile and the grid it opens can never report different totals.
- **Test pin updated in the same commit:** `ItemMapperTest`'s "carries a library's item count when the server reported one" pinned the old behaviour (`childCount = 412` → `LibraryView.childCount = 412`). It is now "never reads a library's item count from the collection folder's `ChildCount`" and asserts the mapper leaves `itemCount` unset — the corrected contract. Nothing was deleted or relaxed: three new `OnlineJellyfinRepositoryTest` cases cover the count query's shape, its per-library failure fallback, and the no-supported-libraries case, and `ItemEntityMapperTest` gains a pin that a cached library restores with no count even when its DTO carried a `ChildCount`.

## 2026-08-01 — Downloads: chrome is pinned only when the window is wide *and* tall
- **Scope:** `feature/downloads/src/main/kotlin/dev/jellyboost/feature/downloads/DownloadsScreen.kt` (new `chromePinned`/`PINNED_CHROME_MIN_HEIGHT`, `DownloadsChrome`, `PinnedChromeLayout`, `UnifiedScrollLayout`, `DownloadsBody`; `DownloadedTab`/`QueueTab` composables become the `LazyListScope` extensions `downloadedRows`/`queueRows`), `DownloadsScreenTest` (six new breakpoint tests), `docs/features/downloads.md`
- **Plan said:** the 2026-refresh spec "4d Downloads" says of this screen's layout classes "do NOT invent a new breakpoint", and DECISIONS 2026-08-01 ("Downloads gets a wide-layout queue summary") records that the wide treatment is chosen by "`!queueRowCompact(maxWidth)`, the screen's existing 480dp breakpoint — no new one invented". docs/PLAN.md:76 describes the screen's content but says nothing about its scroll structure, which until now was: a non-scrolling column of header + summary + tab row, above a list that scrolls inside whatever height is left.
- **Done instead:** the *style* decision is still width-only and still the existing breakpoint (`wide = !queueRowCompact(maxWidth)`; the storage card vs. three stat panels, tab shape, bulk-pill placement and `QueueRow`'s two-tier/one-tier split are all unchanged). A *second, separate* decision now governs whether that chrome is **pinned**: `chromePinned(maxWidth, maxHeight) = !queueRowCompact(maxWidth) && maxHeight >= 480.dp`. Where it is false — every phone, portrait and landscape — the screen becomes a single `LazyColumn` whose leading item is the chrome, followed by the compact bulk-action bar and the selected tab's rows, so the whole page scrolls as one. Where it is true (tablets in either orientation) the previous structure and appearance are kept exactly. Both paths render rows through the same `LazyListScope` extensions and the same `DownloadsChrome`, so no row code is duplicated; the delete-confirmation state moved up to `DownloadsContent` (keyed on the selected tab, so switching tabs still drops it) because a `LazyListScope` extension is not a composition and cannot `remember`.
- **Reason:** user-reported defect on a phone. In landscape (~800×360dp) the width breakpoint elected the tablet summary while 360dp of height was entirely consumed by header + panels + tab row, and since nothing on the screen scrolled, the queue list was unreachable. In portrait the chrome pinned about half the screen and only the list scrolled, inside the bottom half. The 480dp height figure is deliberately the *same number* as `COMPACT_MAX_WIDTH` applied to the other axis, so the screen still carries one breakpoint value rather than two; it separates the cases with room to spare (a test tablet in landscape is ~1000dp tall and stays pinned; no phone in landscape is anywhere near it). The spec's "no new breakpoint" instruction is about the screen's width classes, which are untouched — this adds a viability guard on the other axis that the mocks, drawn at tablet sizes only, never had to consider.

## 2026-08-01 — Settings gains an About section with the app version
- **Scope:** `feature/settings/SettingsScreen.kt` (new `AboutSection`, `appVersion` parameter), `feature/settings/res/values/strings.xml`, `app/JellyfinNavHost.kt`
- **Plan said:** docs/PLAN.md:77 scopes the Settings screen to "prefs, account, storage location picker, sign out (clears SecureCredentialStore, optional delete downloads)" — no version display.
- **Done instead:** a final About section under Account shows the installed version as an info row. The value is `BuildConfig.VERSION_NAME` passed from `:app` at the `SettingsScreen` call site — the feature module cannot see `:app`'s BuildConfig, and the suffixed name (`-debug`/`-debugsigned`) is exactly the string that distinguishes the installed variants, so reading it where it exists beats duplicating a version constant in the feature. Not routed through `SettingsUiState`: it is build-time constant, not state.
- **Reason:** user request (2026-08-01) — surface the app version in Settings.

## 2026-08-01 — M12 cast: the profile caps AAC at stereo, device-measured
- **Scope:** `player/src/main/kotlin/dev/jellyboost/player/deviceprofile/CastDeviceProfile.kt`,
  `player/src/test/kotlin/dev/jellyboost/player/deviceprofile/CastDeviceProfileTest.kt`
- **Plan said:** a static, conservative cast profile — H.264/AAC up to 1080p, HLS-`ts` — with no
  audio-channel constraint anywhere; the milestone entry and `docs/notes/chromecast-m12-plan.md`
  describe channel count only as a non-issue.
- **Done instead:** capped AAC at 2 channels on both the transcode and direct play. The HLS video
  `TranscodingProfile` now sets `maxAudioChannels = "2"` (the server puts
  `TranscodingMaxAudioChannels=2` on the `TranscodingUrl`), and `CODEC_PROFILES` gained two `aac`
  entries — one `CodecType.VIDEO_AUDIO`, one `CodecType.AUDIO` — each constraining
  `ProfileConditionValue.AUDIO_CHANNELS` to `≤ 2`, so a direct-played video's audio track and a
  direct-played audio-only file are held to the same ceiling as the transcode.
- **Reason:** device-measured on a real Chromecast Ultra (2026-08-01), not assumed. The Default
  Media Receiver (CC1AD845) rejects **any** AAC stream with more than 2 channels with CAF
  `detailedErrorCode: 104` (`MEDIA_SRC_NOT_SUPPORTED`) — reproduced in both HLS-ts and progressive
  mp4 (2×2 matrix of channels × container: both 2ch cells played, both 6ch cells failed), so the
  container was never the variable. AC3/EAC3 5.1 passthrough also failed (`LOAD_FAILED`), and
  HLS-fMP4 (`SegmentContainer=mp4`) does not work at all on this receiver at either channel count
  (load accepted, no media session ever opens, no error) — it was ruled out as a workaround rather
  than adopted. Stereo AAC is the only cell of that matrix that played consistently, so it becomes
  the ceiling rather than a per-receiver guess. This trades 5.1 for playback on the Default Media
  Receiver; a per-device-profile revisit (so a receiver that does accept 5.1 is not held to this
  floor) is already deferred to M12 phase 2 alongside the existing 4K/HEVC/AC3 detection deferral.

## 2026-08-01 — Home rows answer in the same card shape offline as online, and the wide hero's copy is height-bounded
- **Scope:** `data/src/main/kotlin/dev/jellyboost/data/OfflineJellyfinRepository.kt` (new private `List<JellyfinItem>.asHomeCards()`, applied to `getResumeItems` / `getNextUp` / `getLatestMedia`), `feature/home/src/main/kotlin/dev/jellyboost/feature/home/HomeHero.kt` (`WideHeroCopy` takes the banner height, fills it, insets by the new `wideHeroCopyTopInset` and the rail, and weights the overview; new `wideHeroCopyHeight`), tests in `OfflineJellyfinRepositoryTest` (+3) and `HomeSizingTest` (+6)
- **Plan said:** docs/PLAN.md, "Data layer" — both repositories map onto `JellyfinItem` so that a cached item and a freshly fetched one are indistinguishable downstream, the offline read path rebuilding items from the stored `BaseItemDto` blob; and docs/PLAN.md:83 has the download enqueue cache that blob **in full** (`fields=[MEDIA_SOURCES, MEDIA_STREAMS, PATH, OVERVIEW, GENRES, CHAPTERS, TRICKPLAY, PEOPLE,…]`) so the offline detail page works with no server. Nothing in the plan says a home *row* should carry less than the blob holds. The 2026-refresh mock spec (4a) fixes the wide hero's copy inset at a flat 104dp on a 400dp banner.
- **Done instead:** (1) the three offline **home-row** reads clear `overview` before returning, so a home card carries exactly what `OnlineJellyfinRepository.CARD_FIELDS` asks the server for. `getItem` and every detail-facing read are untouched — the blob's synopsis is still the offline detail page's only source. (2) The wide hero's copy block is no longer free-standing at the banner's top: it takes the banner's full height, insets itself by `wideHeroCopyTopInset(heroHeight)` above and `HeroRailOverlap` below, clips to those bounds, and the overview is the one weighted child (`weight(1f, fill = false)`), so it absorbs whatever room is left and ellipsizes instead of pushing the buttons out of the banner. (3) That top inset is the mock's 104dp expressed as a fraction of the banner (400 × 0.26 = 104, capped at 104), so the mocks' banner is unchanged to the pixel while a banner that `heroHeight` capped short gives the lockup back the room a flat literal would have spent on empty space.
- **Reason:** user-reported defect on the test tablet — in **offline** mode the *Continue watching* hero drew a synopsis that online mode never shows, and the extra paragraph pushed the resume button down over the section below the banner. Root cause is the asymmetry above (online rows are lean by request, offline rows are detail-shaped because a download caches everything), and the layout had no ceiling, because the banner is a fixed-height box that the rows below deliberately overlap by 48dp — copy that outgrows it draws straight over them. Fixing only the data would leave the same trap for the next field that differs; fixing only the layout would leave the two modes visibly different. Dropping the field at the repository rather than hiding it in the hero is what keeps the plan's "indistinguishable downstream" promise true for the home rows, in both directions.
- **No test was weakened.** `OnlineJellyfinRepositoryTest`'s *getResumeItems asks the server for the requested number of lean cards* already pinned the online half (`fields == [PRIMARY_IMAGE_ASPECT_RATIO]`) and is untouched; the new offline pins are its counterpart, plus one that the offline detail page still reads the cached overview.

## 2026-08-03 — Cast poster URL goes to the receiver unsigned (audit CAST-06)
- **Scope:** `player/src/main/kotlin/dev/jellyboost/player/cast/CastSpecMapper.kt`, `CastSpecMapperTest`, `docs/features/chromecast.md`
- **Plan said:** docs/PLAN.md M12 — the phone "appends api_key to every URL the receiver fetches (it bypasses the OkHttp auth interceptor)"; the implementation applied that to the media URL, every subtitle URL and the poster, with `CastSpecMapperTest` pinning the signed poster.
- **Done instead:** the poster now passes through unsigned; only the media and subtitle URLs — the fetches that actually require credentials — carry the token. The test *"the poster is signed like every other URL the receiver fetches"* was deliberately replaced by *"the poster is not signed — the token goes only where the fetch needs it"* (a behavior change, not a weakened assertion).
- **Reason:** security audit CAST-06 — every URL handed to the Default Media Receiver is republished verbatim in its `MediaStatus`, readable by any sender on the LAN, and Jellyfin image endpoints answer 200 with no credentials (probed 2026-07-31, recorded in the mapper's own comment). The poster's token bought nothing and added a third place the account's long-lived session token leaks (plus a plaintext HTTP fetch on non-TLS servers). The plan's rule exists for fetchability, not secrecy; the media/subtitle URLs keep the token because Jellyfin offers no scoped or short-lived stream credential — that residual exposure is documented as an accepted risk in `docs/features/chromecast.md`. Cost if a server ever requires auth for images: a blank poster card on the receiver, never a playback failure.

## 2026-08-03 — Sign-out leaves the SyncPlay group before revoking the token (audit NET-03)
- **Scope:** `core/network/.../SignOutHook.kt` (new), `SessionRepository.kt`, `player/.../syncplay/SyncPlaySignOutHook.kt` (new), `SyncPlayController.kt` (`leaveBeforeSignOut`, local-only `watchSignOut`), `NetworkModule`/`SyncPlayModule`, tests
- **Plan said:** PLAN.md M1 describes sign-out as "report session ended, wipe credential store, clear client, report LoggedOut" and specifies no pre-revocation coordination with other features.
- **Done instead:** a small cross-module seam, `dev.jellyboost.core.network.SignOutHook` (multibound set awaited by `SessionRepository.signOut` before `reportSessionEnded`), with SyncPlay contributing `SyncPlaySignOutHook` so the group leave travels on a still-valid token; the controller's `LoggedOut` watcher became local-teardown-only. The `SyncPlayControllerTest` case *"signing out leaves the group"* — which pinned the old, broken ordering by asserting the `LeaveGroup` call happens on the `LoggedOut` transition — was replaced by two stronger tests: the hook path sends `LeaveGroup`, and the `LoggedOut` transition tears down locally without a server call.
- **Reason:** the previous order made the documented explicit group-leave a guaranteed 401 and left the session as a phantom group member server-side; a multibound hook set is the smallest mechanism that preserves module direction (`core:network` cannot see `:player`).

## 2026-08-03 — PlayerViewModel carries a justified `LargeClass` suppression
- **Scope:** `player/src/main/kotlin/dev/jellyboost/player/ui/PlayerViewModel.kt`
- **Plan said:** nothing directly; the M10 audit backlog's answer to PlayerViewModel size was decomposition, executed in `26cc91af` (PlaybackSessionController, position hot path, reporter split).
- **Done instead:** the 2026-08 audit-fix merge (player + cast + syncplay branches, each adding small per-fix glue) nudged the remaining façade past detekt's default 600-SLOC `LargeClass` threshold (~662). Rather than extract another collaborator, the class now carries `@Suppress("LargeClass")` with an in-code rationale, mirroring `SyncPlayController`'s precedent.
- **Reason:** the machinery is already out — what remains is the UI façade wiring collaborators to one screen. The only cohesive candidates left (cast handoff, track-change decisions) are thin glue over `source`/session state; extracting them publishes that state to a new collaborator, a larger surface than the ~60 SLOC it saves, and would churn freshly-fixed code paths right after the audit wave. Revisit if the class grows again for any other reason.

## 2026-08-05 — A11y: pill buttons get a minimum height instead of a required height
- **Scope:** `core/ui/src/main/kotlin/dev/jellyboost/core/ui/component/JellyfinButtons.kt` (`PillFrame`), part of the 2026-08-05 accessibility audit remediation (docs/audits/accessibility-audit-2026-08-05.md, SCALE-02)
- **Plan said:** docs/PLAN.md:101 "M2 Design system + Home (online). Verify: side-by-side vs jellyfin-web home — same rows/items/order." The component's own KDoc pins the stronger constraint the audit collides with: "the pill must stay at the height the design specifies" — enforced via `Modifier.requiredHeight(height)`.
- **Done instead:** `requiredHeight(height)` becomes `requiredHeightIn(min = height)`: the design height remains the floor at fontScale 1.0 (pixel-identical rendering in the default case), but the pill may grow vertically when accessibility font scales make the label taller than the drawn capsule, instead of clipping it. (Written up first as `defaultMinSize(minHeight = height)`; that would have been a no-op here. `PillFrame`'s outer `Box` sets `heightIn(min = Dimens.MinTouchTarget)` **with `propagateMinConstraints = true`**, so the row receives a non-zero incoming `minHeight`, and `defaultMinSize` applies its minimum only when the incoming one is zero — every pill would silently have drawn at the 48dp touch frame's height instead of its own 44dp/36dp. `requiredHeightIn` replaces the incoming height range with `[height, ∞)`, which is exactly the intended "floor, not cap".)
- **Reason:** WCAG 1.4.4 — `requiredHeight` overrides constraints in both directions, so at fontScale ≥1.5 the label is vertically clipped inside every primary/ghost button in the app. A label you cannot read defeats the design the fixed height protects. The KDoc is updated in the same change to document the floor-not-cap rule and why.

## 2026-08-05 — A11y: player orientation lock respects the user's rotation setting
- **Scope:** `player/src/main/kotlin/dev/jellyboost/player/ui/PlayerScreen.kt` (`ImmersiveLandscapeEffect`), accessibility audit remediation (MANIFEST-01)
- **Plan said:** docs/PLAN.md:108 "M9 Polish: trickplay scrubber, segment skip, PiP, gestures, speed/quality, full settings, tablet/landscape." — implemented as an unconditional `SCREEN_ORIENTATION_SENSOR_LANDSCAPE` for the lifetime of the player composition.
- **Done instead:** the player requests `SCREEN_ORIENTATION_USER` instead of forcing sensor-landscape: default behaviour on a rotation-unlocked device is unchanged (video still plays landscape when the device is turned), but a user whose system rotation is locked to portrait — including fixed-mount (wheelchair/bed) setups — is no longer overridden. Save/restore and PiP-suspension mechanics are untouched.
- **Reason:** WCAG 1.3.4 (Orientation, AA) permits a forced orientation only where essential; video playback does not qualify, and the app already renders the player at arbitrary aspect ratios (PiP, resizeable). `SCREEN_ORIENTATION_USER` is the smallest change that removes the override while keeping the intended fullscreen-landscape experience for everyone who hasn't locked rotation.

## 2026-08-05 — A11y: an inert chip is its own component, not a disabled one
- **Scope:** `core/ui/src/main/kotlin/dev/jellyboost/core/ui/component/PillChip.kt` (new `InfoPillChip`, `ChipFrame`, `ChipSurface`), `feature/detail/src/main/kotlin/dev/jellyboost/feature/detail/ItemDetailHeader.kt` (genre chips); accessibility audit remediation wave 2 (docs/audits/accessibility-audit-2026-08-05.md, A11Y-06/A11Y-14/M3)
- **Plan said:** nothing directly; `PillChip`'s own KDoc pinned the mechanism — "`enabled = false` leaves the chip visible but inert, which is how the detail screen shows genres: they look like the filters they will one day be, and do nothing today" — and the detail screen's genre row was written against exactly that sentence.
- **Done instead:** genres draw an `InfoPillChip`: the same capsule, with no click node, no `Role` and no state at all. `enabled = false` survives on `PillChip` for its honest meaning — a filter that cannot be applied *right now*. The interactive chip also became `selectable` (real `selected` semantics, which the filter rail never had) inside a 48dp invisible frame, so the two components are no longer distinguishable only by a boolean.
- **Reason:** `enabled = false` is a *claim*: TalkBack announces "disabled", which tells a user that a control exists and that they cannot use it — and it will stay disabled forever, because a genre on a detail page was never a control. Eleven filter chips saying nothing about their on/off state (A11Y-06) and a row of genres saying "disabled" (A11Y-14) are the same bug from two directions: the component had one path for "tappable" and used the disabled path for "not a thing you tap". Two components with two truthful semantics is the smallest fix that cannot drift back.
- **No test was weakened.** No test pinned the disabled-genre path.

## 2026-08-05 — A11y: a card's progress is spoken as words, not exposed as a progress bar
- **Scope:** `core/ui/src/main/kotlin/dev/jellyboost/core/ui/component/MediaCardArtwork.kt` (`InsetProgressBar`), new `MediaCardFacts.kt`; accessibility audit remediation wave 2 (A11Y-03/CR-6)
- **Plan said:** the audit's own fix sketch for A11Y-03 is `progressBarRangeInfo` semantics on the resume bar, and CR-3 lists "zero `progressBarRangeInfo`" repo-wide among the things to fix.
- **Done instead:** the bar takes `clearAndSetSemantics {}` and the card's merged description carries `"45% watched"` — or the visible "22m left" chip's own words when the card draws one. No `progressBarRangeInfo` anywhere on a card.
- **Reason:** the two fixes are mutually exclusive, and the audit's other finding decides which wins. CR-6 makes the whole card **one** merged node; a child carrying range info inside it either merges into that node (a bare "45 percent" appended to the sentence) or has to be kept out of the merge, which puts the card back to two stops — the second of them a progress bar with no name, which is the shape A11Y-03 was complaining about. Range info earns its place on a *control* (the player's seek bar, which has it via the real `Slider`); on a card the resume bar is one fact among six, and a fact is best said in words, in the same breath as the title it belongs to.
- **No test was weakened.** New pins in `MediaCardFactsTest` cover the percentage's rounding, clamping and its position in the sentence.

## 2026-08-05 — A11y: an in-flight auth field stays enabled, and the ViewModel makes that safe
- **Scope:** `feature/auth/src/main/kotlin/dev/jellyboost/feature/auth/ServerSetupScreen.kt`, `LoginScreen.kt`, `ServerSetupViewModel.onAddressChange`, `LoginViewModel.onUsernameChange`/`onPasswordChange`/`onPublicUserSelected`, tests in both ViewModel test classes; accessibility audit remediation wave 4a (docs/audits/accessibility-audit-2026-08-05.md, F17)
- **Plan said:** the audit's fix sketch for F17 is `readOnly = true` in place of `enabled = false`, keeping the field a focusable node that cannot be typed into. `:core:ui`'s `JellyfinTextField` exposes no `readOnly` parameter, and wave 4a's brief scopes this change out of `:core:ui`.
- **Done instead:** the fields stay plainly `enabled` through an in-flight probe/sign-in, and the *state holders* refuse the edit: `onAddressChange` returns early while `isConnecting`, the three credential entry points while `isSigningIn`. The field is therefore focusable, readable and announced normally, and its contents cannot move.
- **Reason:** the accessibility goal is the focus anchor, not the keyboard — `enabled = false` destroys the node a TalkBack user is standing on the moment they press the button, which is the exact moment they need it. Guarding the state holder is a stronger guarantee than `readOnly` would have been, and one the architecture already wants: `connectTo`/`signIn` capture their input before launching, so an edit landing mid-request could only ever produce a screen whose fields disagree with the result it is about to report. It is also unit-testable, which a Compose-only `readOnly` flag is not. `readOnly` on `JellyfinTextField` remains the better component-level answer and is reported back as a `:core:ui` gap for whoever owns that module next.
- **No test was weakened.** Three new cases pin the guard and its release.

## 2026-08-05 — A11y: search shows its result count rather than announcing it invisibly
- **Scope:** `feature/search/src/main/kotlin/dev/jellyboost/feature/search/SearchScreen.kt` (new `ResultCountLine`), `SearchUiState.resultCount`, `feature/search/src/main/res/values/strings.xml`; accessibility audit remediation wave 4a (A11Y-09)
- **Plan said:** docs/PLAN.md, "Screens" → Search specifies a debounced field over one capped request, rendered as one section per item type — no count anywhere. The audit asks only that results be *announced*.
- **Done instead:** a visible muted count line ("12 results") sits under the field and carries the polite live region, instead of a zero-sized or `invisibleToUser` announcer node.
- **Reason:** an announcer with no visual presence is a node a screen-reader user hears once and can never navigate back to, and one nobody can verify on a device walk. The count is also honestly useful on screen: the three sections share a single 50-item cap, and each heading only counts its own type, so "how much did this find" is a question the screen could not answer before. This is a visible addition to a designed screen, hence this entry; it is one muted `bodySmall` line at the existing screen padding, above content that already scrolls.

## 2026-08-05 — A11y: a settings choice group's caption is drawn but not spoken
- **Scope:** `feature/settings/src/main/kotlin/dev/jellyboost/feature/settings/SettingsRows.kt` (`SettingsChoiceGroup`, `SettingsChoiceRow`, new `choiceRowDescription`), `SettingsScreen.kt` call sites, `SettingsRowsTest` (new); accessibility audit remediation wave 4a (F12)
- **Plan said:** the audit offers two fixes for the unassociated choice-group heading — a traversal-group container so the caption is read on entering the group, or folding the group name into each option's semantics.
- **Done instead:** the fold, plus `clearAndSetSemantics {}` on the caption itself, which makes it a visible label a screen reader never reads on its own. `groupLabel` is a **required** parameter of `SettingsChoiceRow`, so a future group cannot silently lose its name.
- **Reason:** a traversal group does not reliably announce a container's label on entry, and it does nothing at all for a user who lands on a row directly — from a heading jump, from a rotation, from anywhere but a linear swipe down the whole screen. The two skip-mode groups draw the same three options ("Off / Show button / Auto"), so without the group name those six rows are indistinguishable. Folding says it once per row; leaving the caption spoken as well would say it once more, immediately before saying it three times. This is the same trade `JellyfinTextField` already makes with its own field caption (wave 2).
- **No test was weakened.** `choiceRowDescription` is extracted as a pure function with four new pins on its wording and ordering.

## 2026-08-05 — A11y: the home hero is measured in text, not only in dp
- **Scope:** `feature/home/src/main/kotlin/dev/jellyboost/feature/home/HomeHero.kt` (font-scale-aware `compactHeroShowsSecondary`, new `wideHeroShowsSecondary` / `compactHeroTitleMaxLines` / `wideHeroTitleMaxLines` / `textGrowth`), `HomeScreen.kt` (`heroHeight` takes the font scale and relaxes its viewport ceiling), `HomeSizingTest` (+9); accessibility audit remediation wave 4 (docs/audits/accessibility-audit-2026-08-05.md, A11Y-16)
- **Plan said:** the 2026-refresh mock spec (4a) fixes the banner at 460dp portrait / 400dp landscape, and DECISIONS.md 2026-08-01 ("Home rows answer in the same card shape offline as online, and the wide hero's copy is height-bounded") records the wide lockup as height-bounded inside a *fixed-height* banner, with the overview as the only elastic child and `clipToBounds` as the backstop. Both are stated in dp, and `heroHeight`'s three-fifths ceiling is described as the guard that keeps the rows below the banner visible. docs/PLAN.md says nothing about the hero's geometry.
- **Done instead:** every one of those thresholds is now a function of `LocalDensity.current.fontScale` as well as of dp. Each lockup is modelled as the dp that never move (paddings, gaps) plus the part that is *text* — type, and the pill buttons whose height has been a floor rather than a cap since earlier in this same audit wave — and only the **growth** over font scale 1.0 is applied, so the mocks' geometry is unchanged to the pixel at the default scale. Three behaviours follow: the banner grows by what its lockup's text grew by; the ceiling on that growth rises from 0.6 to 0.75 of the viewport by 2.0×; and the wide shape learns the shedding the compact shape already had (eyebrow and metadata line first, the title's second line last), so the *actions* stay inside the banner instead of being cut off by `clipToBounds`.
- **Reason:** WCAG 1.4.4 / audit A11Y-16 — the banner is a fixed-height box and the copy inside it is `sp`, and the two were being compared as though only one of them existed. At 1.5–2.0× the compact lockup kept an eyebrow and a metadata line it no longer had room for, and the wide lockup drew its resume button straight through the clip boundary: a control you can neither see nor reach. The 2026-08-01 entry's intent was that the copy — the buttons included — is laid out in a band that ends before the rows below rise into the banner; this keeps that invariant (a new test re-checks it at four font scales) and extends it to the axis that entry did not consider. Relaxing the viewport ceiling is part of the same trade: at 2.0× the rows under the banner are twice as tall too, so holding the hero to three fifths buys a glimpse of one row at the price of a clipped play button.
- **One default-scale change, deliberately:** a 560dp-tall wide window — the shortest `isWideHome` accepts — produces a 336dp banner whose 200dp copy band is ~10dp short of the full lockup, i.e. it was already clipping the bottom of the resume button. It now sheds its two secondary lines there instead. `HomeSizingTest` pins that case with the arithmetic.
- **No test was weakened.** Every existing `HomeSizingTest` case calls the new parameters' font-scale-1.0 defaults and is unchanged, and a new case asserts `heroHeight(fontScale = 1f)` equals the old value at each viewport the suite uses. The one existing wide case that listed 336dp among the heights keeping the full lockup was split in two — the heights the wide shape is actually drawn at (assertion unchanged) and the 336dp boundary above (a behaviour change, asserted in its new direction with the reasoning in the test).

## 2026-08-05 — A11y: lint becomes a gate, and it is the accessibility checks that make it one
- **Scope:** `build-logic/convention/src/main/kotlin/dev/jellyboost/buildlogic/KotlinAndroid.kt` (`abortOnError` false → true, new shared `lintConfig`), new `config/lint/lint.xml`, `.claude/skills/verify/SKILL.md` and `CLAUDE.md` (the gate command gains `:app:lintDebug`), `player/ui/PlayerControls.kt` (`TagPill` reads the locale observably); accessibility audit remediation wave 5 (docs/audits/accessibility-audit-2026-08-05.md, CR-7 / A11Y-LINT-01)
- **Plan said:** the quality gate is fixed in two places and lint is in neither — `CLAUDE.md`, "Build environment": "Quality: `./gradlew ktlintCheck detekt testDebugUnitTest`", and `.claude/skills/verify/SKILL.md`, which runs those three plus `assembleDebug` and is what the pre-commit hook checks freshness against. `KotlinAndroid.kt` said the same thing in code: `abortOnError = false`, i.e. lint may report anything it likes and the build carries on. The audit's own verdict on this was "there is no a11y test or lint coverage to hold any fix in place".
- **Done instead:** `:app:lintDebug` joins the four tasks in both places, and lint is switched to `abortOnError = true` so that its findings can fail a build at all. What may fail one is decided in a single new file, `config/lint/lint.xml`, wired in from the convention plugin as every module's `lintConfig`: the accessibility checks (`ContentDescription`, `ClickableViewAccessibility`, `KeyboardInaccessibleWidget`, `LabelFor`) are raised to `error`, and the four issue families that already had error severity and 292 findings between them (`MissingQuantity` ×200, `MissingTranslation` ×45, `ImpliedQuantity` ×40, `UnsafeOptInUsageError` ×7) are demoted to `warning`. `UnknownIssueId` is itself an error, so a typo in the list cannot silently switch a check back off. The gate is `:app:lintDebug` and not `lintDebug`: with `checkDependencies = true` the app's run analyses all sixteen libraries it depends on and reports their findings in one pass, where the whole-project task would run seventeen.
- **Reason:** user directive, and the audit finding behind it. Every fix in waves 1–4 is a semantics call or a token value that the next person to touch the file can delete without anything going red; the point of wave 5 is that something goes red. Lint was already running on every module and already being ignored, so the smallest honest change was to stop ignoring it.
- **Why demote rather than baseline:** a baseline was the obvious alternative and would have been stronger in one respect — a *new* `MissingTranslation` would fail. It was rejected because it freezes 292 findings into a generated XML blob that has to be regenerated whenever a string is added, and because it removes them from the report instead of leaving them in it. The demotion changes nothing about how those families are enforced today (they were unenforceable with `abortOnError = false`); every entry carries its count and its reason in the config file, where the next person to look at it will.
- **Nothing was weakened:** the demoted families were non-blocking before this change and are non-blocking after it. Everything else lint calls an error — around a hundred checks, none of them currently firing — went from ignored to fatal.
- **One pre-existing error was fixed, not demoted:** `NonObservableLocale` in `PlayerControls.TagPill`, which read `Locale.getDefault()` inside a composable so the tag's uppercasing would not follow an app-language change. It is now `LocalConfiguration.current.locales[0]`. It could not have been demoted in any case: the id ships with the Compose lint checks, so the modules with no Compose on their classpath would have reported it as an unknown id, which this config makes fatal.
- **What lint cannot hold, and who does:** all four checks the audit named are View/XML-shaped, and this app has no XML layouts — they will normally find nothing, which is what a tripwire looks like. `TouchTargetSizeCheck` is not an Android Lint issue at all (lint rejects the id; it belongs to the Accessibility Test Framework), and none of them can see a Compose semantics tree. The merged card node, the live regions, the traversal groups and the touch target sizes are held by the instrumented suite added in the same wave, which runs ATF against the real semantics tree on a device.

## 2026-08-05 — A11y: a chip that opens a sheet is a button, and "All" is not one
- **Scope:** `core/ui/src/main/kotlin/dev/jellyboost/core/ui/component/PillChip.kt` (new `ActionPillChip`), `feature/library/src/main/kotlin/dev/jellyboost/feature/library/LibraryGridScreen.kt` (the "Filters" chip); accessibility audit remediation wave 5 (A11Y-06 follow-up)
- **Plan said:** DECISIONS.md 2026-08-05 ("an inert chip is its own component, not a disabled one") settled the chip family at **two** components — `PillChip`, which is `selectable` because "on/off is the *whole* point of a filter", and `InfoPillChip`, which is a word with a capsule round it — and closed by arguing that "two components with two truthful semantics is the smallest fix that cannot drift back". Wave 5's brief asked for a third, an action variant, and for the library filter row's **"All" and "Filters"** chips to use it because both "announce as permanently-unselected selectable items".
- **Done instead:** the third component exists — `ActionPillChip`, `Role.Button`, no `selected` state — and **only "Filters" uses it**. "All" stays a `PillChip`.
- **Reason (for the third component):** "Filters" opens a sheet. It was drawn with a hardcoded `selected = false`, so every visit to a library announced it as "not selected", which is an invitation to keep pressing something that will never change. That is the same bug the earlier entry fixed for genres from the other direction: the component had a path for "tappable and stateful" and no path for "tappable and stateless", so the stateless case borrowed the stateful one's lie.
- **Reason (for leaving "All" alone):** the brief's premise does not hold for it. "All" is drawn `selected = state.filters.isEmpty` — solid white while no filter is applied, glass once one is — so it is neither permanently unselected nor silent about its state. What it *is* is a radio button: pressing it while it is on does nothing, exactly as the facet chips beside it form the rest of the group. Removing its `selected` semantics would delete a true statement (and desynchronise the capsule a sighted user sees from what a screen-reader user hears) in order to fix a problem it does not have.
- **No test was weakened.** No test pinned either chip's semantics; both are now pinned in `core/ui/src/androidTest`.

## 2026-08-05 — A11y: the instrumented suite lives with the components, not with the app
- **Scope:** new `androidTest` source sets in `:core:ui`, `:app`, `:feature:detail` and `:player` (the first four in the project), `gradle/libs.versions.toml` (Compose ui-test, ui-test-manifest, espresso-accessibility), `build-logic/convention` (`testInstrumentationRunner` for every module; the Compose test bundle wherever the Compose convention applies), `app/build.gradle.kts`, `app/.../AppScaffold.kt` (three traversal modifiers extracted and made `internal`), `.claude/skills/milestone/SKILL.md`; accessibility audit remediation wave 5 (CR-7)
- **Plan said:** the audit's fix sketch for CR-7 is "`AccessibilityChecks.enable()` smoke test per destination" in an app-level `androidTest`, and wave 5's brief repeats it: "a smoke test per top-level destination".
- **Done instead:** one app-level smoke test that launches `MainActivity` and runs ATF over whatever screen the device's session lands on, and everything else as **component** tests in the module that owns the component. `connectedDebugAndroidTest` is added to `/milestone`'s DoD walk rather than to `/verify`.
- **Reason:** a per-destination smoke test would have to drive the app to each destination, and every destination past the auth flow needs a signed-in session against a reachable Jellyfin server. That makes the suite a test of the tablet's state and the dev server's uptime, failing for reasons that have nothing to do with accessibility — and it is also the *slowest* possible way to check a `contentDescription`. Composing the component directly costs one activity launch and no network, which is what keeps the whole suite inside the three minutes the brief allows. One real screen is still swept end-to-end by ATF, which is where the findings a component in isolation cannot have (a squeezed touch target, two nodes speaking the same words) would show up.
- **Why the app scaffold is not composed:** `AppScaffold` resolves two `hiltViewModel()`s and a `NavHost`. Its three traversal groups are instead extracted as `internal` modifier factories — `topChromeTraversal`, `pageTraversal`, `bottomChromeTraversal` — and the test composes the same page-then-chrome arrangement wearing the same modifiers. Two of the three were previously inline `semantics { }` blocks; naming all three is also the shape the file's own KDoc already described.
- **Why not in `/verify`:** the gate runs on every commit and must not require a connected device, or the pre-commit hook becomes unsatisfiable on any machine without the tablet. `:app:lintDebug` is the part of wave 5 that runs every time; the instrumented suite is the part that runs at a milestone.
- **No test was weakened.** Everything here is new coverage.

## 2026-08-05 — MissingTranslation is a build error again, and the SyncPlay queue trio is retired
- **Scope:** 552 `values-*/strings.xml` files across `:core:ui`, `:player`, `:feature:auth`, `:feature:detail`, `:feature:downloads`, `:feature:home`, `:feature:search`, `:feature:settings`; `player/src/main/res/values/strings.xml` (three keys and their comment deleted); `config/lint/lint.xml`
- **Plan said:** `docs/PLAN.md` says nothing about i18n — DECISIONS 2026-07-31 ("Full app localization (not in plan)") is the standing decision, and it sets the standard: every user-facing string exists in all 69 locale folders. DECISIONS 2026-08-05 ("lint becomes a gate") then demoted `MissingTranslation` to `warning` alongside `MissingQuantity`/`ImpliedQuantity`/`UnsafeOptInUsageError`, recording the 45 English-only strings the accessibility waves had just added as tracked debt rather than as a blocker.
- **Done instead:** that debt is paid rather than tracked. The 45 keys are translated into all 69 locales (3105 new `<string>`/`<plurals>` entries), and `MissingTranslation` moves out of the demoted set back to `severity="error"` — `:app:lintDebug` now fails on the next untranslated string instead of listing it. The other three families are untouched and stay `warning`: they are pre-existing and none of them regressed here (`MissingQuantity` 200, `ImpliedQuantity` 40, `UnusedQuantity` 20 — identical before and after), because every new `<plurals>` carries exactly the quantity set lint requires for its locale, including the `many` that the Spanish/Catalan/French/Italian/Portuguese families need and that the *existing* plurals in those locales are missing.
- **Reason:** the demotion's own rationale was that these findings had been unenforceable while `abortOnError = false` and that fixing them was "a different project's worth of work". For this one family it was one pass's worth, and it is the family with an accessibility argument behind it: most of what the waves added is spoken and never drawn (`state_loading`, `player_position_of_duration`, `downloads_queue_row_description`, `media_card_type_*`, `player_spoken_*`), so an untranslated one is a screen reader speaking English into a French device with nothing on screen to correct it. A warning would not have stopped the next one.
- **Retired keys:** `player_syncplay_queue_move_up`, `player_syncplay_queue_move_down` and `player_syncplay_queue_remove` are deleted from the base file and from all 69 locales (207 translated entries). Wave 3 replaced them with the item-named `_item` forms but kept them because deleting the base strings would have orphaned those translations; the base file's own comment asked for exactly this follow-up ("A later localization pass should translate the `_item` forms and then retire these together with their translations"). Each `_item` translation reuses its retired sibling's verb, so no locale's queue actions changed wording — they only gained the item's title.
- **Translation policy, unchanged:** machine-generated (Claude), authored per locale rather than copied — terminology and register follow what each locale already uses (German and Luxembourgish `du`, French `vous`, European Portuguese formal against `pt-rBR`, `es-rAR` voseo), checked against the existing keys for the same term before writing. Still flagged for native-speaker or Weblate review, exactly as the 2026-07-31 entry says.
- **Not translated:** `auth_logo_description` stays `translatable="false"` — it is the product name, and it is the only such key. None was added: `downloads_queue_row_description` (`%1$s, %2$d%%, %3$s`) reads as format-only but its separators are locale-specific (Arabic/Persian/Urdu `،`, CJK `，`, Thai spaces), so it is translated like any other string.
- **No test was weakened.** No test pinned any of these strings.

## 2026-08-06 — hygiene wave: one cancellation helper, four rethrows, a memo that remembers refusals, host-only address logs, an injected main thread
- **Scope:** new `core/common/.../Cancellation.kt` (+ `CancellationTest`), `data/downloads/.../engine/SubtitleSidecarTopUp.kt`, `data/downloads/.../impl/DownloadRepositoryImpl.kt` (+ 5 tests), `feature/auth/.../LoginViewModel.kt`, `player/.../syncplay/ui/SyncPlayQueueViewModel.kt` (+ 2 tests), new `core/network/.../HostForLog.kt` (+ `HostForLogTest`), `core/network/.../ServerDiscoveryRepository.kt`, `core/network/.../connectivity/ServerReachabilityProbe.kt`, new `core/network/.../di/MainDispatcher.kt` + its `NetworkDispatchersModule` provider, `data/downloads/.../engine/AudioSidecarExtractor.kt`. Audit findings HYG-5, HYG-6, HYG-9, HYG-10, HYG-11 and the groundwork half of HYG-4 (docs/notes/audit-2026-08-06-quality.md).
- **Plan said:** `docs/PLAN.md` is silent on all six — this is hygiene inside existing seams, not architecture. The standing decisions these follow are DECISIONS 2026-07-30 ("hygiene Lows batch", SEC-05/06 log hygiene; "structural batch", the `CancellationException` rethrow + `SQLiteException` narrowing precedent) and the 2026-08-01 history scrub.
- **Done instead / decisions worth recording:**
  1. **`runCatchingUnlessCancelled` returns `Result<T>`, not `T?`, and catches `Throwable`, not `Exception`.** The bespoke copy in `SubtitleSidecarTopUp` logged and folded to `null`; the shared one is a drop-in `runCatching` so that HYG-4's fourteen `runCatching` sites in `:player/syncplay` become a one-token replacement when that wave lands. `SubtitleSidecarTopUp` keeps its own log line as a two-line private `topUpOrNull` over the shared helper, so its "never throws" promise reads the same at the three call sites. The widening from `Exception` to `Throwable` is deliberate (it is what `runCatching` does, and a fire-and-forget repair pass has no business letting an `Error` escape onto the application scope) and is the only behaviour change in that class.
  2. **HYG-5's four catches got the cancellation rethrow but were *not* narrowed to `SQLiteException`** — the one place this wave departs from the audit's own fix sketch and from the `DownloadEnqueuer` precedent it points at. None of the four blocks is pure Room: `setStorageLocation` and `deleteAll` unlink files through `DownloadDeleter` and stop the worker through `DownloadScheduler`, and `mutate`/`mutateAll` take a caller-supplied block that every caller uses to drive WorkManager as well as the DAO. Narrowing would turn an ejected card or an unreachable WorkManager into a crash on a path whose whole contract is to answer `AppResult.Failure` instead. Each catch now carries that reasoning inline, so the next reader does not re-open the question.
  3. **HYG-9's retry rule: refusals are forgotten when the queue's *membership* changes.** `hydrate` now records attempted-and-failed ids as well as fetched ones, keyed by the set of item ids they were collected for. A reorder, a play or a pause re-sends the whole `PlayQueueUpdate` and re-fetches nothing (the finding); queueing or unqueueing anything drops the refusals and gives every unknown id one more attempt, because whatever made an item invisible may have been fixed and the sheet can outlive that. "Never retry" was the simpler rule and was rejected for that reason; "retry on a timer" was rejected as a scheduler nobody asked for.
  4. **HYG-10 swept every address-bearing line in the two named files, not only the four the audit cited.** `ServerDiscoveryRepository` also logged the winning address and the full candidate list at INFO, and demoting two lines out of five would have left the pasted logcat exactly as informative as before. One line stays a `Timber.w` — "server answered without a usable id" is a real server-side fault a maintainer must see — but its address is reduced to a host like the rest. The reduction itself is a new internal `hostForLog` in `:core:network`: scheme and port dropped, IPv6 literals handled, `<none>` rather than a throw for anything it cannot read, unit-tested against the shapes the setup field actually accepts. `AuthRepository.kt:85` logs `server.address` at INFO on the same class of line and was left alone — it is outside the two files the finding names, and is recorded here as the next one to sweep.
  5. **HYG-11 leaves `:player`'s `@MainDispatcher` in place and adds a second one in `:core:network`.** `:data:downloads` cannot see `:player`, so the qualifier had to exist somewhere both can reach; it went beside `@IoDispatcher`/`@DefaultDispatcher` rather than into `:core:common`, which deliberately has no DI dependency (2026-07-30 structural batch, divergence 6) — moving all three is the separately-logged ARCH-1. Collapsing the two into one is a pure import swap in five files, but one of them is `SyncPlayController`, which a structural wave owns and which this wave was explicitly not to touch; the two qualifiers are same-named and same-valued so that swap stays mechanical, and both KDocs point at each other and say so. Hilt is unaffected: two distinct annotations are two distinct keys.
- **Reason:** the audit's own framing — every one of these is a hazard the project has already identified and fixed elsewhere, left standing in one more place. The cancellation rethrow in particular has now been the subject of three DECISIONS entries and is finally one function.
- **Not done, and why:** the JVM unit test for `AudioSidecarExtractor`'s dispatcher hop. The injection is the fix HYG-11 asked for and is what makes such a test *possible*, but it is not sufficient on its own: the body of the hop immediately calls `Transformer.Builder(context)`, which reaches `Looper.getMainLooper()` and the Media3 codec factory. This project sets no `testOptions.unitTests.isReturnDefaultValues` and has no Robolectric anywhere, so those calls throw `Stub!` from `android.jar` before any assertion could run. Adding Robolectric to reach one seam is a project-wide dependency decision, not a hygiene fix, and was left for whoever wants the transmux path covered end to end.
- **No test was weakened.** Everything here is new coverage (10 new tests) plus one existing test helper — `SyncPlayQueueViewModelTest.queue()` — which gained a defaulted `entries` parameter; every existing call site and assertion is unchanged.

## 2026-08-07 — SyncPlay structural wave: session state boxed, cancellation swept, rejoin and safety nets extracted (audit H5/H6/CPX-4/CPX-6/CPX-15/HYG-4)
- **Scope:** `player/.../syncplay/SyncPlayController.kt`, new `SyncPlayRejoinPolicy.kt`, new `SyncPlayRecoveryNets.kt`, new `ReconcileAction.kt` (+ tests), `SyncPlayState.kt` (KDoc), `core/network/.../di/MainDispatcher.kt` (KDoc), deleted `player/.../di/MainDispatcher.kt` + its `PlayerModule` provider, `SyncPlayCommandScheduler.kt`/`SyncPlayDriftMonitor.kt`/`cast/CastSession{Monitor,Coordinator}.kt` (import swap), test suite split into `SyncPlayControllerTestBase` + `SyncPlayControllerTest`/`SyncPlayRejoinPolicyTest`/`SyncPlayRecoveryNetsTest`. Audit findings H5 (CPX-1/ARCH-5), H6 (CPX-2), CPX-4, CPX-6, CPX-15, HYG-4 (docs/notes/audit-2026-08-06-quality.md).
- **Plan said:** `docs/PLAN.md` is silent on the controller's internal shape; the standing decision this supersedes is the M11 Phase 2 `LargeClass` suppression rationale ("splitting would mean publishing state to a collaborator, a larger surface than the class it saves") and the 2026-08-06 hygiene wave's deliberate deferral of the SyncPlay `runCatching` sweep and the `@MainDispatcher` collapse to "the structural wave that owns the controller" — this is that wave.
- **Done instead / decisions worth recording:**
  1. **`GroupSessionState` boxes the 13 session-scoped fields (H6).** Ending a session is now one assignment; the teardown-vs-standDown delta is the named factory `carriedAcrossStandDown` (keeps `ignoreWaitSent`; `troubledAt` moved to the rejoin policy, which teardown clears via `onTeardown()` and a stand-down leaves alone — same observable behaviour as before). Both endings now `.cancel()` every armed timer explicitly (`cancelJobs()` + `SyncPlayRecoveryNets.reset()`) instead of relying on `closeSession()`'s scope cancellation: `launchInSession` falls back to the singleton scope when no session is open, and a handle-nil-only reset would strand such a job.
  2. **The extractions publish behaviour through narrow driver interfaces, not state.** The old suppression rationale was right that the *shared* session state must not be published — so `SyncPlayRejoinPolicy` owns only its disjoint fields (`rejoinTarget`, `rejoinJob`, `lostMembership`, `troubledAt`) and drives membership transitions through a `SessionDriver` the controller implements under its own `sessionMutex` (`standDownForRejoin`/`standUpFromIdle`/`attemptJoin`/`tearDown` — the same `performJoin`/`standDown` entry points every other path uses). `SyncPlayRecoveryNets` owns the two net timers + `groupPlayingAnchor` and reads state/host/session-scope through a `Driver`. Both are plain classes the controller constructs (not Hilt bindings): each needs the controller as its driver, so DI would only add a cycle. Both run on the same confined `@SyncPlayScope`; the single-threaded dispatcher remains the synchronization (2026-08-03 SP-07 confinement decision, unchanged).
  3. **The `LargeClass`/`TooManyFunctions` suppression on the controller stays.** After the extraction the class still measures ~850 SLOC and 80+ functions (the protocol handlers and the intents are the bulk); the suppression's in-code rationale was updated to say what is now out and why the rest stays. This entry supersedes the 2026-08-03-referenced Phase 2 rationale only in its *reason*: state that is genuinely disjoint has now been split out, and what remains shares the session box, the lock and the handshake bookkeeping.
  4. **Tests were split, not rewritten.** All 81 controller-suite scenarios survive verbatim (48 controller / 21 rejoin / 12 nets) atop a shared `SyncPlayControllerTestBase`; the new suites exercise the extracted collaborators through the real controller wiring, pinning protocol behaviour rather than the seams' shapes. Only constant references moved (`SyncPlayRejoinPolicy.REJOIN_*`, `SyncPlayRecoveryNets.*_TIMEOUT_MS`).
  5. **CPX-4 takes the scheduler's proven identity-guard pattern, not the sealed-`RecoveryState` rewrite.** The audit offered both; the supervising-coroutine redesign would rebuild a device-verified handshake (B1–B3 history) to fix a race the identity guard (`SyncPlayCommandScheduler.kt`, SP-01) already solves in-family. The nets' and the controller's timer bodies stop self-nulling their handles at wake-up — the handle stays owned until the action completes (so a cancel during the armed window reaches the running body at its suspension points) and is cleared with an identity guard, with a regression test per net.
  6. **HYG-4 / dispatcher collapse landed here as planned** (14 `runCatchingUnlessCancelled` sites; `:player`'s `@MainDispatcher` deleted, five imports re-pointed at `:core:network`'s). One behavioural consequence, intended: backing out of a join/rejoin mid-call now unwinds as a cancellation instead of surfacing "Could not join a SyncPlay group" or burning a rejoin attempt.
  7. **CPX-15**: `reconcile`'s decision becomes a pure `decideReconcile(queue, loadedSlot, hostAttached, snapshot) : ReconcileAction` (None/RequestLaunch/Adopt/Load) in `ReconcileAction.kt`, unit-tested across the four outcomes and the adoption-only-before-first-load rule; the controller applies the action, and `loadedPlaylistItemId` has one write site per outcome.
  8. **CPX-6 was resolved with documentation, not a receiver type.** After 1–7 the per-call-site context choices had shrunk with the class; a `SyncPlaySessionScope` receiver only `enterGroup` can mint would re-thread most private signatures for an invariant the confined dispatcher already enforces mechanically. The confinement contract is stated once, at the top of the class, instead.
- **Reason:** the audit's High-severity findings against the module with the worst device-bug history (B1–B3, SP races); every step keeps the full suite green and unweakened, verified per-commit.

<!-- END -->

## 2026-08-07 — complexity wave: one field API, one card, one fetch-file rule
- **Scope:** new `core/ui/.../component/FieldSemantics.kt` (+ `FieldSemanticsTest`, 9 tests), `core/ui/.../component/JellyfinTextField.kt`, `feature/auth/.../LoginScreen.kt` + `ServerSetupScreen.kt` (3 field call sites), `core/ui/.../component/MediaCardArtwork.kt` (new `CardShape`, `MediaCard`, `CardOverlayFacts`), `PosterCard.kt`, `ThumbCard.kt`, `data/downloads/.../engine/DownloadQueue.kt` (new `withFetchFile`, `ProgressPublisher`), `core/ui/src/androidTest/.../ChipAndFieldA11yTest.kt` + `MediaCardA11yTest.kt` (+1), new `data/downloads/src/test/.../DownloadQueueFetchFileTest.kt` (3 tests). Audit findings CPX-8, CPX-11/DUP-9 and CPX-12 (docs/notes/audit-2026-08-06-quality.md, tier 3).
- **Plan said:** `docs/PLAN.md` is silent on all three — this is the shape of code inside existing seams. What each one *did* contradict is a decision recorded in the code itself, which is why they are here:
  1. `JellyfinTextField`'s own KDoc: "The parameter list deliberately mirrors the `OutlinedTextField` call sites in `:feature:auth` so that swapping one for the other is a rename — the label and placeholder stay `@Composable` lambdas for the same reason."
  2. The audit's fix sketch for CPX-11 gives param-count targets for the two *internal* levels only (`MediaCardArtwork` 12→~9, `CardOverlays` 8→~5).
  3. `DownloadQueue.downloadOne`'s three catch arms, each of which stated the audio-sidecar clean-up rule in its own words.
- **Done instead / decisions worth recording:**
  1. **The field's mirror-`OutlinedTextField` parameter list is abandoned, and `enabled` is deleted rather than kept.** Nineteen parameters become twelve, and the four correlated pairs become `FieldLabel(text, caption)`, `FieldState.Editable|InFlight|Error(message)` and `FieldContent.Plain(autofill)|Password(revealed)`. The KDoc's rename-compatibility argument was already false — the accessibility waves had added `labelText`, `errorMessage`, `password` and `autofillContentType`, none of which `OutlinedTextField` has, and every one of which is a *guarantee* resting on a caller remembering to pass it alongside its partner. `enabled` is gone entirely: its only in-app use would have been the in-flight case that audit F17 says is wrong, so `FieldState` makes that state unrepresentable instead of documenting it as a warning. The disabled visual (`DISABLED_CONTENT_ALPHA`) goes with it; no call site used it.
  2. **`FieldState` is an either-or, and error wins over in-flight.** The old `readOnly` and `isError` were independent booleans, so `readOnly && isError` was expressible; the sealed type is not. Both auth ViewModels make the two mutually exclusive already (`LoginViewModel` clears `error` when it starts an exchange and clears `isSigningIn` when it records one; `ServerSetupViewModel` does the same for `isConnecting`), and both screens now derive the state through one `when` that puts `Error` first. If they ever *did* overlap, the field would be editable-with-an-error rather than read-only-with-an-error — the safer of the two, since a rejected value is one the user must be able to correct.
  3. **Two `JellyfinTextField` call sites are not migrated, and a deprecated overload keeps them compiling.** `:feature:search`'s query box and `:player`'s SyncPlay create-group dialog belong to files this wave was explicitly not to touch. Both pass only `labelText`, so the overload takes exactly that — with no default, which is what makes every call resolve unambiguously to one of the two functions — and forwards `FieldLabel(text = labelText)`, i.e. identical semantics. The compiler now names the fix at both sites on every build. The overload is deleted with the last of them.
  4. **CPX-11 changes no public card signature.** `PosterCard`/`ThumbCard` keep their ten parameters and their KDoc and become two-line delegations to one internal `MediaCard(shape, …)`; `CardOverlayFacts` is threaded through `MediaCard`→`MediaCardArtwork`→`CardOverlays`, which is exactly the 12→9 and 8→5 the audit asked for. Making it public would have meant migrating card call sites in `HomeHero.kt`, `ItemDetailScreen.kt` and `EpisodeRow.kt` — files owned by sibling waves — to buy three fewer parameters on a documented, widely-called API. `CardShape.Poster`/`Thumb` carry the three values that actually differ (aspect ratio, placeholder glyph, image fallback chain); the fourth, the default width, stays a default on each public signature because it is the one a caller most often overrides.
  5. **The two cards' drifted click-and-semantics blocks are reconciled onto `ThumbCard`'s three-arm form.** `PosterCard` wrote `.then(semantics).then(clickable-or-combined)` and `ThumbCard` wrote a three-arm `when` including a `clearAndSetSemantics {}` for its nullable `onClick`. The merged form is the three-arm `when`; the modifier chain it produces is what each card produced before (`a.then(b).then(c)` and `a.then(b.c)` are the same chain), and `PosterCard`'s non-nullable `onClick` simply never reaches the first arm. A new instrumented test asserts the two cards announce an identical item identically, which is the property the merge exists to guarantee.
  6. **`withFetchFile` is a `finally`, so it covers two exits the three catch arms did not.** The rule — a sidecar's fetch cannot be resumed, so its part file is worthless — was stated in the cancellation arm, the failure arm, and `strip()`'s success path. As one `try/finally` it now also deletes the part file when the transfer ends with a `Throwable` that is not an `Exception` (an `OutOfMemoryError` used to leave hundreds of megabytes of junk video behind) and when a strip throws after the fetch succeeded. Both are widenings in the direction the rule already pointed. The only other observable change is ordering: the failure arm now writes `setFileStatus(ERROR)` before deleting, where it used to delete first. No test asserts either ordering, and nothing that reads the row can observe the file.
  7. **`ProgressPublisher` is one per *file*, not per item.** It holds the throttle, the chunk sink, the projector, the item's `ItemProgress` and the listener, which collapses `downloadEssential`/`downloadOne` from six and five parameters to two and one. Per-file because the throttle and the sink are a file's own — a throttle carried across files would let one file's cadence decide the next one's first sample — while `ItemProgress` stays the item's, since making a card's percentage the item's rather than the current file's is the whole reason it exists. The 403 download-policy retry mints a fresh publisher (`forFile`) so its throttle starts where a first attempt's does, exactly as the old code's per-call `ProgressThrottle()` did. `publish` moved into the publisher, which is also what keeps `DownloadQueue` under the twenty-function detekt ceiling that `requireStableRoot` was exiled to the top level for.
- **Reason:** the audit's framing for all three — a guarantee that rests on a caller remembering something is not a guarantee, and a rule stated three times is three places it can drift out of. CPX-8 in particular is the accessibility waves' own work coming back round: every semantic those waves added to this field arrived as a parameter that could be forgotten.
- **No test was weakened.** The three instrumented field tests were rewritten onto the new API and assert exactly what they asserted before — the caption is silent and the node carries the name; a read-only field keeps its node and refuses the keystroke; a field in error announces *what* is wrong and still says its name. `FieldState.InFlight` and `FieldState.Error(FAILURE)` are the same two states spelled in the new types. Everything else is new coverage: 9 JVM tests for the field's semantics mapping, 3 for the fetch file's lifetime (failure, cancellation, and an ordinary file's target surviving its own success), and 1 instrumented test pinning poster/thumb equivalence.
## 2026-08-06 — duplication wave: one badge subscription, one snackbar, one batch dispatch, one episode spelling, one a11y join

- **Scope:** new `data/downloads/.../DownloadBadges.kt` (+ `DownloadBadgesTest`), new `core/ui/.../component/JellyboostSnackbarHost.kt` (+ `JellyboostSnackbarHostTest`), new `core/ui/.../text/MediaItemText.kt`, `core/common/.../selection/ItemSelection.kt` (+ `RunSelectionBatchTest`), `core/ui/.../component/MediaCardFacts.kt` (+ tests), `PosterCard.kt`, `ThumbCard.kt`, `app/.../AppScaffold.kt` (+ `AnimatedChromePaddingTest`), `core/ui/androidTest/.../MediaCardA11yTest.kt`, the four badge ViewModels (home, search, detail, library) and their UI-state files, `ItemDetailScreen.kt`, `DownloadsScreen.kt`, `LibraryGridScreen.kt`, `ItemDetailHeader.kt` (+ `MetaRowDescriptionTest`), `HomeScreen.kt`, `HomeHero.kt`, and 140 `values-*/strings.xml` files. Audit findings DUP-2, DUP-3 + HYG-8, DUP-4, DUP-7, DUP-8 (docs/notes/audit-2026-08-06-quality.md).
- **Plan said:** `docs/PLAN.md` is silent on all five — these are duplicate implementations of behaviour the plan already asked for once, not new architecture. The standing decisions they build on are DECISIONS 2026-07-29 (the series/season download carve-out), 2026-07-31 ("Full app localization"), 2026-08-01 (the refresh chrome and `LocalAppChromePadding`) and 2026-08-05 (the accessibility waves' merged card node).
- **Done instead / decisions worth recording:**
  1. **DUP-2 — the badge subscription's home is `:data:downloads`, and its error guard is a flow operator rather than a rule to remember.** `DownloadRepository.observeBadgeStates(screen)` carries the STAB-10 rationale once (a collapse degrades to "nothing is downloaded", never to stale marks) and takes a log label so the four warnings keep the wording they had. `withDownloadState`/`withDownloadStates` move there too, because they need `JellyfinItem` from `:core:common` and `DownloadState` alongside it, and `:data:downloads` is the one module all four features already depend on. The library grid keeps its `MutableStateFlow` + `combine` shape — it needs the map synchronously for the batch *Download* action, which is a second reader the other three do not have — and only its source changed.
  2. **DUP-3 — the snackbar's bottom inset is one `max`, not one policy per screen category.** The five hosts had four different answers (`navigationBarsPadding()`, `LocalAppChromePadding`'s bottom, a hardcoded padding, nothing). Rather than pick per category, `JellyboostSnackbarHost` takes the rule `:app` had already worked out and tested — `maxOf(chromePadding.bottom, navigationBarInset)`, read in the layout phase so the animating chrome does not invalidate the composition — and applies it everywhere. It is correct in every category by construction: a pushed destination's chrome padding is zero by contract, so the max is the gesture-bar inset the two pushed screens were applying by hand. **This fixes a real defect on the test tablet:** on a wide window the chrome is all at the top and its bottom padding is zero, so the downloads screen — which read only that value — put its snackbar under the gesture bar. `:app` now delegates to the shared host, so the rule has exactly one implementation; `SnackbarInset` moved to `:core:ui` as `SnackbarBottomInset` and gained a `minimumInset` parameter so the player's later migration is a one-argument change rather than a fork.
  3. **HYG-8 — the one-shot effect keys on the message, and that is a named function so it can be tested.** `rememberOneShotSnackbar` returns the host state and owns the effect. Keying on the resolved *string* wedged the field permanently when a second message arrived before the first was consumed and the two shared copy: the effect never restarted, so the second was neither shown nor consumed, and a non-null `userMessage` meant the screen could never show another snackbar. `oneShotSnackbarKey` exists as a named seam because this module has no Robolectric — `JellyboostSnackbarHostTest` replays `LaunchedEffect`'s restart contract over the production function *and* over the copy-keyed alternative, so the regression is characterized rather than merely fixed.
  4. **DUP-4 — the dispatch is hoisted to `:core:common` with the two writes inverted into lambdas.** `runSelectionBatch` sits next to `runBatch`; `DownloadState` already lives in `:core:common`, so the skip rule and the container carve-out (a series has no download row, so the map never mentions it, so the `?: NotDownloaded` default makes it always downloadable and the pipeline does the per-episode skipping) stay *inside* the shared function instead of being re-derived by each caller. Only `setPlayed` and `enqueue` cross the module boundary, as suspend lambdas. The detail screen's private top-level copy is deleted and its call site passes method references directly, so no new function is added to `ItemDetailViewModel` — the `TooManyFunctions` ceiling is untouched, and the split of that class stays a later wave's work.
  5. **DUP-7a — the movie-year fallback is unified on the richer behaviour, so movie detail pages gain a subtitle line.** `JellyfinItem.displaySubtitle` fell back to the production year and `ItemDetailHeader.subtitleLine` returned `null`, so the same film showed "2016" on a card and nothing under its detail title. Nothing asked for the difference — no comment, no test — so it is drift, and the year is the single most useful thing to say about a film after its name. This is the one deliberately user-visible layout change in the wave.
  6. **DUP-7b — TalkBack now speaks the spelling the screen draws.** `MediaCardFacts.mediaCardDescription` spoke `JellyfinItem.displaySubtitle`'s hardcoded "S1:E4" while the card drew, and the detail Play button drew, the resource-backed "S1 · E4". Both now come from `:core:ui`'s composable `subtitleLine()`/`episodeNumberLabel()`, and `detail_episode_label`/`_short` moved from `:feature:detail` to `:core:ui` as `media_episode_label`/`_short` — a **move of 70 already-translated files**, not new authoring (all 70 carried byte-identical values). Home's card badges and the hero's meta line move to the same forms, so the badge, the subtitle, the Play button and the spoken sentence are one spelling in one place.
  7. **`JellyfinItem.displaySubtitle` and `.episodeLabel` survive, deliberately.** The audit's direction is to keep the model free of user-facing derivations, and every *drawing* surface now goes through `:core:ui`. The two properties stay as the non-composable fallback for `:player`'s `MediaSession` metadata, which genuinely has no composition to read a locale from. Those three call sites are in files a sibling agent owns this wave and are recorded below as deferred.
  8. **DUP-8 — `describeParts` gains `metaRowDescription` a `distinct()` it did not have.** The three assemblers agreed on the comma-and-space separator and disagreed about everything else; the shared rule is blank-trim + `distinct()` + `", "`. The home hero gains the blank-trim it was missing, which is the audit-endorsed behaviour change: a certificate the server returned as `""` was announced as "Rated , 22 minutes left". The detail header's metadata row gains the deduplication, which is new but strictly an improvement and is now pinned by a test.
- **Reason:** every one of these is a rule the project decided once and then re-typed — four times for the badge subscription, five for the snackbar, twice for the batch dispatch, three for the a11y join. The audit's point is that the copies had already drifted in ways nobody chose: two spellings of an episode number on screen at the same time, a snackbar under the gesture bar on tablets, a subtitle line missing on movie detail pages, and a screen reader saying "Rated ,".
- **Tests moved, not weakened.** Three `SnackbarInset` cases left `app/.../AnimatedChromePaddingTest.kt` and reappear in `core/ui/.../JellyboostSnackbarHostTest.kt` with their assertions intact, following the class they test; the new file adds the wide-layout and `minimumInset` cases the old one had no reason to have. `MetaRowDescriptionTest`'s separator test asserted a module-private constant that no longer exists there and now asserts the same fact through `metaRowDescription`'s own output. Two fixtures were corrected *to* the fixed behaviour and are called out here because they are the only assertions whose expected values changed: `MediaCardA11yTest` expected the hardcoded `"S1:E4 · …"` and now reads the resource (so it stays correct in every locale), and `MediaCardFactsTest`'s badge-drop fixture used `"S1:E10 · …"` as an input string. 31 new tests; no test was deleted or relaxed.
- **Deferred, by constraint:** the player's own snackbar host (`player/.../ui/PlayerScreen.kt`, hardcoded bottom padding → `minimumBottomInset`) and the SyncPlay groups screen's (`player/.../syncplay/ui/SyncPlayGroupsScreen.kt`, currently **no** inset at all, so its snackbar sits under the gesture bar — the migration is also its fix), plus the three `displaySubtitle` readers in `PlayerViewModel.kt` and `SyncPlayQueueViewModel.kt`. Those files belong to sibling agents this wave. Both hosts are one-line swaps against the shared component.

<!-- END -->


## 2026-08-07 — the DI qualifiers and the SDK date helpers move to modules every caller can already see (audit ARCH-1, ARCH-7)
- **Scope:** `core/common/.../di/` (new: `DefaultDispatcher`, `IoDispatcher`, `MainDispatcher`, `ApplicationScope`, moved from `core/network/.../di/`), `core/common/build.gradle.kts`, `gradle/libs.versions.toml` (`javax.inject:javax.inject:1`), `core/network/.../di/NetworkModule.kt`, `core/network/.../SdkDateTime.kt` (moved from `data/.../SdkDateTime.kt`), `feature/downloads/build.gradle.kts`, and the 35 import sites across `:core:network`, `:data`, `:data:downloads`, `:player`, `:feature:settings`, `:feature:downloads`.
- **Plan said:** the module table gives `:core:common` "Pure Kotlin: domain models (`JellyfinItem`, `UserData`, `ItemQuery`, `FilterOptions`, `DownloadState`), Result/AppError, @Serializable nav routes" and `:core:network` "SDK wiring (`ApiClientProvider`), OkHttp, `ServerDiscoveryRepository`, `AuthRepository`, `SessionRepository`, `ConnectivityMonitor`, `ServerReachabilityProbe`, `ConnectionStateProvider`". Neither list mentions DI qualifiers or date conversions. **This entry reverses divergence 6 of the 2026-07-30 structural batch**, which skipped exactly this move on the grounds that "`core:common` deliberately has no DI dependency, so it is not a mechanical sweep — the accepted `feature/downloads → core.network` edge stands".
- **Done instead:**
  1. **`:core:common` takes one dependency — `javax.inject:javax.inject:1` — and owns the four qualifiers.** That artifact is the JSR-330 *annotations* and nothing else: no Dagger, no processor, no Android, no code generation. The thing divergence 6 was protecting `:core:common` from is a DI *framework*; four `@Qualifier` annotation classes are vocabulary, and vocabulary is what this module is for. The `@Provides` bindings stay in `:core:network`'s `NetworkDispatchersModule`, which is where Hilt is — so the move that was "not a mechanical sweep" became exactly a mechanical sweep: the annotations moved, the object graph did not.
  2. **`feature/downloads` drops `:core:network`.** Its build file said in so many words that the edge existed "for `@DefaultDispatcher` alone"; with the qualifier in `:core:common` (which the feature convention plugin already supplies) the edge is gone, and the comment now records why there is none. It was the only such case: `:feature:settings` — checked because the audit did not name it — also imports `SessionRepository` and `SessionState`, and `:app`, `:data`, `:data:downloads`, `:player` and `:feature:auth` all name real `:core:network` types. One false edge existed; one was removed.
  3. **`toSdkDateTime`/`toSdkInstant` move to `:core:network`, not `:core:common`.** `:player`'s SyncPlay DTO mapping was importing them out of `:data` by their `dev.jellyboost.data` package name. Both helpers are pure `java.time`, so `:core:common` would have compiled with no new dependency — but they exist *only* because jellyfin-sdk's `DateTimeSerializer` is zone-aware, and the M4 "two hours early" bug their KDoc records is an SDK-boundary bug. `:core:network` owns that boundary, and `:data` and `:player` both already depend on it, so the move costs no build edge at all. Putting an SDK rule into the deliberately SDK-innocent module would have been the wrong kind of cheap.
- **Reason:** both findings are the same defect — a type two modules need, parked in one of them, paying for itself with a dependency edge that misdescribes the code. `feature/downloads` did not depend on the network layer; it depended on one annotation. `:player` did not depend on `:data`'s date handling; it depended on the SDK's serializer contract. Each edge made the module graph read as though a feature module talked to the network and the player read the repository layer's internals — and the module graph is the plan's primary architectural claim.
- **Tests:** none changed. No test named a qualifier or a date helper by package.

## 2026-08-07 — the download engine and the two `:data` implementations stop being public (audit ARCH-3, ARCH-6)
- **Scope:** `data/downloads/.../engine/`, `plan/`, `work/`, `storage/`, `impl/` (35 declarations across 23 files), `data/downloads/.../DownloadedMetadataRefresher.kt` and `offline/DownloadedMediaProvider.kt` (constructors only), `data/.../userdata/UserDataRepositoryImpl.kt`, `data/.../mapper/SdkImageUrlFactory.kt`, `data/.../di/UserDataModule.kt`.
- **Plan said:** `docs/PLAN.md`'s module table gives `:data:downloads` "`DownloadRepository`, `DownloadQueue`, `DownloadWorker`, …" and `:data` the repository/mapper layer; it says nothing about visibility. The standing decision this completes is the 2026-07-30 structural batch, which took `Online`/`Offline`/`DelegatingJellyfinRepository` and `DataModule` internal and recorded as divergence 1 that "only 3 of the 5 `ItemEntityMapper`-exposing classes could go `internal`".
- **Done instead:**
  1. **Everything in `engine/`, `plan/`, `work/`, `storage/` and `impl/` is `internal`.** Re-verified before the sweep rather than trusted: the only `dev.jellyboost.data.downloads.*` names any other module imports are `DownloadRepository`, `DownloadedMetadataRefresher`, `observeBadgeStates`/`withDownloadState`/`withDownloadStates`, `model/*` and `offline/*`. Nothing outside the module has ever named `FileDownloader`, `MatroskaSeekIndexRepair`, `DownloadFilePlanner`, `DownloadNotifier`, `FileDownloadStorage` or the rest, and the module's own tests see them because a unit-test source set is a friend of its main source set.
  2. **The two cross-module classes keep public types and get `internal` constructors.** `DownloadedMetadataRefresher` (injected by `:app`) takes `SubtitleSidecarTopUp`; `DownloadedMediaProvider` (injected by `:player`) takes `MatroskaSeekIndexRepair`. Those were the only two exposure errors in the whole sweep — precisely the pair divergence 1 predicted. Rather than keep two engine classes public to satisfy a constructor nobody outside the module calls, the constructors themselves became `internal`: Dagger's generated factory lives in the same module and is unaffected, and the *class* stays public because that is the thing `:app` and `:player` inject. **The interface seam that divergence 1 called for is still the right end state and is still backlog** — this narrows the leak from two public engine classes to two internal constructors without pre-empting it.
  3. **ARCH-6 takes `UserDataModule` with it.** `UserDataRepositoryImpl` and `SdkImageUrlFactory` were the last two public implementations in `:data` (every sibling was internalised on 2026-07-30). Making the repository internal exposed `UserDataModule`, the Hilt `@Binds` interface naming it, so that went internal too — which matches `DataModule`, its already-internal twin.
- **Reason:** a public type is a promise that someone outside may hold it. None of these had a holder; the visibility was inertia, and it is what made the audit read `:data:downloads` as a 60-type module surface when the module's actual contract is one repository, five models and the offline-playback view. Kotlin `internal` is JVM-public, so the manifest-declared `DownloadActionReceiver`, the WorkManager worker and the Hilt qualifiers all resolve by name exactly as before — the same reasoning `DownloadWorker` was internalised under (2026-07-30, divergence 2).
- **Tests:** none changed, none weakened. Every `:data:downloads` and `:data` unit test compiles against the swept types unaltered, which is the property that makes `internal` the right tool here.

## 2026-08-07 — `:player` publishes 28 declarations instead of 129, and stops exporting Media3 (audit ARCH-2, ARCH-10)
- **Scope:** 53 files under `player/src/main` (101 declarations `internal`), member-level visibility in `PlayerViewModel`, `SyncPlayController`, `SyncPlayGroupsViewModel`, `PipController`, `CastAvailability`, `CastSessionCoordinator`; `internal constructor` on `PlayerViewModel`, `SyncPlayController`, `SyncPlayGroupsViewModel`, `SyncPlayPresenceCoordinator`; `player/src/test/.../SyncPlayTestDoubles.kt` (7 doubles); `player/build.gradle.kts`.
- **Plan said:** the module table gives `:player` "ExoPlayer/Media3 wiring, `PlaybackService`, `PlayerViewModel`, `PlayerScreen`, track/quality pickers, trickplay, SyncPlay, cast" and says nothing about visibility. `:app` is its only consumer, by the same table.
- **Done instead:**
  1. **The rule applied was: `internal` unless something outside the module can name it.** Three exceptions, all evidence-backed rather than judgement calls — (a) the ten types `:app` actually imports, re-derived by grepping `app/src` rather than taken from the audit (the audit said ten; the true count is eleven — it missed `PipState`, which `MainActivity.toParams()` extends); (b) declarations forced public by a public signature in `ui/PlayerScreen.kt` or `syncplay/ui/SyncPlayGroupsScreen.kt`, two files a sibling agent owned this wave and this one could not edit; (c) `CastPlaybackHost`, `CastPlaybackCoordinator` and `NoCastPlaybackCoordinator`, public by the deliberate decision of 2026-07-31.
  2. **Where a class had to stay public, its *members* did not.** `PlayerViewModel` is public only because `PlayerScreen(viewModel: PlayerViewModel, …)` is, and that file was frozen; `SyncPlayController` and `SyncPlayGroupsViewModel` likewise. All three took an `internal constructor` — Dagger's factory lives in the same module and never notices, and `CastSessionCoordinator` had already set the precedent — and every member `:app` does not call became `internal`. `SyncPlayController`'s public surface is now `launchRequests` and `consumeLaunchRequest`, which is the whole of what the NavHost collector uses; `PlayerViewModel`'s is the two `SyncPlayPlaybackHost` overrides and nothing else.
  3. **ARCH-10 follows from ARCH-2 rather than standing beside it.** `PlayerViewModel.videoPlayer: StateFlow<Player?>` was the only public declaration in the module naming a Media3 type; once it was `internal`, `api(media3-common)`/`api(media3-exoplayer)` were exporting a compile classpath nothing consumed, and both dropped to `implementation`. `:app` imports no `androidx.media3` type and declares none, so nothing had to move to compensate — unlike Coil in ARCH-9, where the `api` was load-bearing for two modules that had never declared it.
- **Reason:** 129 public top-level declarations for a module with one consumer that names eleven of them is not an API, it is the absence of a decision. The cost is not theoretical: it is why `api(media3-*)` looked justified, why the audit had to read the whole module to find the ten entry points, and why every refactor inside `:player` looked like a breaking change. The new surface is small enough to read in one screen and to check a diff against.
- **Tests:** none weakened, none deleted, no assertion changed. A unit-test source set is a friend of its main source set, so all 40-odd `:player` test classes compile against the swept types untouched; the seven fakes in `SyncPlayTestDoubles.kt` became `internal` because they implement now-internal interfaces, which is the same visibility fix, not a change of behaviour. `:player` and `:app` androidTest sources were compiled explicitly (`compileDebugAndroidTestKotlin`) rather than assumed — `:player`'s only cross-boundary reference is `dev.jellyboost.player.R`.
- **Left public, and why it is not the sweep falling short:** `SyncPlayGroupsContent` (a stateless preview-friendly composable in a frozen file), and `PlayerViewModel`/`SyncPlayGroupsViewModel` as *classes*. All three are public purely because the two screen files could not be edited this wave. When the screens' own agent lands, `SyncPlayGroupsContent` can go `internal` outright, and the two ViewModels can follow if their screens resolve them with `hiltViewModel()` instead of taking them as parameters. Similarly, the 2026-07-31 `CastPlaybackHost` decision rests on `PlayerViewModel` being public — the moment it is not, that cluster and the `PlaybackMediaSource`/`PlaybackSnapshot` vocabulary behind it can go internal too. Both are recorded here so the next reader knows the remaining surface is scaffolding, not intent.

## 2026-08-07 — the detekt gate stops being blind to the UI layer, and the SDK boundary becomes a build failure (audit H7 = CPX-3 + CPX-14, ARCH-4)
- **Scope:** `config/detekt/detekt.yml`; 12 composables decomposed and 6 given a targeted `@Suppress` across `:app`, `:core:ui`, `:feature:auth`, `:feature:detail`, `:feature:home`, `:feature:library`, `:player`; 11 DI constructors and 34 `ReturnCount` sites annotated or restructured; `player/.../syncplay/ui/SyncPlayLeaveDialog.kt` (new); `SyncPlayGroupsContent`, `PlayerViewModel`, `SyncPlayGroupsViewModel` `internal`; `app/.../JellyfinNavHost.kt`.
- **Plan said:** `docs/PLAN.md` names detekt as part of the quality gate and states the layering invariant "the Jellyfin SDK stops at `:data`; the UI layer only ever sees `dev.jellyboost` domain models". It does not fix thresholds, and it does not say how the invariant is enforced. **This entry also retroactively logs the four M0-bootstrap relaxations that were never logged** — the audit's actual complaint (H7): `TooManyFunctions` 11→20 in classes *and* interfaces, `LongParameterList ignoreAnnotated: [Composable, Inject]`, `LongMethod ignoreAnnotated: [Composable]`, and `ReturnCount` 2→6. All four were introduced without a DECISIONS entry, which is exactly what governance rule 2 forbids. Each is now either reverted or logged below with the measurement that justifies it.
- **Done instead:** every relaxation was measured before it was decided — the config was stripped to detekt defaults, `./gradlew detekt` run, and the findings counted per rule. **209 findings** fell out of a fully-strict config (207 in `src/main`).

  | rule | M0 setting | now | fallout measured | how it was handled |
  |---|---|---|---|---|
  | `ReturnCount` | `max: 6` | **`max: 3`** | 86 at the default 2 (53×3 returns, 21×4, 9×5, 3×6); **34 at 3** | 2 restructured into `when` expressions, 22 function-level `@Suppress`, 2 class-level (the two MKV byte-parsers, covering 9 findings), 1 in a test helper |
  | `LongMethod` | `ignoreAnnotated: [Composable]` | **exemption dropped** | 18 | **12 decomposed**, 6 targeted `@Suppress` |
  | `LongParameterList` | `ignoreAnnotated: [Composable, Inject]` | **`Inject` dropped, `Composable` kept** | 63 with both dropped; **11** with `Composable` kept | 11 targeted `@Suppress`, all DI constructors |
  | `TooManyFunctions` | 20/20, `ignoreAnnotatedFunctions: [Composable]` | **kept, plus `thresholdInFiles: 20`** | 25 classes/interfaces at the default 11; 15 files without the `Composable` ignore | kept and reasoned in the config, per the audit's own "either revert or log it" |

  1. **`ReturnCount` went to 3, not to detekt's default of 2.** 86 offenders at 2 is not a gate regaining sight, it is a gate nobody will keep. Every one sampled was a guard-clause chain — `?: return null` mappers, byte-parser bailouts, refusal paths each returning their own `AppError` — which is idiomatic Kotlin, not a smell. 3 is the tightest setting whose sweep is proportionate (34), and it is a real ratchet: the raise to 6 was hiding the entire 4–6 band, and every function in it now says in one line why it is shaped that way. The audit's claim that the raise "buys nothing" is confirmed from the other side — 0 of the 34 were defects.
  2. **`LongMethod`'s blanket Composable exemption is gone, and extraction beat suppression 12 to 6.** This was the finding's centre: six composables over 100 lines, invisible. Every one was checked for a seam before being suppressed. Twelve had one, including two that paid for themselves beyond the line count — `GroupSheetContent` and `SyncPlayGroupsContent` were each carrying a **byte-identical 26-line leave-confirmation `AlertDialog`**, now one `LeaveGroupDialog` (a duplication the audit's DUP family had not caught), and `HomeRows`' hero block became a `LazyListScope.heroRow` matching the five sibling extensions already in that file. The six that were suppressed are: `AppScaffold` and `JellyfinNavHost` (slot wiring and a flat route table — the list *is* the content), `JellyfinTextField` and `PlayerScreen` (their decomposition is CPX-8's and CPX-9's, an API change and a state-model change respectively, and shaving lines first makes both harder), `LibraryGridScreen` (every visible piece is already a named composable; a wrapper would need ten parameters to say less) and `PlayerGestureLayer` (its detectors must share one `pointerInput` scope to resolve against each other). Each carries its own reason; none is copy-pasted.
  3. **`Inject` is no longer exempt from `LongParameterList`; `Composable` still is.** Constructor coupling is precisely what the audit wants visible, and 11 offenders is a readable list. `SyncPlayController` (13) and `PlayerViewModel` (16) took theirs into the existing class-level `@Suppress` block beside their `LargeClass` entries, where the same trade is already argued. `Composable` was kept because the measurement says the rule cannot see what it is counting there: 52 offenders, and a composable's parameters are partly structural — `modifier`, slot lambdas, and hoisted state each cost one. Keeping it is the alternative the audit itself offered; this is the log it asked for.
  4. **`TooManyFunctions` stays at 20 and keeps its Composable ignore — measured, not assumed.** Reverting to 11 produces 25 class/interface offenders, and reading them is the argument: `ItemDao` (17), `JellyfinRepository` (13), `OfflineJellyfinRepository` (19), `PlayerHandle` (11), `DownloadRepository` (15). These are wide by contract. Dropping the Composable ignore adds 15 file-level offenders, all Compose screens, where the count measures how many small private composables a file has — `DownloadsScreen.kt` scores 38 and the audit calls it *a model for the UI layer*. `thresholdInFiles: 20` was added for consistency (the M0 raise had left it at 11): only `HomeScreen.kt` reaches even 11 non-`@Composable` file-level functions, and it does so *because* of this wave's `heroRow` extraction — a threshold that punishes the fix is the wrong threshold.
  5. **ARCH-4 is `ForbiddenImport`, scoped by path, not a new test.** `style.ForbiddenImport` bans `org.jellyfin.*` with rule-level `includes` limited to `**/app/src/main/**`, `**/core/ui/src/main/**` and `**/feature/*/src/main/**`. It rides the `detekt` task that is already in the gate, needs no new source file, and names the offending import with the reason attached. `src/test` is deliberately outside the scope — a fake may legitimately name an SDK type. Proven both ways rather than assumed: adding `import org.jellyfin.sdk.model.api.BaseItemDto` to `feature/home/.../HomeViewModel.kt` fails `:feature:home:detekt`; removing it passes. **The known gap:** this catches imports, not fully-qualified references. The tree has none today (grep-verified), and the audit's own direction was a "forbidden-import gate", but a `org.jellyfin.sdk.model.api.BaseItemDto` written inline would slip through.
  6. **The three frozen `:player` declarations are `internal`, and the `CastPlaybackHost` prediction was wrong.** `SyncPlayGroupsContent`, `PlayerViewModel` and `SyncPlayGroupsViewModel` are `internal`; `PlayerScreen` and `SyncPlayGroupsScreen` each gained a public overload that resolves its own `hiltViewModel()` and delegates to an `internal` one, so `:app` names a destination and nothing else — exactly the shape the 2026-08-07 architecture entry proposed. **That entry then predicted the `CastPlaybackHost` cluster could follow, and it cannot.** The compiler was asked rather than the reasoning trusted: making the three cast interfaces `internal` fails with `'public' function exposes its 'internal' parameter type 'CastPlaybackHost'` at `CastSessionCoordinator.attachHost`/`detachHost`. The anchor is not `PlayerViewModel` at all — it is that `:app` injects `CastSessionCoordinator` to call `.start()`, so the class is public, so `CastPlaybackCoordinator` is, so `CastPlaybackHost` is, so `PlaybackMediaSource`/`PlaybackSnapshot` are, so `PlayMethod`/`PlaybackTrack`/`ExternalSubtitle` are. **The 2026-07-31 `CastPlaybackHost` decision is therefore NOT superseded; it stands.** Unlocking the cluster needs a public starter seam for `:app` and an `internal` `CastSessionCoordinator` behind it — a design change, not a visibility sweep, and deliberately not taken here.
- **Reason:** a quality gate that cannot see the layer where most of the code lives is not a gate, it is a habit. The measured cost of the blindness was concrete — six composables over 100 lines, a 13-collaborator constructor, and a byte-identical dialog written twice in one package, none of which any tool would have mentioned. The rule applied throughout was the house one (targeted, commented `@Suppress`; the 2026-08-03 `PlayerViewModel` precedent), with one addition: a relaxation may stay only if the number that justifies it is written down. Four were measured; two were kept, two were dropped, and one was tightened rather than reverted. ARCH-4 converts the plan's best-kept invariant from a habit into a compile-time fact for the price of nine lines of YAML.
- **Tests:** none weakened, deleted, or changed in expectation. The only test-source edit is a `@Suppress("ReturnCount")` on the local `walk` function inside `PackageDependencyTest.firstCycle`, with its four exits named — an annotation, not a relaxed assertion. The 12 composable extractions are pure moves: no call site changed, no parameter defaulted away, and `assembleDebug` plus the full unit-test suite are green.
- **Honest residue:** 42 targeted suppression entries were added and one removed as redundant — 25 `ReturnCount` (two of them class-level, superseding a function-level one), 11 `LongParameterList`, 6 `LongMethod`. That is the "one-time suppression-adding sweep" the audit predicted, and most of it is `ReturnCount`, a rule that found no defects at any threshold between 2 and 6. If a future wave wants that noise back out, raising `ReturnCount` to 4 removes 22 of them and still sits two rungs below the M0 setting; the counts to make that call are in the table above.

## 2026-08-08 — the player UX wave: every panel outlives the auto-hide, and the timer starts over when the player is used (audit UI-1/2/3, UI-10/12/13/16/18)
- **Scope:** `player/ui/PlayerScreen.kt`, `PlayerControls.kt`, `PlayerUiState.kt`, `PlayerSheetChips.kt`, `PlayerSheets.kt`; new `player/src/test/.../ControlsAutoHideTest.kt` (two classes, 12 tests) plus one new case in `SheetChipSpecTest`; `docs/features/playback.md`.
- **Plan said:** `docs/PLAN.md` specifies the player's *features* (M5 transport and pickers, M9 gestures/trickplay/segments/PiP, M11 SyncPlay panels, M12 cast) and says nothing about where their state is held or how the controls hide. Nothing here changes what the player offers; all of it changes where the offer lives — which is why this is a decision record rather than a divergence, and why three of the entries below reverse a choice an *earlier* decision recorded.
- **Done instead:**
  1. **`PlayerSheet` is gone; `PlayerPanel` has seven values and `PlayerScreen` hosts all of them** (UI-1). The four pickers — audio, subtitles, speed, quality — were `remember`ed inside `PlayerControls`, which the screen wraps in `AnimatedVisibility(controlsVisible)`, so the four-second auto-hide disposed an open dialog mid-selection: realistically a second or two after the tap, since the timer had been running since before it. The KDoc on `PlayerActions.onOpenDisplaySheet`/`PlayerPanel` had named that exact hazard as the reason DISPLAY/GROUP/QUEUE were hoisted — the reasoning was right and had stopped at three of seven. Folding the two enums into one also dissolves the state that argued for the split ("separate because the hosting is genuinely different"): it no longer is. A chip reaches its panel through a total `SheetChipId.panel` — an eighth chip without a panel is a compile error — and `PanelHost`'s single exhaustive `when` is what will keep the next panel from being hosted somewhere that vanishes.
  2. **The auto-hide is suppressed while a panel is open — belt to (1)'s braces.** Hosting the panels above the bar is what actually fixes UI-1; this stops the *bar behind the dialog* going too, so dismissing a picker returns the user to the controls they opened it from rather than to bare video. It is also the honest reading of the timer's own question: a user with a dialog open is using the player, not ignoring it.
  3. **The auto-hide restarts on every interaction, and its rule became a pure function** (UI-3). `LaunchedEffect(shouldHide, timeoutMs)` never restarted — the key runner writes `true` over `true`, which is not a state change — so the bar hid four seconds after it first *appeared*, whether it had been used or ignored. The key is now a `ControlsAutoHide` value carrying an interaction counter, and the counter is bumped by **one wrapper around the whole action bundle** (`PlayerActions.reportingInteraction`) rather than at thirteen call sites: every way to act on this player — transport buttons, gesture double-taps, the keyboard runner, a chip tap, a choice inside a picker — passes through exactly one of those lambdas, so an action added later cannot quietly stop counting as use. `controlsAutoHide(…)` is pure and tested; the composable is left holding only the two system values a test cannot supply.
  4. **`ImmersiveLandscapeEffect` no longer restores `decorFitsSystemWindows`** (UI-2). There is no getter — `WindowCompat` only sets — so the "captured previous value" sitting among three genuine captures was the literal `true`, and `true` is the one value it may never be: `MainActivity.enableEdgeToEdge()` sets it false for the process and this is a single-activity app, so leaving the player flipped the whole app to decor-fitting for the rest of its life on API 26–34 (invisible on the API 36 test tablet, where the platform enforces edge-to-edge anyway). **The restore was dropped rather than made real:** the app's value and the player's are both `false`, so there is nothing to put back, and a captured-then-restored `false` would be a more elaborate way of doing nothing. The set on entry stays, as belt and braces for a window some future screen has changed. Orientation and the brightness override are still captured and restored — those have getters and genuinely differ.
  5. **The bars pad by `systemBars ∪ displayCutout`** (UI-16). `systemBarsPadding()` in a window whose bars are hidden resolves to zero on most devices, and the top bar then runs under the notch. A *union* rather than two chained paddings: both insets claim the same edge, and `.systemBarsPadding().displayCutoutPadding()` would inset by their sum. The bars stay in the union because they come back — transient-swipe bars, and three-button navigation on older devices, which is never hidden at all.
  6. **Focus is claimed at first placement and a failure is logged** (UI-12); **the chip row is `key(chip.id)`d** (UI-13); **`SheetChip` takes a `modifier`** (UI-18), applied to the outer 48 dp touch frame.
  7. **`PlayerScreen`'s `@Suppress("LongMethod")` rationale was rewritten** (UI-10). It described CPX-9 as unfixed — "scheduled with the next player wave" — in the file where CPX-9 *is* fixed. This wave is that wave. The comment now states what is actually left (one screen wiring a window, a lifecycle, a key layer, an auto-hide, seven panels and five overlays, roughly half of it comments) and why the two candidate extractions were weighed and refused: each needs six to nine parameters to say what the enclosing scope already knows. **The suppression stays** — the function is ~200 lines and no split takes it under 60, and claiming otherwise would be the same species of untrue comment UI-10 objected to.
- **Reason:** four of these were user-visible defects on the one screen the app exists for, and two of them (UI-1, UI-3) were the same mechanism seen from two sides — a timer that could not be told the user was still there, and pickers parked inside the thing it took away. The fix that mattered was moving state to where its lifetime belongs; the rest follows from it. UI-2 is the one bug in the set that this project's own hardware cannot show, which is why the device walk for this wave carries an API<35 emulator step.
- **Tests:** none weakened, deleted or changed in expectation. Two new classes: `ControlsAutoHideTest` pins the four suppression rules and both halves of the restart contract (an interaction changes the effect key; an unchanged recomposition does not, or the controls would never hide at all), and `PlayerActionsInteractionTest` invokes all thirteen lambdas in the bundle and insists each one reported *and* forwarded with its argument intact — which is what makes (3)'s "cannot quietly stop counting" a test rather than a hope. `SheetChipSpecTest` gains one case pinning the chip→panel mapping as a bijection. `:player` unit tests 206, whole tree 2 246, all green alongside ktlint, detekt, `:app:lintDebug` and `assembleDebug`.
- **Honest residue:** the auto-hide still cannot see a *drag in progress*. The scrubber commits on release (`onValueChangeFinished` → `onSeekTo`), so a drag longer than the timeout hides the bar under the finger. It is pre-existing, outside the audit's UI findings, and the fix — reporting an interaction from `onValueChange` — is one line in `Scrubber` whenever someone decides a 4-second drag is worth the extra recomposition per frame.
## 2026-08-08 — the delete cascade removes the row before the bytes, and only while the row is still its own (audit CORR-1)
- **Scope:** `core/database/.../dao/DownloadDao.kt` (`delete` → `deleteUnlessRunnable`), `data/downloads/.../impl/DownloadDeleter.kt`, `DownloadRepositoryImpl.setStorageLocation`, `DownloadEnqueuer.removeDoomedContainerRow`, `DownloadEnqueuer.isRetryable`; `DownloadDeleterTest`, `DownloadRepositoryStorageTest`, `DownloadEnqueuerTest`, new `CancelThenRedownloadScenarioTest`.
- **Plan said:** "**Delete cascade:** cancel active job if needed → **delete files + dir → DB rows** (FK cascade) → prune `ItemEntity(source=DOWNLOAD)` orphans incl. parents → keep `UserDataEntity` only if `toBeSynced`" (docs/PLAN.md, "Download pipeline"). Files first, rows second, and unconditionally.
- **Done instead:** the guarded row delete goes **first**, the files follow, and the whole Room half (guarded deletes, orphan prune, user-data sweep) runs in one `TransactionRunner.inTransaction` block with the file unlinks outside it.
  1. **`DELETE FROM downloads WHERE itemId = :itemId AND status NOT IN ('QUEUED','DOWNLOADING')`.** `QUEUED`/`DOWNLOADING` are exactly the pair `nextRunnable` picks up, so a row holding one of them when the cascade reaches it is a download somebody asked for *after* the cancel — never the one being deleted. Every caller claims its targets first with `demoteRunnable(ids, CANCELLED, now)`, which is atomic against the drain's own claim; the statement re-checks that the claim still holds at the moment the row goes. Two callers that did not claim now do: `setStorageLocation` (its rows can be `QUEUED`) and `removeDoomedContainerRow` (a doomed folder row never leaves `QUEUED`/`ERROR` on its own).
  2. **`isRetryable` gains `CANCELLED`.** It is the status a row holds between a cancel and its deletion, the UI maps it to *not downloaded* and offers **Download**, so a tap on it must write — the fresh `QUEUED` row is precisely what makes rule 1 skip the item.
- **Reason:** the audit's CORR-1 interleaving is a five-second window a user hits by changing their mind: cancel flips the row to `CANCELLED`, the badge instantly reads *not downloaded*, `scheduler.stop()` waits for the worker, and a re-tap writes a fresh `QUEUED` row that the cascade — arriving late and reading whatever it finds — deleted along with its directory and its metadata. No error, no download, nothing on screen. A guard fixes it only if it is the **first** destructive act: with files unlinked first, the check comes after the damage, and worse, after `enqueue`'s own `ensureRunning()` may have started writing into that directory again. Expressing the guard as the `DELETE` itself is the house pattern (`markDownloadingIfRunnable`, `requeueIfDownloading`, `setProjectedBytesIfAbsent`): the database enforces it instead of this class hoping for it.
  What the plan's order bought was crash-safety — a process death between the two steps leaving gigabytes nothing points at. That case is covered, and was already covered before this change: `OrphanSweeper` runs at the head of every drain and deletes item directories no row claims (audit 2026-07, STAB-04). It had to exist anyway, because a cancellation landing mid-file *recreates* the directory the old order had just removed. So the failure the old order protected against has a sweeper; the failure the new order prevents had nothing.
  The end state is also better than a plain refusal: the partial file is never unlinked and the re-enqueued row keeps `bytesDownloaded`, so cancel-then-re-download becomes a **resume**, which is what `ERROR` re-enqueue already means.
- **Tests:** `DownloadDeleterTest`'s `the files go before the rows` is now `the guarded row delete goes before the files`, asserting the new contract with the reason in the body — a contract change logged here, not a relaxed assertion; its sibling full-cascade test has the same reordering. Three new deleter tests (the skip, the mixed batch, the unguarded path unchanged), three new enqueuer tests (`CANCELLED` re-enqueues, `DOWNLOADED` does not, per-row queue positions), and `CancelThenRedownloadScenarioTest`, which plays the whole interleaving through the real repository, deleter and enqueuer with the re-enqueue driven from inside the `stop()` stub. One fixture was corrected to the fixed behaviour and is called out because its input changed: `the created timestamp survives a re-enqueue` used a `QUEUED` existing row, which a second tap must now leave alone, and uses an `ERROR` one — the state that path actually describes. Its assertions are unchanged.

## 2026-08-08 — an enqueue's metadata and its rows are one transaction, and a second tap on a live row is a no-op (audit CORR-4, CORR-6)
- **Scope:** `data/downloads/.../impl/DownloadEnqueuer.kt` (`write` split into `write` + `writeRows`, `TransactionRunner` injected), `DownloadDeleter.pruneOrphanedItems`; `DownloadEnqueuerTest`, `DownloadEnqueuerSizeTest`, `SeasonSeedingScenarioTest`, `DownloadFixtures`.
- **Plan said:** the plan describes what enqueue writes ("`ItemEntity(source=DOWNLOAD)`", "`DownloadEntity(QUEUED)` at the end of the queue") and says nothing about atomicity or about what a repeat tap does.
- **Done instead:** the cache upsert, the `maxQueuePosition()` read and every row write happen inside one `inTransaction` block (the download-quality preference is read *before* it — a DataStore flow is not database work), and a target whose existing row is not `isRetryable()` is skipped rather than rewritten.
- **Reason:** three defects, one seam.
  1. **CORR-4:** `DownloadDeleter.pruneOrphanedItems` reads "which items still have a download row" and deletes every `DOWNLOAD` item row outside that answer. Landing between the enqueuer's `itemDao.upsert` and its `downloadDao.upsert`, it deleted the metadata of an item whose row was one statement away — and the drain that later picks that row up throws `MissingMetadataException`, which `DownloadFailureClassifier` treats as **permanent**. The prune is now inside the cascade's own transaction (see the entry above) and the enqueue inside this one, which is the whole handshake.
  2. **CORR-6, queue positions:** `maxQueuePosition()` is read once and counted from, which only holds if no other enqueue commits in between. Two taps in the same second produced two downloads at the same position.
  3. **CORR-6, re-stamping (a behaviour change):** the container path has always filtered non-retryable episodes out before fetching; the single path wrote over whatever it found. A badge one tick stale, or a plain double tap, restamped a finished or in-flight row's `quality`, `bytesTotal` and `sizeIsExact` from the *current* preference — describing a plan the file on disk was never fetched under, and resetting the queue-position and size fields of a row the queue was actively using. The check now happens per row **inside** the transaction, which is the only place it is worth anything. The user-visible difference is that a tap on an item that is already downloaded or downloading returns `Success(emptyList())` — the same answer the container path has always given for a season that is fully on the device — and the detail screen's snackbar says *queued* for an item that is already there. That is the pre-existing container behaviour, and the alternative (a failure toast for a button the UI should not have offered) would be worse.
- **Tests:** three new enqueuer tests, none weakened. `DownloadFixtures` gains the direct `TransactionRunner` its `:data` twin already had, so the seam is injectable everywhere it is constructed.

## 2026-08-08 — one file owns the user-data requests; `setPosition` still sends one of them (audit DUP-5)
- **Scope:** `data/.../userdata/UserDataPush.kt` (new), `UserDataRepositoryImpl` (three push lambdas), `UserDataSyncer.push`.
- **Plan said:** "if online push `itemsApi.updateItemUserData(UpdateUserItemDataDto(...))`, clear flag on success" — already diverged from on 2026-07-28 (dedicated played/favourite endpoints) and 2026-07-29 (the worker asserts the whole row through all three, position last). The plan does not say where those requests live.
- **Done instead:** `pushPlayedState`, `pushFavoriteState` and `pushFullState` are `ApiClient` extensions in one file, with `pushUserData` composing all three in the order the server forces. `UserDataSyncer` calls `pushUserData`; `UserDataRepositoryImpl` calls the single-operation one that matches the operation the user performed. **The audit's literal fix — every caller through `pushUserData` — was not taken.**
- **Reason:** the duplication the audit found is real (each of the three requests was spelled out twice, and the rule that orders them — `markPlayedItem` clears the server's resume position, so the position must be asserted *after* it — was written down in only one of the two copies). One file now holds the requests and states that rule once, at the top, for both callers. What routing *every* operation through the composite would add is two extra requests per call, and the caller that pays is the worst possible one: `PlaybackReporter` calls `setPosition` every five seconds for the length of a film, so each tick would become three requests, one of which **clears the server's position** before the next restores it. `setPlayed` needs no position re-assertion either, and the file now says why instead of leaving it looking like an oversight: its local edit already mirrors the server's clearing (`playbackPositionTicks = 0` when played), so the two agree without a second call. The invariant is satisfied by construction for the single operation and by ordering for the whole-row assertion; both statements now live in the same paragraph.
- **Tests:** no behaviour changed, so no expectation changed. `UserDataSyncerTest`'s existing `the dedicated endpoints go first, so the position is not cleared behind them` now exercises the shared `pushUserData` and is what pins the ordering for both callers.

## 2026-08-08 — the Downloads screen stops redrawing itself, and the chrome padding is read where it is used (audit PERF-1/5/10/11/14/20/21/26, UI-7/9/14/15/19)
- **Scope:** `feature/downloads/*` (`DownloadsUiState.kt`, `DownloadsScreen.kt`, `DownloadRows.kt`, `DownloadProgressRatchet.kt`, `DownloadsViewModel.kt`), `feature/search/SearchScreen.kt`, `feature/library/LibraryUiState.kt`, `app/MainActivity.kt`, `core/ui/theme/GlassDefaults.kt` (one parameter); new `DownloadGroupCacheTest`, new cases in `DownloadsUiStateTest`, `DownloadsScreenTest`, `DownloadProgressRatchetTest`.
- **Plan said:** `docs/PLAN.md` specifies what the Downloads screen *offers* (two tabs, grouping, progress, pause/resume/cancel/reorder, a storage header) and the app's glass chrome; it says nothing about which composable takes which parameter, how often a projection may be rebuilt, or how a blur is scaled. Nothing here changes what any screen offers. Six choices are recorded because they are visible, or because they depart from what the audit itself proposed.
- **Done instead:**
  1. **The Wi-Fi-only row is one composable, and its label is `onBackground`.** The compact storage card and the wide network panel each carried a copy, drifted on the label colour (`onSurfaceVariant` vs `onBackground`) and on nothing else (UI-7 = DUP-11). The wide panel's colour is the survivor: the label names the one control on its row, it is 16sp/W600 rather than a caption, and white@70 % on the `#202020` m-surface these panels are drawn on is the dimmer of the two — so unifying upwards is also the contrast-preserving direction the 2026-08-05 accessibility audit prefers. The compact card's label is therefore *slightly brighter* than before; that is the deliberate half of the change.
  2. **`DownloadGroupCache` compares whole rows, not the audit's "cheap signature".** PERF-11 proposed memoising `toGroups()` on ids + statuses + `bytesOnDisk`. That key is wrong here, because the groups hold the `DownloadItem`s the rows *draw from*: artwork arriving with a metadata refresh, or a resume position written by another screen, changes none of those three fields and everything about what the row should show — a keyed cache would strand them until an unrelated write happened to land. A structural comparison of the finished sub-list is exact, short-circuits on the first difference, and is still far cheaper than the grouping it replaces (a map, two sorted lists and one `lowercase()` per item, several times a second). `DownloadGroupCacheTest`'s `metadata arriving regroups` is that argument as a test.
  3. **The five row actions take an item id, not a `DownloadItem`** — `DownloadsActions` and the five matching `DownloadsViewModel` methods. Every one of them already used nothing but the id; taking the row forced `QueueRowActions` to take one too, which is an unstable parameter rebuilt on every progress tick where an id and two booleans are the whole input (PERF-14). A public API shape change inside `:feature:downloads`, with no behaviour attached.
  4. **`HazeInputScale.Auto` on every glass surface, and the structural half of PERF-1 deliberately not taken.** One parameter in `:core:ui`'s `glassSurface` — the app's only `hazeEffect` call site — lets Haze blur the backdrop at reduced resolution instead of at full device resolution, which is GPU cost paid per frame for detail an 18dp blur discards anyway. `Auto` rather than `Fixed(0.5f)`: the factor should follow the blur radius, and pinning one here would be a number nobody could later defend. The audit's other half — dropping `hazeSource` where the glass could be flat `mSurface` — is **not** done, because the audit itself asks for a systrace fling measurement first and this wave has no device measurement behind it.
  5. **The pinned layout has one list, so a tablet's scroll survives a tab switch** (UI-15). Two byte-identical `LazyColumn`s in two `when` branches are two scroll states; the phone layout has always had one list, so the two disagreed. The visible change is on tablets only: switching tabs now keeps the scroll offset instead of jumping to the top, matching the phone.
  6. **PERF-26 is fixed in `app/MainActivity.kt` alone, and only halfway.** The Play-services probe is off the `onCreate` critical path — posted through `lifecycleScope.launch(Dispatchers.Main)`, non-`immediate` precisely so it does not run inline — but it is still a binder round trip on the main thread, just no longer one the first frame waits for. Moving the probe itself onto `CastAvailability`'s executor is the real fix and lives in `:player`, which this wave does not touch.
- **Reason:** PERF-5 is one screen recomposing wholesale two to eight times a second during a transfer, and every finding above is a facet of it or of the same habit elsewhere: state classes computing on read instead of on build (PERF-5/21), composables taking a whole unstable state where a scalar would do (PERF-5/14), per-tick work over the whole table where only a subset is read (PERF-10/11), and an animating value read in composition where the layout phase would do (PERF-20). The screen's own precedents were already there to copy — `queueStats` for the precomputation, `DownloadSpeedTracker` for filtering first, `DownloadMetadataCache` for memoising, `AnimatedChromePadding`/`SnackbarBottomInset` for the deferred read — so most of this is applying the file's existing answers in the places that had not taken them.
- **Honest residue:** `ChromeAwarePadding` is written **twice**, in `:feature:downloads` and `:feature:search`, because its natural home is `:core:ui` beside `LocalAppChromePadding` (where `SnackbarBottomInset` already implements the same idea) and `:core:*` belonged to another agent for this wave. The hoist is a three-file move whenever someone picks it up. `DownloadsChromeState` also carries a `StorageSummary` rather than `:data`'s `StorageUsage` for a stability reason rather than a modelling one: the Compose compiler infers stability per compilation unit, `:data` is not compiled with it, and there is still no stability-configuration file in the project — the one-line alternative that would make this workaround unnecessary.
- **Tests:** none weakened, deleted or changed in expectation. `DownloadsViewModelTest`'s eight action call sites pass `row.itemId` where they passed `row` — a signature change, not a relaxed assertion, and every `coVerify` on the repository is untouched. New: `DownloadGroupCacheTest` (8 cases: the identity contract and five ways to invalidate it), 9 cases in `DownloadsUiStateTest` (the precomputed `downloadedBytes`, `storageSummary`'s two directions, `usageFraction`'s guards, and the chrome's own fields), 4 in `DownloadsScreenTest` (`ChromeAwarePadding`'s edges, including that the read *follows* an animating source rather than capturing it), and 2 in `DownloadProgressRatchetTest` pinning the queue-subset contract.
## 2026-08-08 — one exception→`AppError` mapper for the whole app, and a 403 now means "sign in again" everywhere (audit DUP-1, DUP-10 tail)
- **Scope:** `core/network/ApiCalls.kt` (`apiCall` deleted, `runCatchingApi` + `Throwable.toAppError` moved in and made public), `core/network/AuthRepository.kt`, `ServerDiscoveryRepository.kt`, `SessionRepository.kt`; `data/ApiErrorMapper.kt` **deleted**, imports repointed in `OnlineJellyfinRepository`, `HomeLayoutRepository`, `UserDataRepositoryImpl`, `UserDataSyncer`, `data/downloads/DownloadApi.kt`, `DownloadErrorCopy.kt`, `DownloadFailure.kt`; `player/resolve/PlaybackInfoResolver.kt`; `data/DelegatingJellyfinRepository.kt` (status ints); new `core/network/src/test/.../ApiErrorMappingTest.kt`.
- **Plan said:** `docs/PLAN.md` gives the taxonomy (`AppError`) and the rule that "no UI layer ever sees a status code"; it does not say where the mapping from SDK exception to `AppError` lives, and it does not decide what 403 and 404 mean.
- **Done instead:** one public `runCatchingApi` / `Throwable.toAppError` pair in `:core:network`, which every path now folds through. The `:data` copy is gone, the `:player` copy is gone, and `apiCall` — the `internal` one whose invisibility *caused* the `:player` copy — is gone with them. **The `:data` answers won: 403 → `Unauthorized`, 404 → `NotFound`.**
  1. **403 is an authentication failure, not a server fault.** `DelegatingJellyfinRepository`'s own table already documents "401/403 **surfaced unchanged** so the session layer can re-authenticate", and `DownloadFailure` classifies `Unauthorized` as PERMANENT. Two of the three copies answered `Server(403)`, so a revoked token or a policy change discovered at `/PlaybackInfo` was reported to the user as "the server had a problem" and never reached sign-out. **This is a behaviour change in the player** and is the point of the entry.
  2. **404 is a missing item.** `UserDataSyncer` abandons a pending row on `NotFound` and `DownloadFailure` stops retrying; neither fires on `Server(404)`.
  3. **One caller did depend on `Server(404)` and was changed with it.** `AuthRepository.observeQuickConnectState` read `error is AppError.Server && statusCode == 404` to mean "the server has forgotten this Quick Connect request" → `QuickConnectState.Expired`. It now reads `error is AppError.NotFound`. Found by grepping `AppError.Server` across the tree before the switch, not after; `AuthRepositoryQuickConnectTest`'s existing `a request the server has forgotten (404) ends the flow as expired` covers it unchanged, because it asserts the emitted state rather than the intermediate error.
  4. **`PlaybackInfoResolver.resolve` keeps its whole negotiation inside the mapper**, not just the HTTP call: the device-profile build and the response read are both places the SDK throws, and both belong in the same taxonomy. The body moved to a private `negotiate` and `resolve` is the two-line fold.
  5. **`storageCall` stayed `internal` in `:core:network`.** It is a different question (Room/credential-store failures → `AppError.Storage`) with one module's worth of callers.
  6. **DUP-10 tail:** `setOf(502, 503, 504)` in `DelegatingJellyfinRepository` is now `HttpURLConnection.HTTP_BAD_GATEWAY/HTTP_UNAVAILABLE/HTTP_GATEWAY_TIMEOUT`.
- **Reason:** three copies of a mapper is a duplication finding; three copies that *disagree about whether the user is still signed in* is a defect with a duplication as its cause. The merged mapper is a strict superset of all three behaviours (the `:core:network` copy's `ApiClientException` catch-all is kept as the arm below `TimeoutException`/`IOException`, which is what still covers `SecureConnectionException`, `InvalidContentException` and `MissingBaseUrlException`; the `:data` copy's log line for an unrecognised throwable is kept). `:core:network` is the home rather than `:core:common` because the mapper names SDK exception types and `:core:common` is a plain JVM module with no SDK on it — and every module that maps an SDK failure already depends on `:core:network`.
- **Tests:** none weakened, deleted or changed in expectation. New `ApiErrorMappingTest` (9 tests) pins each status answer with the caller that depends on it named in the test body, plus the two properties a catch-all must have: it folds through `toAppError`, and it rethrows `CancellationException`. Existing `PlaybackInfoResolverTest`, `AuthRepositoryQuickConnectTest`, `DownloadFailureClassifierTest` and `DelegatingJellyfinRepositoryTest` all pass untouched.
- **Honest residue:** `AppError.NotFound` carries an `id` and the mapper has none to give, so a 404 maps to `NotFound(id = "")` — the pre-existing `:data` behaviour, now the app's. No consumer reads that field on a mapped error (checked); the alternative was inventing an id, which is worse than an empty one.

## 2026-08-08 — the singleton graph is built after the first frame, not inside `Application.onCreate` (audit PERF-2)
- **Scope:** `app/JellyboostApplication.kt`, `core/network/ApiClientProvider.kt`.
- **Plan said:** `docs/PLAN.md` (":app") gives the Application the Hilt graph, the WorkManager configuration and the app-wide collaborators; it says nothing about when they are constructed.
- **Done instead:** the five process-lifetime collaborators are injected as `dagger.Lazy<T>` and started from one coroutine on the `@ApplicationScope` scope; `ApiClientProvider`'s two SDK fields became `by lazy`.
  1. **`ApiClientProvider`'s constructor is now free.** It was the expensive end of the chain — `createJellyfin { … }` pulls a device id out of `SharedPreferences` (a blocking XML read, plus a synchronous `commit()` fsync on the very first run), reads the device name through a `Settings.Global` binder call, and builds Ktor/OkHttp/serialization. Anything injecting anything that reaches this class paid all of it. `by lazy`'s default synchronized mode is what makes deferring it safe from the background thread the graph is now built on.
  2. **The five are deferred, each for its own reason, and one of them hops back to Main.** `UserDataSyncTrigger`, `DownloadedMetadataRefresher` and `BrowseCacheMaintenance` `start()` by launching into a scope and collecting a `StateFlow` — a `StateFlow` replays its current value, and there is no connectivity *edge* to miss because the monitor they hang off is itself part of what is starting. `CastSessionCoordinator.start()` delegates to `GmsCastSessionMonitor`, which already launches on its own main-dispatcher scope, so it is thread-agnostic by construction. `SyncPlayPresenceCoordinator.start()` calls `ProcessLifecycleOwner.get().lifecycle.addObserver`, which asserts the main thread — so it alone is `withContext(mainDispatcher)`, and only the `start()` call is, not the construction. `LifecycleRegistry` brings a late observer up to the current state, so registering after `ON_START` still delivers it.
  3. **`workerFactory` stays eager.** `Configuration.Provider` is a platform contract WorkManager may read on its own initialization, and `HiltWorkerFactory` is a map of `Provider`s that builds no worker until one runs. Deferring it would trade a real contract for no measurable gain.
- **Reason:** every `@Inject lateinit` field on an `@HiltAndroidApp` Application is resolved inside `super.onCreate()`, on the main thread, before any activity exists — so five fields meant the whole singleton graph, disk I/O and a binder round-trip in front of the first frame, on the one code path a user experiences as "how fast does this app open". The `Lazy` + coroutine shape is the standard fix and needs no new class; making the provider's own construction lazy is what makes it a fix rather than a relocation, since the cost would otherwise just move to whichever background thread got there first.
- **Tests:** no new unit test. What changed is *when* Hilt resolves five fields — there is no seam a JVM test can hold, `JellyboostApplication` has no unit test today, and a test asserting "these fields are `Lazy`" would pin the implementation rather than the behaviour. The contract is documented on the class instead, per-field, and the existing instrumented `AppLaunchA11ySmokeTest`/`AppChromeTraversalTest` exercise a real cold start. **Device verification is owed for this item:** launch, background/foreground (SyncPlay presence), and a cast session started from the top bar.
- **Honest residue:** the deferral is *unordered* by design and the KDoc says so. If a future collaborator ever needs another to have started first, this shape will not give it to them and the fix is an explicit sequence, not a re-ordering of the five lines.

## 2026-08-08 — the server-setup flow says so when the token is about to cross the network in the clear (audit SEC-10, SEC-11, SEC-12, QUAL-2, QUAL-3)
- **Scope:** new `feature/auth/ServerAddressSafety.kt` + `ServerAddressSafetyTest.kt`; `feature/auth/ServerSetupViewModel.kt`, `ServerSetupScreen.kt`, `res/values/strings.xml`, `ServerSetupViewModelTest.kt`; `core/network/HostForLog.kt`, `AuthRepository.kt`, `ApiClientProvider.kt`, `connectivity/ServerReachabilityProbe.kt`; `player/syncplay/socket/OkHttpSyncPlaySocket.kt`; `player/model/PlaybackMediaSource.kt` + new `RemotePlaybackMediaSourceTest.kt`; `core/datastore/EncryptedSecureCredentialStore.kt`.
- **Plan said:** `docs/PLAN.md` ("ServerSetup") specifies discovery, a manual address field and a connect action. It does not describe any warning, and it does not describe an extra press between resolving a server and reaching Login.
- **Done instead:**
  1. **SEC-10 — a cleartext warning with an acknowledgement, not a block and not a silent line.** When the *resolved* address (not what was typed — a bare hostname resolves to `https` as easily as to `http`, and only the answer says which the app will use) is `http://` on a host that is not loopback, RFC1918, link-local, CGNAT, ULA, a `.local`/`.lan`/`.home`/`.internal`/`.home.arpa` name or a single-label LAN name, the flow stops on the setup screen and shows what happens to the access token. **Pressing Connect a second time is the acknowledgement** and goes straight through — the server has already answered, so nothing is asked of it twice. Typing a different address retracts both the warning and the acknowledgement.
     - **Why a stop rather than a passive line:** the screen navigates away on success, so a non-blocking notice here is a notice nobody reads. One extra press is the smallest thing that guarantees it was on screen, and it is not a block: there is no "are you sure" dialog, no disabled button, and no second decision to make.
     - **Why the existing Connect button rather than a "Continue anyway" one:** a second control would need a second string in 69 locales to say what the button beside it already says, and the banner names the action explicitly.
     - **False positives are the thing being avoided, not false negatives.** A public host reached through a VPN, or a LAN with a real domain name, will be warned about once. A warning the user cannot act on is one they learn to dismiss, and almost every Jellyfin install is plain `http://` on a home network — hence a rule that stays quiet for all of those.
     - **The classifier is not built on `hostForLog`.** That helper's own contract is "never route, connect or *compare* on its output", and comparing is the whole of this function; `ServerAddressSafety` has its own parser, and says why in its KDoc.
  2. **SEC-11 — four address log sites, one helper.** `hostForLog` is now public (it was `internal` and `:player` could not see it). `AuthRepository`'s login-context line — INFO, full address, in the sign-in flow a bug reporter pastes — is host-only at DEBUG; `ApiClientProvider`'s three `useServer`/`useSession`/`useAddress` lines and `OkHttpSyncPlaySocket`'s websocket-open line are host-only too. Nothing else about those lines changed.
  3. **SEC-12 — `RemotePlaybackMediaSource.toString()` prints no URL.** The rule is *no URL*, not *not that one*: `transcodingUrl` carries an `ApiKey`, `path` is whatever the server put in `Path` (a URL for an `HTTP`-protocol source, someone's library layout otherwise), and every `ExternalSubtitle.url` is a server-issued delivery URL. Each is replaced by what a log actually wants — whether there is one, and how many. Same shape as `StoredSession.toString()`.
  4. **QUAL-2** — `ServerReachabilityProbe`'s last plain `runCatching` around a suspend Room read is `runCatchingUnlessCancelled`. **QUAL-3** — `EncryptedSecureCredentialStore` takes `@IoDispatcher` through its constructor instead of naming `Dispatchers.IO` three times; no behaviour change, and its KDoc no longer claims otherwise.
- **Reason:** the app's security posture is otherwise strong, and SEC-10 is the one gap with a realistic attacker: a port-forwarded server reached from public Wi-Fi hands the `Authorization` header to everyone on the path, and nothing in the app had ever said so. The other four are the same class of thing the 2026-08-01 history scrub was about — a value that is harmless until it is in a logcat someone pastes into an issue.
- **Tests:** none weakened, deleted or changed in expectation. `ServerAddressSafetyTest` pins the classification both ways across ~40 addresses, including the range everybody misremembers (`172.16–31`, not all of `172`) and the strings that only look like addresses. Four new `ServerSetupViewModelTest` cases cover the warning, the acknowledging second press (with `coVerify(exactly = 1)` on the resolve, so it cannot silently become a second round-trip), the retraction on edit, and the LAN server that must stay silent. `RemotePlaybackMediaSourceTest` asserts on the *token*, not on the wording, so the redaction cannot be defeated by a later rewrite of the format string.
- **Honest residue — one English-only string, and the first `tools:ignore` in the tree** *(CLOSED 2026-08-21: the 69 translations landed — each naming the Connect button by its own locale's label — and the attribute plus the module's `xmlns:tools` went with them; this residue was also what CI's standalone i18n gate had been failing on since the first pushed run)*. `server_setup_cleartext_warning` exists in `values/` and nowhere else. `MissingTranslation` is an `error` in `config/lint/lint.xml` precisely because every other translatable string is in all 69 locales (localized in one pass on 2026-08-05), so this needed a decision rather than a shrug:
    - **`config/lint/lint.xml` was not touched.** `tools:ignore="MissingTranslation"` sits on that one `<string>` element, so the next untranslated string still fails `:app:lintDebug`. This is the same shape as the house rule for detekt — a targeted, commented suppression, never a threshold change.
    - **Why not translate it now:** it is a *security* warning. A machine translation of "your sign-in token crosses the network in the clear" that lands slightly wrong misleads a user about a security property of their own network, and the sentence also has to keep naming whatever `server_setup_connect` says in that language. English that is right beats 69 renderings that might not be.
    - **The debt is real and is logged in `STATUS.md`'s owed list.** The attribute and its comment come out with the translations.

## 2026-08-08 — the SDK stops at `:data` because the compiler says so (audit ARCH-1, ARCH-2, ARCH-3, DUP-7, DUP-8)
- **Scope:** `data/build.gradle.kts`; 10 files in `:data` and `DownloadApi.kt` in `:data:downloads` (visibility only); new `core/common/StartOnce.kt` + `StartOnceTest.kt`; `core/network/connectivity/ConnectivityEdges.kt` + its test; `data/ConnectivityRefresher.kt` + its test; `data/cache/BrowseCacheMaintenance.kt`, `data/userdata/UserDataSyncTrigger.kt`, `data/downloads/DownloadedMetadataRefresher.kt`; `HomeViewModel`, `LibrariesViewModel`, `LibraryViewModel`, `SearchViewModel`, `ItemDetailViewModel`; `config/detekt/detekt.yml`.
- **Plan said:** `docs/PLAN.md` ("Data layer", "Modules") states the invariant — the Jellyfin SDK stops at `:data`, the UI layer sees `dev.jellyboost` domain models only — but does not say how it is enforced. Since ARCH-4 (2026-08-06) the enforcement has been a detekt `ForbiddenImport` rule.
- **Done instead:** the invariant is now enforced by the **build graph** for the `:data`-fed feature modules, with detekt as the second line rather than the only one.
  1. **ARCH-2 — `:data` got the internal-visibility sweep it never had.** Method: list every implicitly-public top-level declaration in `data/src/main`, grep each identifier across `app/`, `feature/*`, `player/`, `data/downloads/`, `core/*` and `baselineprofile/` for a real code consumer (not a KDoc mention), internalize the ones with none. **Internalized (13):** `ItemMapper`, `ImageUrlFactory`, `ImageKind`, `ArtworkRequestWidths`, `ItemPage`, `ItemPagingSource`, `UserDataSyncer`, `SyncOutcome`, `UserDataSyncScheduler`, `WorkManagerUserDataSyncScheduler`, `UserDataSyncWorker`, `BrowseCacheWriter`, `resolveHomeSections`; plus `DownloadApi` in `:data:downloads`. **Kept public**, each with a verified cross-module consumer: `JellyfinRepository`, `UserDataRepository`, `UserDataEventBus`, `UserDataChange`, `UserDataSyncTrigger`, `ConnectivityRefresher`, `BrowseCacheMaintenance`, `ItemEntityMapper`, `HomeLayoutRepository`, `DEFAULT_HOME_SECTIONS`.
     - **`BrowseCacheWriter` was on the brief's keep-public list and is internal anyway.** Re-verification found its only out-of-module appearances are four KDoc references (`DownloadEnqueuer`, `DownloadedMetadataRefresher`, two DAOs) explaining what deliberately does *not* route through it. A prose cross-reference is not a consumer, and this one is specifically prose about *not* calling it.
     - **Two constructors became `internal`** because a public one may not name an internal parameter type: `ItemEntityMapper` (takes `ItemMapper`/`ImageUrlFactory`/`ArtworkRequestWidths`) and `UserDataSyncTrigger` (takes `UserDataSyncScheduler`). Both are Hilt-injected everywhere but their own module's tests, and `DownloadedMetadataRefresher` already had exactly this shape.
     - **`UserDataSyncWorker` is internal and still runs.** Kotlin `internal` is public in bytecode for a class, and `HiltWorkerFactory` resolves workers through a generated `Provider` map inside the module, not by `Class.forName` from outside it. `DownloadWorker` in `:data:downloads` has been internal all along, which is the precedent.
  2. **ARCH-1 — `api(libs.jellyfin.sdk)` → `implementation` in `:data`.** The comment being replaced justified `api` with "the SDK types appear in this module's own **(internal)** API surface", which contradicts itself: an internal surface is the thing that must not be exported. **Compile fallout across the whole tree: one line, and it was a test fixture** — `data/src/test/.../FakeImageUrlFactory` needed `internal` to match the interface it implements. Every `main` source set in `:app`, all seven `feature/*` and `:player` compiled untouched, which is the finding: nothing outside `:data` was leaning on the transitive SDK, so the export had been pure attack surface. `:data:downloads` is the one consumer that genuinely speaks DTOs and is unaffected — it takes the SDK from `:core:network`.
  3. **`:core:network` keeps its `api(libs.jellyfin.sdk)`, deliberately.** Checked, not assumed: `jellyfinAuthorizationHeader` extends `ApiClient`, `Throwable.toAppError` maps SDK exception types, and `SdkDateTime`/`ApiClientProvider` name SDK types in public signatures. That export is real API, not leakage, and `:player` and `:data:downloads` both consume it as such.
  4. **ARCH-3 — the detekt gate now covers `player/**/ui/**`, and the audit's spot-check was wrong.** It predicted 0 findings; the measured answer on 2026-08-08 is **2**: `player/ui/TrickplayPreview.kt` imports `ApiClient` for the `QUERY_ACCESS_TOKEN` constant, and `player/syncplay/ui/SyncPlayGroupsViewModel.kt` catches `InvalidStatusException`. Both are genuine violations with small fixes (re-export the constant from `:core:network`; fold the catch through `toAppError`), and neither was applied here because `:player` was owned by a parallel worktree in this wave. The rule is switched **on** with those two files named in `excludes` and each fix written next to its name — every other file in both `ui` packages is guarded from today, and the debt has an address instead of the whole module staying exempt. Per the H7 precedent this is a measured, per-rule, commented change; no threshold moved.
  5. **DUP-7 — one `StartOnce` latch and one `onEachOnlineStretch` collect, replacing three copies of each rationale.** `StartOnce` lives in `:core:common` (pure JVM, `AtomicBoolean`) and carries the "why `compareAndSet` and not a `Boolean`" argument once. `onEachOnlineStretch` went to `core/network/connectivity/ConnectivityEdges.kt` rather than `:core:common` as the brief suggested, because it names `ConnectionStateProvider` and `:core:common` is a plain JVM module with no such type — and because it belongs directly beside `onlineStateChanges`, whose contract it deliberately inverts (a background collaborator acts on the flow's current value; a screen must not). Both `onlineStateChanges` and the new helper now share one private `onlineStates()`, so the `map`/`distinctUntilChanged` pair exists once.
  6. **DUP-8 — `ConnectivityRefresher.reloadOnChange(scope, onlyIf, reload)`, five call sites.** It sits beside the class the ViewModels already inject, so no feature module gained a dependency, and it takes the scope rather than being a `ViewModel` extension, which would have put `lifecycle-viewmodel` on `:data`. **It is an extension, not a member, and that was learned from the gate:** as a member it is virtual, so the fifteen-odd ViewModel test classes that fake `ConnectivityRefresher` with a MockK stub of `connectivityChanged` all threw `MockKException` on an unstubbed call (`:feature:detail` alone, 15 failures). Stubbing the helper in every one of them would have replaced the behaviour under test with a stub of the thing being consolidated; an extension resolves statically, so a mocked refresher runs the real body over its stubbed flow and every existing test keeps testing what it was written to test. The reasoning is on the function. The three byte-identical copies are now one line each; `LibraryViewModel` passes the facets-already-asked-for predicate and `SearchViewModel` the non-blank-query one. The "both directions matter, and a reconfirmation is a third case with no edge behind it" argument moved to the helper; each ViewModel keeps only what is true of *it*.
- **Reason:** ARCH-4 gave the invariant a rule that can only see `import` lines — a fully-qualified `org.jellyfin.sdk.model.api.BaseItemDto` in a ViewModel signature has always been invisible to it. Making `:data`'s SDK dependency `implementation` closes that gap with the one mechanism that cannot be forgotten or fully-qualified around: the types are not on the feature modules' compile classpath at all. That was only safe once ARCH-2 had established that nothing outside the module was using them, which is why the brief sequenced the two — and the sweep is worth having on its own, since a module's public surface is a claim about what may be depended on.
- **Tests:** none weakened, deleted or changed in expectation. New `StartOnceTest` (4 tests, including 16 threads racing the latch — the property a plain `Boolean` fails and the one whose production symptom would be an invisible second forever-collector). New `ConnectivityEdgesTest.OnEachOnlineStretch` (6 tests) pins the app-start-included contract that is the *difference* from `onlineStateChanges`, so the two cannot silently converge. New `ConnectivityRefresherTest.ReloadOnChange` (5 tests) pins both directions, the reconfirmation case, and that the predicate is re-read per change rather than captured. The existing `BrowseCacheMaintenanceTest`, `UserDataSyncTriggerTest`, `DownloadedMetadataRefresherTest` and all five ViewModel test classes pass untouched — which is the evidence the three starters and five observers kept their behaviour.
- **Honest residue:** `ItemEntityMapper` stays public and its `toEntity`/`toDomainOrNull` still name `BaseItemDto`, so `:data` does export *one* SDK-typed signature. That is real and load-bearing — `:data:downloads` writes DTOs it fetched itself through that mapper — and the consumer already has the SDK from `:core:network`, so the export costs nothing that module did not already have. The invariant this entry is about concerns the **UI** layer, and no feature module can reach the type. Second residue: the two `:player` exemptions above; they are debt, not a decision that the code is right.
## 2026-08-08 — one Back button, one dialog, one header: the app's chrome stops being written per module (audit DUP-2, DUP-4, DUP-6, DUP-9)
- **Scope:** new `core/ui/component/JellyboostDialog.kt` (`JellyboostAlertDialog`, `ConfirmDialog`), new `core/ui/component/ScreenHeader.kt` (`ScreenHeader`, `ScreenHeaderTitle`), `core/ui/theme/Dimens.kt` (`HeaderPadding`); `core/ui/res/values*/strings.xml` ×70 (four new names); 22 string names **deleted** from `:app`, `:player`, `:feature:auth/detail/downloads/home/library/settings`, ×70 locale files each; call sites in `SettingsScreen.kt`, `LibraryGridScreen.kt`, `ItemDetailScreen.kt`, `ItemDetailHeader.kt`, `DownloadsScreen.kt`, `DownloadRows.kt`, `LoginScreen.kt`, `HomeHero.kt`, `PlayerControls.kt`, `PlayerSheets.kt`, `SyncPlayQueueSheet.kt`, `SyncPlayLeaveDialog.kt`, `SyncPlayGroupsScreen.kt`, `ConnectionStatus.kt`; new `AuthPanel` in `feature/auth/ServerSetupScreen.kt`, consumed by `LoginScreen.kt`.
- **Plan said:** `docs/PLAN.md` specifies the screens and `:core:ui` as the shared design-system module ("UI never sees SDK types; shared components live in `:core:ui`"). It does not say where a dialog's chrome, a pushed screen's header or a chrome action label lives.
- **Done instead:** three extractions and one string consolidation, with four choices that are visible or that depart from the audit's own proposal.
  1. **Three dialogs change appearance, deliberately.** The hairline idiom (`border(HairlineWidth, PanelHairline, shapes.extraLarge)` + `containerColor = surface`) was hand-spelled at seven sites and **absent at three** — the detail screen's `DeleteDownloadDialog` and the downloads screen's `DeleteDownloadDialog` and `CancelAllDialog` — which drew default M3 `surfaceContainerHigh` with no outline. All ten now go through `JellyboostAlertDialog`, so **those three gain the app's edge and surface colour**. That is the user-visible half of DUP-2 and is the point of doing it: `SyncPlayLeaveDialog`'s KDoc claimed the idiom "can only ever drift together" while three dialogs had already drifted off it entirely. The KDoc's claim is now true because one composable owns it, not because three files agree.
  2. **`PlayerSheets`' `OptionDialog` stops using `android.R.string.cancel`.** `player/res/values/strings.xml` has carried a comment since B10 saying every dialog button is an app string, because the platform string follows the *device* locale and a French device showed "Annuler" beside this app's English rows. The four track/quality/speed pickers were the one place still using the platform string. Now `action_cancel`, which makes the comment true and removes the last locale-mismatch path.
  3. **`nav_home` is deliberately NOT consolidated.** The audit lists it first in the `Home` group, and its translations are byte-identical to the other four in all 70 files — so this is a departure. It is a *destination's name* in a four-member tab family (`nav_libraries`/`nav_search`/`nav_downloads`) rather than a chrome action; moving one member out would leave `TopLevelTab` reading `CoreUiR.string.action_home` beside three `R.string.nav_*`, and the family is the thing that keeps the two nav bars from drifting. The audit's own calibration principle — keep a label separate where the context genuinely differs — is what this applies. Cost: 70 strings not saved, out of ~1,540 that were.
  4. **`Dimens.HeaderPadding` is a new 20dp token rather than a reuse of `Dimens.PanelPadding`,** which is also 20dp. One is a surface's *interior*, the other a screen chrome's *margin*, and they would move independently the moment either did. Precedent named in the KDoc: `GlassDefaults.ChromeFill` and `BottomNavFill` are equal by argument rather than by coincidence and are kept as separate tokens for exactly this reason. It replaces three `private val HeaderPadding = 20.dp` copies kept in step by a prose comment in each file.
  5. **`ItemDetailScreen.OverlayNav` is deliberately not a `ScreenHeader` caller,** though the audit counts it as the fourth copy. It draws no title and puts Home at the *end* of the row behind the favourite heart, because it floats over a full-bleed backdrop rather than sitting above a list. Folding it in would take a boolean saying which end Home belongs at — the representable-nonsense shape UI-8 in this same audit is about. It does take the shared `action_back`/`action_home` labels, and `ScreenHeader.surfaceTint` exists to accept the `ChromeFill` it uses.
  6. **`ScreenHeaderTitle` declares `heading()` semantics, so two screens gain a heading-jump target.** Only the library grid's header had it (audit A11Y-10); settings and the SyncPlay groups screen had none at all, which meant TalkBack's heading navigation had nowhere to land on either. Folding the three into one composable is what gives them the landing spot.
  7. **`AuthPanel`'s inner gap is 14dp, so the sign-in card tightens by 2dp** (DUP-9). The two copies had drifted — `AuthPanelInnerGap` (14dp, the m-panel spec's number) on the server-setup panel, `Dimens.SpaceLarge` (16dp) on the login card — while a comment on each said it matched the other. The spec's number wins.
- **String consolidation, precisely:** four new `:core:ui` names — `action_back`, `action_home`, `action_cancel`, `action_play` — seeded byte-identically from an existing module's 70 translated files (the DUP-7b precedent: a move of already-translated files, not new authoring). 22 module names deleted × 70 files = **1,540 string elements removed, 280 added**. `state_retry` was already in `:core:ui` and is the keeper for the `Retry` group, so nothing was added for it and three module copies went.
  - **Drift resolution — the only place a translation changed.** All four groups were byte-identical in all 70 files except two:
    - **`Retry` (bg, ta, tl):** `:core:ui`'s existing `state_retry` already held the majority spelling in each (bg "Опитай пак" 3-of-4; ta "மீண்டும் முயற்சி" 3-of-4; tl "Subukan muli" 3-of-4, and the sentence-case one). Keeping the incumbent meant **zero edits** to `:core:ui`'s values; the minority spellings (`offline_retry` in ta/tl, `detail_download_retry` in bg) were deleted with their files.
    - **`Play` (fr, kn):** seeded from `player_play`, which held the majority in both. **fr: `downloads_action_play` "Lire" → "Lecture"** (4-of-5, and the conventional French media-button noun). **kn: `player_syncplay_queue_play` and `downloads_action_play` "ಪ್ಲೇ ಮಾಡಿ" → "ಪ್ಲೇ"** (3-of-5; the bare label rather than the imperative, which is what a button label wants). These are the only wording changes any user sees.
  - **`detail_download_cancel` and `player_syncplay_queue_play` were folded in** although the audit's lists name neither: both are byte-identical to their group in all 70 locales, which is the evidence that no language distinguishes them from the plain label. `downloads_action_play` is folded in on the audit's own instruction despite being an a11y click label — the word is the same in every locale.
  - **Deliberately NOT consolidated,** per the audit's calibration list: `Downloaded`, `Movie`/`Series`/`Season`/`Episode`, `Waiting`/`Paused`. Also left alone: `:data:downloads`' `downloads_action_cancel` ("Cancel download", a notification action, and `data/*` is out of this wave's scope) and `downloads_cancel_all_dialog_dismiss` ("Keep", not a Cancel).
- **Reason:** ~1,600 translated strings where ~350 do the job is the headline, but the reason to do it is the drift underneath: the same button said "Опитай отново" on one screen and "Опитай пак" on another, and "Lire" on one and "Lecture" on the next, because each module had its own copy and nobody could see the other. The same is true structurally of the dialog chrome and the header — in both cases a comment in each file was doing the work a shared composable should do, and in both cases the comment had stopped being true.
- **Tests:** none weakened, deleted or changed in expectation. `:app:lintDebug` is the gate that matters here — `MissingTranslation` is an `error` in `config/lint/lint.xml`, so a name deleted from `values/` but left in a locale, or added to `values/` and missed in one of 69, fails the build. It is green.
- **Honest residue:** `ConfirmDialog` covers six of the ten dialogs; the other four keep `JellyboostAlertDialog`'s slots because their bodies are not a sentence (a checkbox, a text field, two sliders, a code display). That is the intended split rather than a shortfall — but it does mean the confirm/dismiss button *order* is settled in one place for six dialogs and repeated in four.

## 2026-08-08 — the detail screen has three layouts instead of two contradictory booleans, and the tablet gets its download progress back (audit UI-4, UI-6, UI-8, UI-9, UI-17)
- **Scope:** `feature/detail/ItemDetailScreen.kt` (`DetailLayout`, `detailLayoutFor`, `clampsOverview`; `isWideLayout` deleted), `feature/detail/ItemDetailHeader.kt` (`DownloadButton.labelled`, `typeEyebrow`, `ExpandableOverview`/`OverviewState`, `formatRating` deleted), `core/ui/component/JellyfinButtons.kt` (`GhostPillButton.progress`/`leadingIconTint`), `core/ui/component/MediaCardArtwork.kt` (`formatRatingBadge` promoted to public); `ItemDetailSizingTest.kt` rewritten, new `DetailRatingFormatTest.kt`.
- **Plan said:** `docs/PLAN.md` ("Screens" → ItemDetail) specifies what the page shows and that it adapts to tablet layouts; it names no breakpoints and does not say how many there are.
- **Done instead:**
  1. **One `DetailLayout` enum (COMPACT / MEDIUM / WIDE), derived once, replacing `isWide` and `compact`.** They were independent booleans read at two call sites from two different breakpoints (720dp+height, and 480dp). **Behaviour change: the 480–720dp band now clamps the overview.** That band — a small tablet in portrait, a large phone in landscape, a split-screen or freeform window — used to come out `isWide = false, compact = false` and so took the stacked header (right) while running the synopsis unclamped (wrong) on a viewport with no more room for one than a phone has. It now gets the tappable five-line clamp, which is `MEDIUM`. The second half is structural: `isWide = true, compact = true` was representable and had no defined rendering (`WideStage` silently drops `compact`); nothing produced it because 720 > 480, but nothing said so either. Three named cases cannot express it.
  2. **`DownloadButton` gains `labelled`, and the wide layout uses it** (UI-4). Wide drew a *static* `GhostPillButton` straight off `labelRes()` while compact drew the live state machine, so a tablet showed a frozen "Cancel" pill for the whole of a transfer the phone reported as a filling ring, and a finished download got none of the accent tint. The function's own KDoc claimed the ring for "the Download control" while only one of its two layouts had it. **This needed two new `:core:ui` parameters** rather than staying inside the feature: `GhostPillButton.progress` (the determinate sibling of the existing `loading` spinner — same slot, same size, a ring instead) and `leadingIconTint` (the `tint` `GlassIconButton` already has). Building the pill geometry a second time inside `:feature:detail` was the alternative, and it is worse.
  3. **`formatRating` deleted; `formatRatingBadge` promoted from `internal` to public** (UI-6). The header's copy hardcoded `Locale.US` while the cards on the same screen were locale-aware, so a German device drew `8.6` in the header beside `8,6` on every card, and `metaRowDescription` spoke the wrong separator to TalkBack. Promoting rather than re-exporting: a `typealias` or a wrapper would be a second name for one function, and `RatingBadgeFormatTest` already pins the behaviour.
  4. **The type eyebrow uppercases in the device locale and speaks in sentence case** (UI-9). `uppercase()` with no argument takes `Locale.getDefault()` — the system locale, not the one the resources resolved in — and maps `i` to `İ` in Turkish, against the project's own documented rule (`PlayerControls.kt`, `config/lint/lint.xml`, where the rule exists but is not gateable). Neither did it carry a `contentDescription`, so TalkBack spelled it "S-E-R-I-E-S". `typeEyebrow()` now returns a `TypeEyebrow(drawn, spoken)` pair, matching `TagPill`'s documented pattern.
  5. **`ExpandableOverview`'s two flags became one saveable object, and the layout write became idempotent** (UI-17). `expanded` was `rememberSaveable` and `overflowing` a plain `remember`, so a collapsed paragraph restored after process death was briefly *inert* — untappable until a layout pass re-measured it. They decide tappability together, so they now survive together as `OverviewState`. The `onTextLayout` write is additionally guarded on the value *changing*: the write runs inside layout under `animateContentSize`, and an unconditional assignment would queue a recomposition on every frame of the expand animation. It was guarded by `if (!expanded)` before; making the write itself idempotent is what keeps it guarded after the next edit.
- **Reason:** UI-8 is the one that matters — two booleans from two breakpoints is a state space with a hole in it and a contradiction in it, and both were real. The rest are the same shape at smaller scale: a KDoc claiming a behaviour one of two branches did not have (UI-4), a formatter duplicated and drifted onto the wrong locale (UI-6), a documented project rule not applied where it was written down (UI-9), and a state pair half-saved (UI-17).
- **Tests:** none weakened, deleted or changed in expectation. `ItemDetailSizingTest` keeps all five original viewport cases with the same expected banner heights — only the layout assertions change shape, from `isWideLayout(...) shouldBe false` to which of the three shapes it is — and gains three: the middle band at both edges and in landscape, the two cutoffs' inclusivity in both directions, and `clampsOverview` per case. New `DetailRatingFormatTest` (3 cases) pins the detail screen onto the shared formatter, including the German case the bug was visible in and the composed `metaRowDescription` sentence that TalkBack reads.
- **Honest residue:** phone landscape (~800×360dp) is now `MEDIUM` rather than the old `isWide = false, compact = false` pair. That is the same header it always had and the same banner fraction; what changes is that it clamps the overview, which is the intended fix. The `backdropHeight` function keeps its own `(maxWidth, maxHeight)` signature and its own `COMPACT_MAX_WIDTH` read rather than taking a `DetailLayout` — its portrait/landscape split is a different question from the header's, and threading the enum through it would couple two decisions that genuinely differ.

## 2026-08-08 — one Media3 listener, one chrome bundle, and the Play-services probe leaves the main thread (audit DUP-3, DUP-10, PERF-26 residue, PERF-20 residue)
- **Scope:** new `player/session/PlayerEventBridge.kt` (`playerEventListener`, `playerEventFlow`), `player/session/ExoPlayerHandle.kt`, `player/cast/CastPlayerHandle.kt`, `player/cast/CastAvailability.kt`; `app/AppActions.kt` (`AppChromeState`, `AppChromeActions`), `app/GlassTopNav.kt`, `app/AppScaffold.kt`, `app/MainActivity.kt` (KDoc only); `core/ui/theme/AppChromePadding.kt` (`ChromeAwarePadding` hoisted in), `feature/downloads/DownloadsScreen.kt`, `feature/search/SearchScreen.kt`, `DownloadsScreenTest.kt` (import only).
- **Plan said:** `docs/PLAN.md` gives `PlayerHandle` as the seam the ViewModel talks to and `:core:ui` as the home of shared UI infrastructure; it does not say how a Media3 listener is written, how many parameters a nav bar takes, or which thread a Play-services probe runs on.
- **Done instead:**
  1. **`playerEventListener(emit, forwardVideoSize, errorLogPrefix)` replaces two byte-identical 26-line anonymous listeners** (DUP-3). The one divergence — the Cast handle does not forward `VideoSizeChanged`, because the decoder is in the television and `CastPlayer` reports `VideoSize.UNKNOWN` — was documented in a KDoc and enforced by nothing, so a sixth event added to one copy would simply have been missing from the other. It is now `forwardVideoSize = false`: the same decision, stated as an argument the shared function has to honour. `playerEventFlow()` came with it, since both copies also declared the same `MutableSharedFlow` with the same `EVENT_BUFFER = 16` constant in two private companions.
  2. **`AppChromeState` / `AppChromeActions` replace six parameters forwarded verbatim through four signature levels** (DUP-10) — `AppScaffold` → `GlassTopNav` → `AppActions`, and `AppScaffold` → `AppActionCluster` → `AppActions`. **Two bundles rather than one six-field one**, deliberately: the two state values change as connectivity and group membership move, the four callbacks are fixed for the life of the scaffold, so splitting them is what lets the callbacks be `remember`ed once while the state flows. The `CardOverlayFacts` precedent this follows is a single bundle, so the split is the departure. Consequence: `AppScaffold` no longer constructs four fresh lambdas on every connectivity change.
  3. **PERF-26 is finished on the `:player` side.** `isGooglePlayServicesAvailable` — a binder round trip to another process — now runs on the same single-thread executor `CastContext.getSharedInstance` is handed, rather than inline on the main thread. A successful probe posts back to the main looper before continuing, because `getSharedInstance` builds a `CastContext` bound to the caller's looper and genuinely must be reached from Main. `MainActivity.startCastStack` **keeps its post**, and its KDoc is rewritten to say why: the probe is no longer what it defers, but the first touch of a `com.google.android.gms` class — the class loading, the singleton, the executor — still is. The two sides now describe the same arrangement, which is what the earlier entry's "the real fix lives in `:player`, which this wave does not touch" was owed.
  4. **`ChromeAwarePadding` hoisted to `:core:ui` beside `LocalAppChromePadding`,** deleting the identical `@Stable` copies the PERF-20 wave left in `:feature:downloads` and `:feature:search`. Both copies' KDocs said in prose that this was the obvious next step and that it was deliberately out of scope; the previous entry logged it as honest residue. `SnackbarBottomInset` is the third relative of the shape and stays where it is — it reads the same composition local, but it is a snackbar's *offset*, not a list's content padding.
- **Reason:** DUP-3 and DUP-10 are the same failure in two places — a thing that travels together being spelled out at every stop, so that adding to it means editing every stop and forgetting one is silent. PERF-26 and the `ChromeAwarePadding` hoist are both explicitly-logged residue from earlier waves in this audit's remediation, and closing them is cheaper than carrying them.
- **Tests:** none weakened, deleted or changed in expectation. `DownloadsScreenTest`'s four `ChromeAwarePadding` cases now exercise the `:core:ui` class through a one-line import change and assert exactly what they asserted before — which is the useful property, since it is the same class. No new test for `playerEventListener`: it is a pure translation table whose only branch (`forwardVideoSize`) is asserted by the type system at both call sites, and Media3's `Player.Listener` cannot be driven off a device. No new test for the bundles: they are value types with no logic.
- **Honest residue:** `CastAvailability.initialize` now posts through a raw `Handler(Looper.getMainLooper())` rather than a coroutine dispatcher, because the class has no scope injected and adding one for a single post would be a wider change than the fix. Device verification is owed for the cast path: the probe → post → `getSharedInstance` sequence is three thread hops where there was one, and only a real device with Play services exercises it.

## 2026-08-05 — M13 Music milestone approved (beyond plan v1 scope)
- **Scope:** new milestone M13 in `docs/PLAN.md`; future module `:feature:music`; future
  packages `player/.../music/` and `data/.../music/`; music additions to `ItemType`,
  `JellyfinItem`, `CollectionKind`, `ItemEntity` (DB v9), `Routes`, the download
  planner/enqueuer, and an `:app`-chrome mini-player. Detailed phase plan:
  `docs/notes/music-m13-plan.md` (M13 summary appended to `docs/PLAN.md`).
- **Plan said:** "**v1 scope:** Movies & TV shows only. Extras: Quick Connect login.
  NOT v1 (don't preclude): music, live TV, Chromecast, multi-server UI, transcoded
  downloads, Android TV." Music was explicitly deferred with a don't-preclude note; no
  milestone owned it.
- **Done instead:** user-approved (AskUserQuestion, 2026-08-05) addition of
  **M13 — Music** as a post-M12 milestone: artist/album/playlist browsing, background
  playback with notification/lock-screen controls, local queue with shuffle/repeat, music
  search, offline music downloads, Instant Mix, synced lyrics. Playlist *editing* out
  (view-only); Android Auto out but designed-for (MediaLibraryService-compatible session
  layer); music libraries surface as library tiles, no dedicated bottom-nav tab (user
  decision). Only this governance entry + PLAN/STATUS/plan-note docs land now.
- **Reason:** user request ("plan a full featured music integration, to allow using it
  like Spotify or YouTube Music"). The infrastructure M5–M12 built (MediaSessionService
  with working background playback, audio-capable device profiles, type-agnostic
  reporting, file-type-agnostic downloads) makes music an extension, not a rework.
- **Key pre-logged design decisions** (recorded now so implementation divergences are
  measurable against them):
  1. *Queue is ExoPlayer's native playlist, orchestrated by a `@Singleton`
     `MusicPlaybackController`* on its own scope (SyncPlayController precedent) — the
     MediaSession then derives notification/lock-screen prev/next from real playlist
     commands, and the session timeline stays MediaLibraryService/Android-Auto-shaped.
     `PlayerHandle` is untouched (a queue there means three implementations and drags
     Cast into scope); a new internal `MusicPlayerPort` seam over the shared
     `ExoPlayerHandle` adds playlist ops + a `MediaItemTransition` event.
  2. *Streaming via `/Audio/{id}/universal`, resolved locally by a pure
     `MusicStreamResolver`* — deterministic URLs let a whole album load as one
     `setMediaItems` without N PlaybackInfo round-trips, and the server's audio
     transcode comes back as HLS, sidestepping the video resolver's HLS-only
     `transcodeTarget()` gate and the mp3/HTTP audio TranscodingProfile.
     ARCHITECTURE.md's "/Videos not /Audio" rule concerned `audioStreamIndex` on
     multi-stream video sidecars; a music track has one audio stream.
  3. *Video ⇄ music share the one process-wide player through an explicit
     `PlaybackHandover` arbiter* — invariant: exactly one stop report per session,
     issued by the owner at handover, before the new owner prepares (M12
     coordinator-invariant precedent, unit-tested the same way). The music queue
     survives interruption as a paused snapshot.
  4. *Data model extends `JellyfinItem`/`ItemEntity`; no parallel music model* — the
     "UI never sees DTO/Entity, online and offline produce identical domain models"
     contract stays intact. DB v9 adds two nullable indexed query columns
     (`albumId`, `albumArtistId`); track/disc numbers reuse
     `indexNumber`/`parentIndexNumber`.
  5. *Music downloads are originals-only* — no `DownloadQuality` for audio (the
     machinery is video-bitrate-shaped and audio files are small); album art is the
     one extra file; audio transcode downloads are an explicit deferred item.
  6. *SyncPlay ⊕ music mutually exclusive; music never casts in M13* (plays locally;
     `CastDeviceProfile` is video-only) — both refusals surfaced with messages,
     casting music recorded as deferred.
  7. *Reporting reuses `PlaybackReporter`* — the hard-coded `repeatMode`/
     `playbackOrder` become defaulted parameters (video path and its tests compile
     unchanged) plus a light `MusicReportTarget` path with per-track start/stop on
     queue transitions and the same local user-data write-through.

## 2026-08-05 — Online/OfflineJellyfinRepository carry a justified `TooManyFunctions` suppression
- **Scope:** `data/src/main/kotlin/dev/jellyboost/data/OnlineJellyfinRepository.kt`,
  `data/src/main/kotlin/dev/jellyboost/data/OfflineJellyfinRepository.kt`.
- **Plan said:** nothing directly; `config/detekt/detekt.yml`'s own comment already anticipates
  this ("Repositories and DAOs legitimately grow large") but pins `thresholdInClasses: 20`.
- **Done instead:** M13 Phase 2 added the four music repository members
  (`getAlbumTracks`/`getArtistAlbums`/`getArtistTopTracks`/`getPlaylistItems`,
  docs/notes/music-m13-plan.md item 8) to `JellyfinRepository`, taking `OnlineJellyfinRepository`
  from 17 to 21 members and `OfflineJellyfinRepository` from 19 to 23 — both past the 20-function
  ceiling. Rather than raise the global threshold (which would weaken the gate for every class in
  the tree, not just these two), each class now carries a targeted `@Suppress("TooManyFunctions")`
  with an in-code rationale, mirroring `PlayerViewModel`'s `LargeClass` precedent (2026-08-03).
  `DelegatingJellyfinRepository` grew by the same four members but stayed under the threshold, and
  the `JellyfinRepository` interface itself (17 members) is still well under
  `thresholdInInterfaces: 20`, so neither needed a suppression.
- **Reason:** one member per interface method is not incidental bloat — it is the shape a
  `JellyfinRepository` implementation is required to have, and it grows in lockstep with the
  interface by construction. Splitting either class would mean two repositories jointly
  implementing one interface, the parallel-model shape decision 5 (docs/PLAN.md) already rules out
  for the domain layer for a stronger reason (online/offline parity); doing it here to dodge a
  lint threshold would be the same mistake for a weaker one. Revisit if either class grows again
  for an unrelated reason.

## 2026-08-06 — M13 Phase 3: seven implementation-time decisions on the music queue core
- **Scope:** `core/common/.../music/MusicController.kt`, `core/common/.../model/JellyfinItem.kt`,
  `player/.../music/*`, `player/.../api/AudioStreamUrlFactory.kt` (+`Sdk…`),
  `player/.../session/PlaybackHandover.kt`, `player/.../session/PlaybackService.kt`,
  `player/.../report/PlaybackReporter.kt`, `app/.../MusicPlaybackViewModel.kt`.
- **Plan said:** `docs/notes/music-m13-plan.md`, key decisions 1–4, 7, 9 and the Phase 3 section.
- **Done instead:** seven deviations from the letter of the plan, each small.
  1. **`AudioStreamUrlFactory` is its own seam**, not `StreamUrlFactory.audioUniversalUrl(...)`.
     `StreamUrlFactory` is implemented by three *anonymous test doubles* in existing player tests;
     an abstract member on it would force an edit to three files the Phase 3 regression gate
     ("every existing player test passes unchanged") exists to keep untouched. The split is also
     honest on its own terms: every other method on that interface names a `/Videos` endpoint.
  2. **`MusicQueueSpecFactory` produces a pure `MusicQueueEntry`, not a Media3 `MediaItem`**; the
     conversion lives in `ExoMusicPlayerAdapter`. Exactly the `PlaybackMediaItemSpec` →
     `session/MediaItems.kt` split the video path already makes, and what lets the queue's
     notification metadata be asserted in a plain JVM test instead of on a device.
  3. **`JellyfinItem` gains `container: String?`** (populated by `ItemMapper` from `dto.container`
     falling back to `mediaSources[0].container`). The universal endpoint answers with bytes rather
     than with a description of what it decided, so this is the only fact the client has to infer
     the reported `PlayMethod` without a `PlaybackInfo` round trip per track. An unknown container
     is reported as direct play: the direct set covers essentially every container a music library
     holds, so a missing field is far likelier than an exotic codec.
  4. **The queue running out leaves the state `Active` and paused on the last track**, not `Idle`.
     Spotify-shaped, and it is what leaves the Phase 4 mini-player something to press play on; only
     `stop()` returns to `Idle`. Play on an exhausted queue restarts it from the top, mirroring
     Media3's own play-button handling for an ended player.
  5. **Shuffle is a parameter of `play(queue, startIndex, shuffled)`**, not `play` followed by
     `setShuffle(true)`: the two-step version starts the first track in queue order and only then
     reshuffles, so a "Shuffle" button would play the album's opening track every single time.
  6. **Refusals and failures are a `Flow<MusicMessage>` on `MusicController`** rather than a
     boolean alone (`play` returns both). A refusal is a one-shot fact about an attempt, not state,
     and the screen that asked is often gone by the time the answer arrives — so it is collected at
     `AppScaffold`'s level into the existing chrome snackbar, alongside `SyncPlayLaunchEffect`.
  7. **The Media3 1.9.0 custom layout was kept, not dropped.** The plan pre-authorised dropping
     shuffle/repeat to in-app only if 1.9.0's notification turned out hostile. Read against the
     `media3-session` 1.9.0 artifact it is not: `MediaSession.setMediaButtonPreferences` exists,
     `DefaultMediaNotificationProvider.getMediaButtons(session, playerCommands,
     mediaButtonPreferences, showPauseButton)` consumes it, and `CommandButton` ships
     `ICON_SHUFFLE_ON/OFF` and `ICON_REPEAT_OFF/ALL/ONE`, so no drawable of ours is involved. The
     buttons carry **custom session commands** rather than `COMMAND_SET_SHUFFLE_MODE`/
     `COMMAND_SET_REPEAT_MODE` on purpose: a player command would flip the mode behind the
     controller's back, so `PlaybackOrder.SHUFFLE` would never reach the server and the queue state
     the mini-player draws would go stale. Whether the system actually renders both buttons is
     still a device-verification item.
- **Reason:** each is the smallest change that keeps an existing invariant true — the regression
  gate (1), off-device testability (2, 3), the plan's own "no round trip per track" property (3),
  music-player convention (4, 5), the M12 message-surface precedent (6), and one-owner-of-the-mode
  (7). Two further notes for the record: `ExoPlayerHandle.startPlaybackService()`/
  `stopPlaybackService()` became `internal` (from private) rather than being duplicated — the music
  adapter needs the *same* best-effort API 26 background-start handling — and
  `PlaybackSessionController` gained a defaulted `PlaybackHandover` plus a non-suspending
  `endVideoSession()` called from `PlayerViewModel.releaseSession()`, without which video's
  relinquish would stay armed and re-report a stop for a session closed hours earlier.

## 2026-08-06 — M13 Phase 4: NowPlaying, mini-player and Continue Listening — nine implementation-time decisions
- **Scope:** `core/common/.../music/MusicController.kt`, `core/common/.../Routes.kt`,
  `core/common/.../model/HomeSectionType.kt`, `player/.../music/MusicPlaybackController.kt`,
  `feature/music/.../nowplaying/*`, `feature/music/.../AlbumDetailScreen.kt`, `app/.../MiniPlayer.kt`,
  `app/.../AppScaffold.kt`, `app/.../AppChrome.kt`, `app/.../MusicPlaybackViewModel.kt`,
  `data/.../JellyfinRepository.kt` (+`Online`/`Offline`/`Delegating`), `core/database/.../ItemDao.kt`,
  `feature/home/.../HomeUiState.kt`, `HomeViewModel.kt`, `HomeScreen.kt`, `config/detekt/detekt.yml`.
- **Plan said:** `docs/notes/music-m13-plan.md`, Phase 4 section + key decisions 2, 6, 12, and the
  Phase 4 prompt (worktree `music-m13`).
- **Done instead:** nine deviations from the letter of the spec, each small.
  1. **`MusicController.play` gained a fourth parameter, `startPositionMs: Long = 0L`**, defaulted
     so every existing call site (album/artist/playlist play and shuffle) is untouched. Wired
     through `MusicPlaybackController.startQueue` into the `MusicPlayerPort.setQueue` parameter of
     the same name, which Phase 3 had already built but always called with a hardcoded `0L` — the
     prompt's own hint ("the port's `setQueue(startPositionMs)` which already exists"). Home's
     Continue Listening resume is the one caller that passes anything but the default.
  2. **`QueueSheet` does not resolve its own ViewModel**, unlike its model `SyncPlayQueueSheet`
     (`:player`). It is drawn from inside `NowPlayingScreen`, which already collects everything the
     sheet needs from `NowPlayingViewModel` — a second collector of the same `@Singleton`
     `MusicController.state` would be redundant. `SyncPlayQueueSheet` resolves its own because it is
     opened from the solo `PlayerScreen`, which has no other access to the group queue.
  3. **The queue sheet reorders with up/down buttons, not drag.** No drag-to-reorder pattern exists
     anywhere in this codebase (searched: no `detectDragGestures`/reorderable usage); `SyncPlayQueueSheet`
     — the one sibling queue sheet — uses the same up/down-button shape for its own (server-round-trip)
     reasons. Mirrored rather than inventing a new interaction pattern for one sheet; a real drag is a
     fair follow-up once a second call site wants it.
  4. **`NowPlayingScreen` has no `onHome` callback and no rendered overflow button**, unlike its
     sibling detail screens (Album/Artist/Playlist all take `onBack` *and* `onHome`). The prompt's
     own nav-wiring line names only "artist nav, back". Overflow is reserved layout-wise for Phase 6's
     Instant Mix/lyrics actions but not drawn: a button with nothing to do yet is a worse a11y
     surface than no button.
  5. **`MiniPlayer` is shown on top-level destinations only** (`isTopLevel`, the same gate
     `GlassBottomNav`/`GlassTopNav` use), not on every screen the literal "not Player or NowPlaying"
     visibility rule would allow. Two reasons: the Phase 4 DoD text itself says "docked above the
     bottom nav on every *tab*", and `LocalAppChromePadding` — which the bar's height folds into — is
     documented as consumed by top-level screens only; showing the bar on a pushed screen
     (`ItemDetail`, `Settings`, an album page) would float it over content with no reserved
     clearance, unlike every other piece of this chrome. The pure predicate (`showsMiniPlayer` in
     `AppChrome.kt`) still implements the literal state+route rule and is unit-tested standalone;
     `isTopLevel` is a separate `&&` at the one call site in `AppScaffold`.
  6. **Offline Continue Listening is a new DAO query (`ItemDao.resumeDownloadedAudio`), not a
     widened `resumeDownloaded`.** That method already answers "every downloaded item with a resume
     position" with no type filter at all (there was only ever one resumable kind before M13), and
     several `OfflineJellyfinRepositoryTest` cases pin its exact signature; widening it to accept a
     type list would be a needless breaking change to a query that already works for video. Recorded
     gap, not fixed here: because `resumeDownloaded` has no type filter, an offline audio track that
     now (Phase 3 onward) writes a resume position could in principle surface in the *video* Continue
     Watching row too. Worth a follow-up narrowing pass; out of this phase's scope (it would touch a
     query used only by the video row, with its own pinned tests).
  7. **Fixed a Phase 3 gap while in the file:** `AlbumDetailScreen`'s Play/Shuffle buttons were
     still `enabled = false` with a "Playback is coming in a future update" caption and a stale KDoc
     ("no queue to hand them to until M13 Phase 3 builds `MusicController`"), even though
     `JellyfinNavHost` has wired `onPlay = music::play` / `onShuffle = music::shuffle` to a working
     queue since Phase 3 landed. Flipped both buttons to enabled, removed the dead caption/string/
     style, and corrected the KDoc — the one piece of this phase not in the Phase 4 spec's own file
     list, but directly adjacent (the album screen is the primary way a queue starts) and it was
     blocking manual verification of the mini-player/NowPlaying flow from the album page.
  8. **`HomeScreen.kt` carries a justified `@file:Suppress("TooManyFunctions")`.** Its
     per-section `LazyListScope` extension functions (`resumeRow`, `nextUpRow`, `latestRows`,
     Phase 4's new `resumeAudioRow`, …) are not `@Composable` themselves — the rule's
     `ignoreAnnotatedFunctions: ['Composable']` doesn't reach them — and legitimately accumulate
     one per home-screen section. Implemented as a targeted file-level suppression with an
     in-code rationale rather than raising the global `thresholdInFiles` (initially 15, reverted
     by orchestrator review): the PlayerViewModel `LargeClass` precedent (2026-08-03) — a global
     threshold change loosens the gate for every file in the tree; a suppression names its reason
     where it applies.
  9. **New M13 Phase 4 strings (`:app`, `:feature:music`, `:feature:home`) are English-only**
     (default `values/` only), matching the gap every earlier M13 string already has (Phase 2/3's
     `:feature:music` and `:app` `music_*` strings) — a recorded, pre-existing gap this phase did not
     widen or narrow.
- **Reason:** each is the smallest change that keeps an existing invariant true or avoids inventing
  a new one — additive interface change (1), no redundant state collector (2), no new interaction
  pattern for one sheet (3), following the prompt's own literal callback list (4), the DoD's own
  wording plus `LocalAppChromePadding`'s documented scope (5), not breaking a pinned video-row query
  (6), a directly-adjacent bug found while editing the same file (7), the same "legitimately grows
  large" precedent already applied to repositories (8), and consistency with the milestone's existing
  localization gap rather than a one-off fix (9).

## 2026-08-06 — M13 Phase 5: music downloads — offline playlists deferred, and six smaller implementation decisions
- **Scope:** `data/downloads/.../DownloadApi.kt`, `impl/DownloadEnqueuer.kt`, `impl/DownloadDeleter.kt`,
  `plan/DownloadFilePlanner.kt`, `plan/DownloadUrlFactory.kt`, `plan/DownloadPaths.kt`,
  `DownloadedMetadataRefresher.kt`, `model/DownloadItem.kt`, `core/database/.../ItemDao.kt`,
  `core/database/.../entities/ItemEntity.kt`, `core/database/.../entities/DownloadEntity.kt`,
  `data/.../JellyfinRepository.kt`, `data/.../OfflineJellyfinRepository.kt`,
  `feature/downloads/.../DownloadsUiState.kt`, `feature/music/.../AlbumDetail*`, `ArtistDetail*`,
  `PlaylistDetail*`.
- **Plan said:** `docs/notes/music-m13-plan.md`, Phase 5 section + key decision 10, and the Phase 5
  prompt (worktree `music-m13`).
- **Done instead:**
  1. **Offline playlist membership is deferred, not built.** The plan's Phase 5 line says "offline
     repository music members over the new DAO queries", and `OfflineJellyfinRepository.getPlaylistItems`'
     KDoc promised that "M13 Phase 5 gives playlists their own offline model". It does not. An honest
     offline playlist needs a real membership table (playlist id, item id, ordinal) and therefore
     schema v10 plus a sync path that keeps it current — and nothing in the M13 DoD asks for it: the
     offline walk it specifies is artist → album → tracks, and a playlist *download* is fully
     supported (it expands to its audio members, which land under their own albums). The method stays
     `AppResult.Success(emptyList())`, its KDoc now points at the deferred item instead of at this
     phase, and "offline playlist membership" is recorded in the plan note's deferred list. No hacky
     substitute was invented: "every downloaded track that was ever in some playlist" is not a
     playlist, and presenting it as one would be worse than an empty screen.
  2. **A playlist download does not cache the playlist row itself.** Every other container expansion
     upserts its container as `ItemSource.DOWNLOAD` (M7's series/season precedent, which M13's album
     and artist follow). A `PLAYLIST` row would be the one whose offline detail page can never have
     contents, per (1) — so `DownloadEnqueuer` writes the tracks and their album/artist parents and
     skips the container. It is the only kind treated that way, and the branch says so.
  3. **A track's album goes in the download row's `seriesName` column.** The Downloads screen groups
     finished rows by that column (`DownloadItem.seriesKey`), whose meaning was always "the heading
     these rows belong under" rather than literally a series. Reusing it gives albums the same
     grouping episodes have, with no schema change and no second grouping rule; the column's KDoc and
     `seriesKey`'s now name both cases. **Albums are the top grouping** — artists do not nest above
     them: the tab is a flat list of one-level groups, and a second level would be a new row kind, a
     new expansion state and a new empty case for a screen whose job is "what is on this device and
     how big is it".
  4. **Album art is planned per track, not once per album.** Key decision 10 says "one album-art
     image"; the file plan's unit is the *item directory*, which is also the unit of the delete
     cascade and of the storage accounting, so a single file shared by twenty tracks would live in
     one track's directory and vanish when that track was deleted. Each track therefore plans one
     `primary.webp` fetched from the **album's** id and `albumPrimaryImageTag` (so it is the cover,
     not a per-track image), at the existing 480 px cap — a few tens of kilobytes against a track's
     own megabytes.
  5. **A track gets its own directory-name form**, `AlbumArtist - Album - 04 - Title`, mirroring the
     episode form. The plan specifies none, and the default (`Name (Year)`) is not merely ugly for
     music but *unsafe*: a track has no `productionYear`, so two albums' *Intro* would share one
     directory, share one `primary.webp`, and have either's delete take the other's files.
  6. **`ItemParentRefs` gained `albumId`/`albumArtistId`** (projection only — both columns have
     existed since v9, so no schema change). Without them the delete cascade's orphan prune drops the
     album and artist rows of *surviving* downloaded tracks and the offline artist → album → tracks
     walk dead-ends. It is the music equivalent of the rule the prune already applies to series and
     season, and it makes both of the DoD's delete cases fall out with no per-kind code.
  7. **`AlbumDetailScreen` gained a Download control**, and `ArtistDetail`/`PlaylistDetail` gained the
     `observeStates()` wiring their badges needed. The plan's Phase 2 line lists "play/shuffle/download"
     on the album screen but Phase 2 shipped only the first two, which left Phase 5's whole pipeline
     unreachable from the UI. The control is deliberately **download-only**: removal keeps going
     through the Downloads screen, which already has the confirmed delete, rather than growing this
     screen a confirmation dialog of its own.
- **Reason:** (1) and (2) refuse to invent an offline model the milestone does not need and cannot
  fill honestly; (3), (4) and (6) reuse mechanisms that already mean the right thing instead of
  adding parallel ones; (5) fixes a real collision the default naming would cause for music; (7) is
  the smallest change that makes the phase verifiable on a device at all.
- **Owed:** `/Items/{id}/Download` has **not** been verified against a real server for an audio item —
  the dev server was unreachable from this machine for the whole phase (HTTP 000, connect timeout).
  The fallback the plan asked for is implemented (`DownloadUrlFactory.staticAudioUrl`,
  `/Audio/{id}/stream?static=true`, reached by the queue's existing `403` re-plan), but the primary
  path is unproven. Recorded in STATUS.md's owed-DoD list.

## 2026-08-06 — M13 Phase 6: Instant Mix + lyrics — five implementation-time decisions
- **Scope:** `data/.../music/MusicApi.kt`, `SdkMusicApi.kt` (new), `data/.../mapper/LyricsMapper.kt`
  (new), `data/.../JellyfinRepository.kt` (+3 impls), `data/.../di/DataModule.kt`,
  `core/common/.../music/MusicController.kt` (+`Lyrics.kt`), `app/.../MusicPlaybackViewModel.kt`,
  `app/.../AppScaffold.kt`, `app/.../JellyfinNavHost.kt`, `feature/music/AlbumDetailScreen.kt`,
  `ArtistDetailScreen.kt`, `feature/music/nowplaying/NowPlayingScreen.kt`,
  `NowPlayingViewModel.kt`, `NowPlayingUiState.kt`, `LyricsPane.kt` (new).
- **Plan said:** `docs/notes/music-m13-plan.md`, Phase 6 section + key decisions 8 and 11.
- **Done instead:**
  1. **`LyricDto` shape, verified against the SDK 1.8.12 model jar (`javap`), not assumed.**
     `metadata: LyricMetadata` is non-null (`checkNotNullParameter` in the constructor bytecode);
     `metadata.isSynced: Boolean?` and each `LyricLine.start: Long?` are the nullable fields the
     plan expected. Mapping (`LyricsMapper.kt`): `isSynced = metadata.isSynced ?: lines.any {
     it.startTicks != null }` — the metadata flag is trusted first, and only when the source left
     it unset does sync get inferred from the lines themselves.
  2. **Instant Mix uses the generic `getInstantMixFromItem` for every seed kind** (album, artist,
     track), per the plan's own steer — the server dispatches on the seed's own kind, so one call
     shape covers "Start radio" from all three surfaces rather than three endpoint variants.
  3. **Offline refusal reuses `AppError.Network()`, not a new `AppError.Offline` case.** The plan's
     prose (key decision 8) named "AppError.Offline" descriptively, but no such variant exists in
     the taxonomy (`core/common/AppError.kt`) and the codebase already has an idiom for exactly this
     situation — `PlaybackSourceResolver.resolve()` answers `AppError.Network()` when a track has
     no downloaded copy and no connection either ("no network, no offline substitute"). `getInstantMix`
     and `getLyrics` match that idiom instead of introducing a parallel one for two call sites.
  4. **"Start radio" is wired through `MusicPlaybackViewModel` (`:app`), not by injecting
     `MusicController` into `AlbumDetailViewModel`/`ArtistDetailViewModel`.** The plan's decision 2
     KDoc explains why browse ViewModels go through that indirection for `play`/`shuffle` rather
     than each repeating the same lines — Instant Mix needs an async repository fetch *before* the
     controller call, which is more than "the same two lines," but the existing indirection already
     had everywhere it needed to reach: a `startRadio(item)` method there fetches the mix and calls
     `MusicController.play(mix)` itself. `AlbumDetailScreen`/`ArtistDetailScreen` gained an
     `onStartRadio: (JellyfinItem) -> Unit` parameter wired to `music::startRadio` in
     `JellyfinNavHost`, exactly like `onPlay`/`onShuffle`. A failed or empty mix surfaces as a new
     `MusicMessage.RadioFailed(itemName)`, merged into the same `messages` flow the chrome's
     existing `MusicMessageEffect` snackbar already collects — no second message channel.
  5. **`TrackRow` gained no overflow affordance.** The prompt's scope note said to add a "Start
     radio" action to `TrackRow`'s overflow only if one already existed; it does not (only a
     favourite-heart `IconButton`), so none was invented. Per-track radio is reachable from
     NowPlaying's own "Start radio" button once the track is playing.
  6. **Two more justified quality suppressions, same shape as 2026-08-05's.** `JellyfinRepository`
     itself (the interface, not just its three implementations) crossed detekt's `TooManyFunctions`
     threshold once `getInstantMix`/`getLyrics` joined it, and `OfflineJellyfinRepositoryTest`
     crossed `LargeClass` once their offline-refusal tests joined it. Both get the same
     `@Suppress` + inline comment the sibling classes already carry, not a split — the interface
     *is* the repository's whole surface, and the test class is one repository's own members
     (the `HomeViewModelTest`/`SyncPlayControllerTest` precedent, not `ItemDetailViewModelTest`'s
     split by distinct collaborator).
- **Reason:** (1) removes guesswork from a DTO the plan itself flagged as unverified; (2)–(6) each
  reuse an existing mechanism (the error taxonomy, the browse-screen indirection, the snackbar
  channel) rather than adding a parallel one for two or three new call sites.
- **Verified, not owed:** `assembleRelease` is green with **no new R8 keep rule** — `LyricDto` rides
  the same `kotlinx.serialization` keep rules every other SDK model does, and neither `MusicApi`
  wrapper is reflectively instantiated.

## 2026-08-09 — M13 review fix wave
- **Scope:** `:player` (music controller/adapter/port/resolver, session controller, handover,
  service, session callback), `:core:common` (`MusicPlaybackState.Active`), `:data`
  (`OnlineJellyfinRepository.getPlaylistItems`), `:data:downloads` (`DownloadPaths`),
  `:feature:music` (two lazy-key sites), `:feature:downloads` + `:app` (Downloads audio routing).
- **Plan said:** M13 as designed in `docs/notes/music-m13-plan.md`; this entry records the fixes
  for the 15 CONFIRMED findings of the max-effort M13 code review, plus the handful of contract
  decisions they forced.
- **Done instead (per finding):**
  1. *Video relinquish touched ExoPlayer off-main.* Contract decision: **the handover arbiter
     never dictates a thread; every relinquish closure owns its own marshalling** (KDoc'd on
     `PlaybackHandover`). Video's closure in `PlaybackSessionController.open` now hops snapshot
     and stop onto an injected `@MainDispatcher` with the stop report between them (ordering
     preserved); music's closure already marshalled via `onPlayer`.
  2. *Universal audio URL conflated the direct-play ceiling with transcode quality, and HLS
     transcodes had no mime type.* `maxStreamingBitrate` is now the 120 Mbps direct-play ceiling
     (the video path's number; jellyfin-web/Finamp semantics — this also keeps the container-based
     PlayMethod inference sound), the new `audioBitRate=384_000` carries transcode quality
     (verified against SDK 1.8.12's builder), and a TRANSCODE queue entry sets
     `MimeTypes.APPLICATION_M3U8` on its `MediaItem`; direct-play/file URIs stay content-sniffed.
  3. *Duplicate lazy keys when a playlist repeats a track.* Position-qualified keys
     (`"$index:$id"`) in `PlaylistDetailScreen` and `QueueSheet`, with comments naming the shared
     convention (composition keys are not unit-testable; no helper invented for two sites).
  4. *Downloads tab pushed `Routes.Player` for audio.* `DownloadsScreen.onPlay` now carries the
     cached `JellyfinItem`; the nav host routes AUDIO to `MusicPlaybackViewModel.playDownloadedAudio`,
     which plays the downloaded album context (delegating repo → offline `albumId` column) starting
     at the tapped track and resume position, degrading to a single-item queue when the track has
     no album or the fetch fails. Wiped-cache rows (item null) keep the video route — type unknowable.
  5. *Music claim survived `ExoPlayerHandle.release()`+rebuild; playback bricked.* The adapter
     tracks the claimed `Player` instance and treats an identity change as unclaimed (full re-claim
     on next `setQueue`); `MusicPortSnapshot` gained `mediaItemCount`, and the controller's resume
     re-prepares from its own state when the port reports an empty playlist while `Active`.
  6. *Post-error resume no-oped (ExoPlayer parks in IDLE).* New port verb `retryPrepare()`
     (`prepare()` — Media3's own retry, keeping playlist and position); resume and skips route
     through it after an error, and resume re-opens the session the error handler closed.
  7. *`release()` emitted a synchronous ItemTransition echo.* Fixed at both ends: the adapter
     detaches its listener **before** `stop()`/`clearMediaItems()`, and the controller ignores
     transitions while `relinquished` (defence in depth for echoes buffered across the handover's
     suspension).
  8. *Parked queue's shuffle/repeat buttons stamped the film's notification.*
     `MusicPlaybackState.Active` gained `parked` (set while video holds the player);
     `buttonsFor(parked)` is empty — the mini-player deliberately still shows the parked queue as
     the resume affordance — and the service collector is `distinctUntilChanged` on the derived
     button list, ending a notification re-stamp per position tick.
  9. *`relinquishToOther` raced queued session commands.* It now completes on the session
     dispatcher (`withContext` onto the scope's interceptor), setting `relinquished = true` as its
     first act there, so queued commands serialise behind the park and hit the guard.
  10. *Removing the playing entry orphaned session bookkeeping.* `removeAt` closes the open
      session (stopped, current position) and nulls `openIndex` before the port removal, so
      Media3's slide-in transition opens the next track's session instead of being swallowed.
  11. *`moveItem` re-derived `openIndex` by playSessionId — null for downloads, matching entry 0.*
      Replaced with pure index displacement arithmetic (same shape as `removeAt`'s shift).
  12. *`trackCode` dropped the disc; same-title tracks collided.* Disc-qualified code (`2-04`)
      when the server names a disc, bare `%02d` kept when `parentIndexNumber` is null; albumless
      **and** artistless tracks take the id-suffixed form the empty-name fallback already used.
      Existing test pinning the bare-title albumless directory was updated — the old name *was*
      the collision (governance note in the fix report); the same-title-different-album test is
      untouched and still passes.
  13. *`getPlaylistItems` fed non-audio members into the audio-only pipeline.* Online
      implementation filters to `BaseItemKind.AUDIO`, matching `SdkDownloadApi.getPlaylistTrackIds`;
      view-only music app, so a playlist's video members are out of M13 scope (KDoc'd).
  14. *SyncPlay guard bypassed by resume paths.* `reclaimAndResume` and the paused-resume branch
      of `togglePlayPause` now refuse with `RefusedInSyncPlayGroup`, like `play()` always did.
  15. *`DEFAULT_PLAYER_COMMANDS` granted external controllers `COMMAND_SET_SHUFFLE_MODE`/
      `COMMAND_SET_REPEAT_MODE`, bypassing the controller.* Both stripped in `onConnect`; the
      modes are owned by `MusicController` and the notification buttons already ride custom
      session commands. External shuffle (Assistant, AVRCP) lands as a no-op — accepted until the
      Android Auto follow-up routes it through the controller.
- **Reason:** every change either restores a plan invariant (exactly one stop report per session,
  main-thread player access, one owner of shuffle/repeat, audio-only music pipeline) or closes a
  correctness hole the review confirmed; deviations from the reviewer's sketch are noted inline
  above (none are material).

## 2026-08-15 — M13 lands on the rewritten main: DB v10, and the post-audit detekt gate
- **Scope:** the whole `worktree-music-m13` branch, rebased (10 commits) onto post-audit `main`; `DatabaseConstants`/`JellyfinDatabase` (v9 → v10), schema export `10.json`; targeted `@Suppress` on `MusicPlaybackController`/`PlaybackSessionController` (`LongParameterList`) and `ItemDao` (`TooManyFunctions`); composable extractions in `MiniPlayer`, `TrackRow`, `QueueSheet`, `NowPlayingScreen`, `AlbumDetailScreen`, `SearchScreen`; music-doc references updated to v10.
- **Plan said:** the approved M13 plan (entry 2026-08-05 above) pre-logged the music query columns as **DB v9** with `@AutoMigration(8, 9)`, and the branch was written against a pre-audit `main` whose detekt config still carried the M0 relaxations.
- **Done instead:** the columns land as **DB v10** by `@AutoMigration(9, 10)` — the 2026-08-08 performance audit consumed v9 for its index-only migration while M13 was in flight, so the music migration renumbers; nothing else about the design changes. The rebase also brought M13 under the 2026-08-07 tightened detekt config: the two M13 constructors that grew past six collaborators carry commented `@Suppress("LongParameterList")` (the PlayerViewModel 2026-08-03 precedent), `ItemDao` at 21 queries carries the DAO-shaped `TooManyFunctions` suppression `OnlineJellyfinRepository` already logs, `startQueue` merges its two `QueueUnavailable` guards (same messages, one fewer return), and five >60-line composables are decomposed into private helpers rather than suppressed, matching the config comment's own remedy. Merge-time conflict resolutions consistently kept `main`'s audit refactors (`:core:ui` card content types, `facetKeysBySource`, `JellyboostSnackbarHost`, id-typed delete callbacks) with M13's additions rebuilt on top of them.
- **Reason:** two histories advanced independently — main through the audit remediation and the 2026-08-08 history rewrite, M13 in its worktree — and the branch predates both. Renumbering the migration is the only correct reconciliation (two migrations cannot share a version), and the gate fallout is resolved the way the tightened config says to: targeted, commented suppressions where width is contractual, decomposition where it is not.
- **No test was weakened.** The `startQueue` merge preserves every pinned behaviour (refusal messages, no port calls); the composable extractions are draw-identical.
- **Honest residue:** `itemTypeLabelRes` maps the four music kinds to `null` — a spoken type word there costs 69 translations, and the music surfaces draw their own cards with their own semantics; only a playlist poster reaches the shared card path. The four `media_card_type_*` music strings are the follow-up, alongside the localized music-kind labels generally. Bigger: **`:feature:music` ships English-only** — the module has no `values-*` locale dirs at all, so its 67 strings (NowPlaying, queue sheet, album/artist/playlist screens) sit outside the `MissingTranslation` gate's reach entirely. The 19 music strings that live in already-localized modules (`:app`, `:player`, `:feature:search`, `:feature:home`) were translated into all 69 locales to land this merge; localizing `:feature:music` itself is the recorded follow-up. **CLOSED same day** — see the entry below.

## 2026-08-15 — `:feature:music` localized into all 69 locales (residue closed)
- **Scope:** `feature/music/src/main/res/values-*/strings.xml` — 69 new locale files, each carrying the module's 67 strings and both plurals (`music_playlist_track_count`, `music_now_playing_queue_count`).
- **Plan said:** nothing directly; the entry above recorded the module as English-only residue of the M13 landing, and the i18n gate (`MissingTranslation`) could not see it because a module with no locale dirs is outside the gate's reach.
- **Done instead / how:** translations reuse the repo's own vetted wording first — the seven `music_error_*` strings are word-for-word the `:feature:library`/`:feature:search` error copy and take each locale's existing translation verbatim; shared UI verbs ("Back", "Play", "Pause", "Queue", "Add to favorites", …) reuse the same-locale wording from the modules that already say them — with fresh translations only where no precedent exists. Plurals carry each locale's CLDR quantity set, copied structurally from the same locale's `search_result_count`. From this change on, the module has locale dirs, so `MissingTranslation` polices every future `:feature:music` string like everywhere else.
- **Residue that remains open:** none — `itemTypeLabelRes`'s four music kinds got their `media_card_type_song/album/artist/playlist` labels in the same wave (base + all 69 `:core:ui` locales, terminology singularized from each locale's own `search_section_*` words, the fi/dv/tl artist terms aligned to the repo's existing loanwords), and the every-playable-kind-has-its-own-word test now covers all eight kinds.

## 2026-08-15 — Auto quality measures throughput instead of sending no cap
- **Scope:** `:player` (`model/PlaybackQuality.kt` KDoc, `resolve/PlaybackResolveRequest.kt`, `resolve/PlaybackInfoResolver.kt`, `model/PlaybackMediaSource.kt`, `ui/PlayerViewModel.kt`, `api/PlayerApi.kt`/`SdkPlayerApi.kt`, new `bitrate/AutoBitrateDetector.kt`), `:core:datastore` (`AppPreferences` gains the max-streaming-bitrate accessor; the key itself was already reserved in `PreferenceKeys.kt`).
- **Plan said:** "DeviceProfileBuilder: … maxStreaming 120Mbps. [D: … bitrate overridable from quality picker. …]" — i.e. the picker's manual rungs override the cap, and AUTO sends no cap at all, letting the profile's 120 Mbps ceiling apply (as `PlaybackQuality`'s KDoc records).
- **Done instead:** AUTO now measures real throughput against the server (`MediaInfoApi.getBitrateTestBytes`, the same `/Playback/BitrateTest` endpoint jellyfin-web's Auto uses; ramped 500 KB → 1 MB → 3 MB chunks with early exit, 5 s hard budget, result ×0.8, clamped 720 kbps–120 Mbps) and sends the measured value as `maxStreamingBitrate`. The measurement is cached in memory for 15 min (single-flight) and the last good value is persisted under the reserved `max_streaming_bitrate` DataStore key as a prior for fresh app starts; measurement failure with no prior degrades to today's uncapped behaviour. Manual picks are unchanged. Auto-ness becomes an explicit `autoBitrate` flag on `PlaybackResolveRequest`/`RemotePlaybackMediaSource` — the resolver fills the cap when the flag is set, and the UI derives the quality chip from the flag instead of reverse-mapping the bitrate (`forBitrate`), which would otherwise render a measured 8 Mbps as "Medium" and swallow a genuine Medium tap. Cast Auto deliberately keeps today's behaviour (no measured cap — the link that matters is the receiver's, and the cast profile is already conservative); noted as a follow-up. jellyfin-web's in-network shortcut (`getEndpointInfo` ⇒ huge cap on LAN) was considered and rejected: the motivating failure is a LAN server behind a constrained Wi-Fi link, which the shortcut would exempt. The measured rate is not surfaced in the Auto label (user choice, 2026-08-15) — the chip stays "Auto".
- **Reason:** AUTO's "no cap" direct-plays 60+ Mbps remuxes over links that cannot carry them, and a progressive direct-play stream has no ABR renditions to adapt with — the negotiated cap is the only adaptive point, so the user had to hand-pick "Medium" to get a watchable stream. Same approach as jellyfin-web's Auto.
- **Tests:** `PlayerTrackPickerTest`'s pin that a resolve request carries no cap evolves rather than weakens — VM-level requests still carry `maxStreamingBitrate = null` (the fill happens inside the resolver), and the assertion gains `autoBitrate = true` alongside. New coverage: `AutoBitrateDetectorTest` (ramp math, ×0.8, clamps, TTL, timeout/failure fallbacks, persistence, single-flight), resolver tests for the fill/cast-null/manual-untouched branches, ViewModel tests for the guard decoupling, and a `DecoderFallbackHandler` case pinning a non-rung measured cap onto the next rung down.

## 2026-08-15 — Auto's measured cap is not allowed to be a transcode's target (amendment to today's entry)
- **Scope:** `:player` `bitrate/AutoBitrateDetector.kt` (ramp arithmetic), `resolve/PlaybackInfoResolver.kt` (transcode ceiling re-negotiation), their tests.
- **Plan said:** today's earlier entry: Auto "sends the measured value as maxStreamingBitrate".
- **Done instead:** Two corrections after the first device walk failed (4K HEVC Main 10 → 1920p transcode at ~63 Mbps, permanent stall). Measured against the user's server (now remote, `tv.test-server.ovh`): the ramp's 3 MB top chunk reads burst (~81 Mbps) where a 30 MB pull sustains ~55 Mbps; and at the resulting 64.7 Mbps Auto cap the transcode pipeline delivers **0.76× realtime** (27 s of media per 35.6 s of wall), versus 2.50× at 20 Mbps and 3.78× at 8 Mbps — direct probe, HLS segments timed. (1) The ramp now computes the **cumulative** rate — total bytes over total elapsed across all fetched chunks — rather than the last chunk's burst rate; ×0.8 and the clamps unchanged. (2) When an Auto negotiation comes back a **TRANSCODE** with a cap above `PlaybackQuality.HIGH`'s 20 Mbps rung, the resolver re-negotiates once at that ceiling: a cap near the link's ceiling only pays off for direct play (no re-encode, original quality); as a transcode *target* it just asks the encoder+link chain for more than realtime. Direct play and direct stream keep the full measured cap; manual picks are untouched; the re-negotiated source keeps `autoBitrate = true` (the chip stays "Auto"); the abandoned first negotiation never starts an encode (ffmpeg spawns on first segment fetch, not on PlaybackInfo).
- **Reason:** the cap doubles as the transcode bitrate target, and no measurement of the *link* can tell whether the *encoder chain* can produce that target in realtime — 20 Mbps is transparent for a 1080p H.264 transcode, verified 2.5× realtime on this server, and anything above it buys nothing a transcode can show.
- **Tests:** detector ramp-math expectations recalculated for the cumulative definition (an arithmetic redefinition, not a weakening — every behaviour pin stays: early exit, clamps, TTL, fallbacks, persistence, single-flight). New resolver tests: transcode-above-ceiling re-negotiates at 20 Mbps with the flag kept; direct play above the ceiling keeps the measured cap; transcode at-or-below the ceiling and manual picks never re-negotiate.

## 2026-08-15 — The mini-player follows the queue, not the back stack (M13 device-walk UX fixes)
- **Scope:** `:app` (`AppScaffold.kt`, `AppChrome.kt`, `MiniPlayer.kt`, `MusicPlaybackViewModel.kt`, `AppChromeTest.kt`, base + 69 locale `strings.xml`), `:feature:music` (`MusicLibraryScreen.kt`, `AlbumDetailScreen.kt`, `ArtistDetailScreen.kt`, `PlaylistDetailScreen.kt`, `nowplaying/QueueSheet.kt`, new `MusicChromePadding.kt`/`MusicScreenGlow.kt`), `:core:ui` (`ChromeAwarePadding` gains `start`/`end`).
- **Plan said:** `docs/notes/music-m13-plan.md` Phase 4's DoD slice — *"mini-player docks on every tab"* — which `AppScaffold` implemented literally as `isTopLevel && showsMiniPlayer(...)`, with a comment justifying the restriction by the fact that only top-level screens consume `LocalAppChromePadding`. `docs/PLAN.md`'s own M13 line says only "Mini-player docked in `:app` chrome" and does not restrict it.
- **Done instead:** the bar shows wherever a queue is loaded, excluding only `Routes.Player` and `Routes.NowPlaying` (the two exclusions `showsMiniPlayer` already carried). The clearance half of the old argument is answered rather than kept: `chromePadding`'s bottom term for the bar was never gated on `isTopLevel` in the first place, so it is already correct on a pushed destination; it is now split out as the plain, unit-tested `chromeBottomTarget(...)`, and the four `:feature:music` browse screens consume it through a shared `musicListContentPadding` helper alongside the navigation-bar inset they apply by hand (the `LibraryGridScreen` convention).
- **Reason:** the tablet walk found that every screen music actually starts from — the music library, an album, an artist, a playlist — is a *pushed* destination, so tapping Play produced no visible transport at all until the user navigated back to a tab. "Docks on every tab" was a floor, not a ceiling; restricting the bar to tabs inverted the feature's purpose.
- **Also in this wave (same walk, no plan divergence):** a Previous button on the mini-player (`MusicController.previous()` via the ViewModel; new `mini_player_previous` in base + all 69 locales); the queue row's three always-visible icon buttons collapsed into one `MoreVert` overflow menu — the same three strings and the same edge-disabled states — because 144dp of fixed trailing controls left the title column ellipsising after two words; the queue rows' icon tint made explicit (`GlassIconTint`), since `QueueList` also draws *outside* the sheet in `NowPlayingScreen`'s wide pane, where nothing provides `LocalContentColor` and Material's bare default is `Color.Black` — black glyphs on `#101010`; `MusicLibrarySegment`'s selected content colour moved from `Color.Black` to the app background, matching `GlassBottomNav`/`DownloadsTabRow`; the mini-player's raw `Color.White` icon tints restated as `onSurface`; and `JellyfinGradients.ScreenGlow` put behind the four music headers, exactly as `LibraryGridScreen` uses it, so they stop reading as text on a black rectangle.
- **Deliberately not done:** transplanting `ItemDetailHeader`'s full-bleed backdrop + `BackdropScrim` treatment onto the album/artist headers. Those headers are centred lockups over a square/circular primary image, not a wide banner; the transplant is a structural rewrite of three headers, not a colour change, and is recorded here as a recommendation instead.
- **No test was weakened.** `MiniPlayerVisibilityTest` gains a case naming the new rule (the destination is not part of it beyond the two exclusions) and five pinning `chromeBottomTarget`'s arithmetic for the pushed, compact-tab and wide cases; nothing was removed.

## 2026-08-15 — the device profile advertises the decoders' maximum resolution (second amendment to Auto quality)
- **Scope:** `:player` `deviceprofile/MediaCodecProbe.kt` (`DeviceCodecs` gains per-codec max decode size), `deviceprofile/DeviceProfileBuilder.kt` (Width/Height codec-profile conditions), their tests.
- **Plan said:** "DeviceProfileBuilder: reimplement jellyfin-android's … (MediaCodecList probe → DirectPlay/Container/Codec profiles, …)" — like the original, it probes codec names and profiles but advertises no resolution limit.
- **Done instead:** the probe now also reads each decoder's `VideoCapabilities` size range, keeping the union of the **hardware** decoders per codec (API 29+ `isHardwareAccelerated`; below that, a name heuristic excluding `c2.android.`/`OMX.google.`; a codec with only software decoders keeps the union of what exists, i.e. no new restriction). `DeviceProfileBuilder` emits `Width`/`Height` `LessThanEqual` conditions from those sizes on the video codec profiles it already builds — including for codecs whose *profile names* are unknown, which previously produced no CodecProfile at all. The server therefore refuses direct play of files the hardware cannot decode and scales transcodes down to a decodable size.
- **Reason:** third device walk still stuttered after the bitrate fixes, and the user identified it: "transcoded 1920p", a higher resolution than the device supports. Direct measurement on the test tablet (`/vendor/etc/media_codecs_c2.xml`): `c2.mtk.avc.decoder` and `c2.mtk.hevc.decoder` both top out at **2560×1440@60**. With no resolution limit in the profile, the server transcodes 4K sources at full width (3840×1920 for a 2.00:1 film), ExoPlayer cannot use the hardware decoder and silently falls back to software 4K H.264 decode — dropped frames no bitrate cap can fix, and the same hole lets 4K H.264/HEVC-Main files direct-play into the software decoder. With the conditions, that film transcodes to ≤2560×1280 (hardware-decodable) at Auto's 20 Mbps transcode ceiling.
- **Tests:** existing `DeviceProfileBuilderTest` pins (profiles, 120 Mbps ceiling) unchanged; new cases assert the Width/Height conditions from a fake probe's sizes, the no-size codec emitting no size condition, and a profile-less codec now emitting a size-only CodecProfile.

## 2026-08-15 — cast receivers are classified by model name, and 4K/HEVC ships as direct play only (M12 phase-2a)
- **Scope:** `:player` `deviceprofile/CastReceiverClass.kt` (new), `deviceprofile/CastDeviceProfile.kt` (per-class build), `cast/CastSessionMonitor.kt` (+`modelName`), `cast/CastSessionCoordinator.kt`/`CastStatusHolder.kt` (class on `CastConnection.Connected`), `resolve/PlaybackInfoResolver.kt` (passes the class), their tests; `docs/notes/chromecast-m12-plan.md` phase-2a section.
- **Plan said:** docs/PLAN.md M12: "Deferred to M12-phase-2: 4K/HEVC per-device profiles, …" — the deferral itself was the plan; no approach was specified.
- **Done instead:** the deferred item lands with a **model-name allowlist**, because that is the only capability signal a phone-orchestrated sender with the Default Media Receiver has: the sender SDK exposes no codec/resolution capability and CAF's `canDisplayType()` runs on the receiver we do not control — the same trade every model-adaptive sender (jellyfin-web's chromecast plugin included) makes. Three classes: `ULTRA_4K` (Chromecast Ultra / Chromecast with Google TV / Google TV Streamer / SHIELD — HEVC Main+Main 10 ≤4K level 5.1), `HEVC_1080P` (Chromecast HD — HEVC ≤1080p level 4.1), `LEGACY_1080P` (everything unknown — today's profile byte-for-byte). Capable classes gain HEVC **direct play** in mp4 only, with `VideoRangeType ∈ SDR|HDR10|HLG` so Dolby Vision still transcodes. H.264 stays ≤1080p L4.2 everywhere (correct even for Ultra — its 4K decode is HEVC/VP9 only). The transcode target stays H.264+AAC HLS-ts for every class (CAF's TS demuxer is H.264-only; the fMP4 segments HEVC would need were device-measured broken on the reference Ultra), and the stereo-AAC audio ceilings stay untouched in every class — they are measured facts (CAF error 104), not spec-sheet conservatism. The receiver's model and its classification are logged at session start, so a 4K device that lands in `LEGACY_1080P` is a one-line allowlist fix rather than an investigation. Unverifiable-without-hardware pieces (HEVC fMP4 transcode, AC3 on newer receivers) are explicitly deferred behind a device walk, phase-2b.
- **Reason:** the user asked for 4K Chromecast support; direct play of HEVC on receivers whose published decoder specs guarantee it is the largest win that needs no unverifiable delivery path — a wrong model guess degrades to a transcode or one cast error message, never a silently black television, and an unknown model changes nothing at all.
- **Tests:** none weakened. The existing `CastDeviceProfileTest` pins keep guarding the default build (which is `LEGACY_1080P`, byte-for-byte); new cases pin the classification table, the per-class HEVC conditions, the DV exclusion, and that the audio ceilings and transcode profile are identical across all three classes.

## 2026-08-16 — codec profiles are per codec, not per container (third Auto-quality amendment)
- **Scope:** `:player` `deviceprofile/DeviceProfileBuilder.kt` (`codecProfile` loses its container binding; one profile per codec), `DeviceProfileBuilderTest`.
- **Plan said:** second amendment (2026-08-15): Width/Height conditions "on the video codec profiles it already builds" — which were emitted once per (container, codec) pair with `container` set.
- **Done instead:** one `CodecProfile` per codec with no container, same conditions. Empirically forced: on the user's server (10.11.11) a **Dolby Vision** 4K source ("Mer et sel, feu et sang", HEVC Main 10 DOVIWithHDR10, 3840×1920) transcoded at full 3840×1920 — hardware-undecodable, the fourth "laggy 1920p" walk failure, decoder-init failure captured in logcat — when the Width≤2560/Height≤2560 conditions were bound to containers, while byte-identical conditions with no container produced 2560×1280. The same container-bound shape *worked* on an HDR10-only source, so the server's condition matching drops container-bound codec profiles on (at least) the Dolby Vision path; containerless profiles are honored on both. Decoder capability does not depend on the container anyway, so the per-container emission was an artifact of the build loop, not a design intent — and the profile shrinks.
- **Tests:** `DeviceProfileBuilderTest` codec-profile assertions updated to the new shape (one per codec, `container == null`); no assertion weakened — the conditions asserted are unchanged and a new pin asserts exactly one profile per codec.

## 2026-08-21 — the audits become gates: three guardrail scripts, a ratchet, and a review checklist
- **Scope:** new `scripts/check_patterns.py` + `scripts/pattern-baseline.json`, `scripts/check_docs.py`, `scripts/check_identifiers.py`; `.claude/hooks/pre-commit-gate.sh` (runs all three on every commit, including the docs-only fast path); `.github/workflows/ci.yml` (docs + patterns steps); `.claude/skills/verify/SKILL.md`; `CLAUDE.md` (governance rules 5–6, audit-derived review checklist).
- **Plan said:** nothing — PLAN.md predates the audits. The standing gate discipline (H7: measured, logged, no silent relaxation) is what this extends.
- **Done instead:** every mechanically-detectable recidivist class from the 2026-07/2026-08 audits now has an enforced check. Pattern gate is a **ratchet** against a committed per-file baseline (runBlocking 0, GlobalScope 0, `!!` 0, `composed{}` 0, plain runCatching 22 files, Dispatchers literals 12 files, no-locale `.uppercase()` 4 files — the last four are debt with addresses, frozen at today's counts, allowed only to shrink). Docs gate pins the QUAL-1 corruption signatures (duplicate DECISIONS headings, conflict markers in md, >3-day chronology splices; ≤3 days stays legal for the two established retroactive entries). Identifier gate scans tracked files against a denylist that deliberately lives OUTSIDE the repo (committing it would leak every entry), skips silently where absent (CI), and prints line numbers, never tokens. Chose scripts over detekt `ForbiddenMethodCall` because that rule silently no-ops without type resolution — a gate that can quietly not run is the class-18 failure ("guardrail wired into no gate") this wave exists to end. Review-only classes (sibling-fix, failure classification, RMW transactions, source-identity, state lifetime, doc-claims-need-tests, hot-flow hygiene, param granularity) went into CLAUDE.md as a checklist instead of pretending a grep can see them.
- **Reason:** the audits' strongest meta-finding is that the same mistake classes recur across months and modules — and that the first run of the identifier gate caught three live leaks (M13-era docs re-mentioning the scrubbed server and device names) is the argument for the whole wave in one line.
- **Tests:** the three scripts are self-contained stdlib Python gates, exercised by running them in the gate itself; no production code changed; the existing suite is untouched.
- **Honest residue:** contrast-ratio unit test over the color tokens and Compose compiler metrics (PERF-11) remain open tooling gaps; the 4 no-locale `.uppercase()` sites and the frozen runCatching/Dispatchers baselines are named debt, not verdicts.

## 2026-08-21 — a transcode's text subtitles ride in the manifest, not beside it
- **Scope:** `:player` `deviceprofile/DeviceProfileBuilder.kt` (`hlsTextSubtitles` profile variant), `resolve/PlaybackInfoResolver.kt` (two-pass negotiation; the side-loaded flag keyed on delivery method), `session/TrackSelectionController.kt` (docs only), `DeviceProfileBuilderTest`, `PlaybackInfoResolverTest`, `TrackSelectionControllerTest`, `docs/notes/subtitle-drift-hls-delivery-spike.md`.
- **Plan said:** external subtitles are side-loaded for all remote playback — `docs/PLAN.md` "Playback pipeline": "external subs as `SubtitleConfiguration` with `\"external:<index>\"` ids for Jellyfin↔Exo track mapping", against one device profile advertising EMBED + EXTERNAL text delivery.
- **Done instead:** two-pass `PlaybackInfo` negotiation. Pass 1 is unchanged. When — and only when — pass 1 resolves to `PlayMethod.TRANSCODE` **and** the picked source side-loads at least one text subtitle **and** the request is not `castTarget`, the identical request is re-posted with a profile variant whose text `External` profiles are replaced by a single `SubtitleProfile(format = "vtt", method = Hls)`; the embedded half is untouched. The server then delivers every text stream as an in-manifest `#EXT-X-MEDIA` WebVTT rendition, and those tracks are carried in `subtitleTracks` with `isExternal = false` (matched positionally, like embedded ones) and are absent from `externalSubtitles`. Direct play and direct stream keep EXTERNAL side-loading exactly as before. SSA/ASS reaching a transcode are converted to WebVTT by the server, so their positioning and styling are lost — accepted, since ExoPlayer's SSA renderer ignores most of both anyway. Any failure of pass 2 (transport error, an answer that is no longer a transcode, a transcode with no URL) silently keeps pass 1's result.
- **Reason:** progressive subtitle drift on heavy transcodes. A side-loaded cue file is its own `MediaItem.SubtitleConfiguration` and never passes through the `TimestampAdjuster` that the transcode's audio and video do — and that timeline is not the file's: it re-anchors to Jellyfin's nominal `EXTINF` grid on every seek and track toggle (≈1 ms per segment at a fractional frame rate) and silently absorbs the sub-200 ms audio gaps an unsignaled ffmpeg restart leaves behind. Cues pinned to the file's clock therefore walk away from a picture that is not on it, and the error only accumulates. Unfixable from either upstream: ExoPlayer #9046 was closed "bad media", jellyfin #11825 "not planned". In-manifest cues share the A/V adjuster — the server emits `X-TIMESTAMP-MAP` on every VTT segment and transcodes with `CopyTimestamps=true` — so the drift becomes structurally impossible rather than corrected.
- **Why two passes and not one profile:** measured against the dev server (10.11.11, 2026-08-21) — advertising `{vtt, Hls}` *alongside* the existing text `External` profiles changes nothing, the server picks External every time (`StreamBuilder.GetExternalSubtitleProfile` returns the first matching profile in profile order). The rendition shape only takes effect when there is no text External profile left to choose, and *that* profile cannot be the one global profile: sent for a direct-playable file with a sidecar `.srt`, the server would find no delivery for it and negotiate `Encode` — burning the subtitle in and transcoding a file that needed no transcode. The extra pass costs one round trip and no encoder: ffmpeg is spawned by the first *segment* fetch, and neither pass fetches one (the same argument as the 2026-08-15 Auto-ceiling re-negotiation).
- **Also changed, and beyond the brief:** the side-loaded flag on `subtitleTracks` is now derived from the server's `deliveryMethod` rather than from `MediaStream.isExternal` — `EMBED`/`HLS` false, `EXTERNAL`/`ENCODE` true, anything else keeping the old default. The `ENCODE` half is a correctness fix the rendition change made necessary: Jellyfin builds renditions only for `IsTextSubtitleStream`, so a graphical subtitle it had to burn in gets none, and leaving it in the positional count would push every text track after it onto the wrong rendition. Marked side-loaded it misses both lookups, `selectSubtitle` answers `false`, and the ViewModel re-resolves — which is the only way to see a burned-in subtitle anyway.
- **Not changed:** `TrackSelectionController` needed no behavioural change. Renditions are ordinary text groups in master-playlist order, which is MediaStream-index order, which is the order `subtitleTracks` is in, so the existing positional match already finds them; and "subtitles off" was already explicit — `ActiveSession.pendingSubtitleApply` is set on every open and `selectSubtitle(null)` disables the whole text renderer, which is exactly what the renditions' `AUTOSELECT=YES`/`DEFAULT=YES` needs. Offline playback, Cast (`CastDeviceProfile`, `CastSpecMapper`) and `ExoMediaSourceFactory`'s external-subtitle spec building are untouched; a transcode simply stops feeding the last of those.
- **Tests:** profile shape for both knob values; the two-pass trigger and each of its three guards (direct play, nothing side-loaded, cast); both fallbacks; HLS-delivered streams landing in `subtitleTracks` and not in `externalSubtitles`; positional selection over rendition-only text groups; a burned-in track taking no place in that count. No assertion weakened or removed.

## 2026-08-21 — guardrails rounds 2–3: more ratchets, a redaction gate, and a judgment gate that is a model, not a regex
- **Scope:** `scripts/check_patterns.py` (+5 patterns rounds 2: readtimeout-zero, select-star-items, required-height, hardcoded-locale; +2 round 3: public-toplevel-layered, api-dependency; path-filter support), new `scripts/check_redaction.py`, `core/network/.../QuickConnectSession.kt` (+ test), new `.claude/hooks/comment-voice-gate.sh`, `pre-commit-gate.sh`, `ci.yml`, verify skill, CLAUDE.md checklist additions.
- **Plan said:** nothing; extends the 2026-08-21 guardrails entry above at the user's direction — gates over prose wherever a gate is honest.
- **Done instead:** (1) visibility and dependency discipline became ratchets — new public top-level declarations in `data/*`/`core/*` (minus `:core:ui`, whose composable surface is its product) and new non-project `api(` exports fail without a deliberate baseline bump; the ARCH-1/2 classes recurred twice, so growth is now the reviewed event. (2) Credential-bearing `data class`es without a `toString()` override fail hard, no baseline; the gate's first run found `QuickConnectSession` printing the secret its own KDoc promises never to log — fixed with the NET-02-pattern override and a pinning test. (3) Agent-voice-in-comments is a **model gate, not a regex**: the offending vocabulary ("session", "the user", quoted first person) is also legitimate app-domain vocabulary, so `comment-voice-gate.sh` has a headless haiku review only the staged diff's added comment lines, deny on verdict, fail open on plumbing. Invocation subtleties are documented in the script (closed stdin, neutral cwd so the child doesn't load this project's hooks, perl alarm for macOS). Verified against a known-leaky and a known-false-positive diff before wiring.
- **Reason:** the user's requirement is that guardrails be gates, not advisory text; each round converts another audit class from checklist prose to a deny. The comment-voice gate exists because the requirement's last mile — judgment calls — cannot be regexed without flagging the codebase's own house style.
- **Tests:** `QuickConnectSessionTest` (2); the gates themselves are exercised by the commit that lands them (the pre-commit hook runs all of them, including the model gate, on this very diff).
- **Honest residue:** CI cannot run the identifier or comment-voice gates (denylist and CLI auth are local by design) — the pre-commit hook is their only enforcement point; the contrast-ratio test and a11y scaffolding check are landing separately.
## 2026-08-21 — the accessibility audit's colour settlement and its test scaffolding become gates
- **Scope:** new `core/ui/src/test/kotlin/dev/jellyboost/core/ui/theme/ContrastRatioTest.kt` (JUnit5, pure JVM, 52 token pairs + a mirror check over 32 declarations in 4 modules); new `scripts/check_a11y_scaffolding.py` + `scripts/a11y-scaffolding-allowlist.json`; wiring in `.github/workflows/ci.yml`, `.claude/hooks/pre-commit-gate.sh` and `.claude/skills/verify/SKILL.md`.
- **Plan said:** nothing directly — PLAN.md predates the audits. Both items are named as residue by the gates-wave entry above ("contrast-ratio unit test over the color tokens … remain open tooling gaps") and by the accessibility audit of 2026-08-05, whose contrast section closes with "there is no a11y test or lint coverage to hold any fix in place" and whose CR-7 is "no `androidTest` source set in any of 17 modules".
- **Done instead / how:**
  - **Contrast.** The remediation raised sixteen alpha-derived tokens (fifteen alphas and one hex) and wrote the arithmetic into each one's KDoc ("black@62% composites a white frame to rgb(97) … 6.20:1"). Those numbers were comments. `ContrastRatioTest` recomputes them — WCAG 2.x relative luminance with real alpha compositing, since every failure the audit found was a translucent token over a stack — and asserts the floor each pair committed to: 4.5:1 for normal text (1.4.3), 3:1 for component boundaries and the focus indicator (1.4.11 / 2.4.7). The worst-case backdrop is the audit's own: a **white** frame or poster. The formula is anchored to three externally-known values (black/white 21:1, `#767676` on white 4.54:1, `#949494` on white 3.03:1) and reproduces all 30 ratios quoted in the KDocs to ±0.02, which is the real cross-check.
  - Arithmetic runs in `Double`, not in Compose `Color`: `Color` stores sRGB at 8 bits per channel, so round-tripping each intermediate composite quantises twice on a two-layer stack and moves the third decimal — the digit the KDocs quote.
  - Tokens `private` to `:player`, `:feature:downloads` and `:feature:detail` cannot be imported from `:core:ui`, so they are mirrored as literals; a second test reads those files and fails if a literal drifts from its declaration. A mirror nobody checks is how a frozen table quietly stops describing the app.
  - **Deliberate exceptions are pinned, not asserted.** The five hairlines the remediation argued through in `GlassDefaults.GhostBorder`'s KDoc (seams on surfaces that already have a fill, never the only thing saying where a control is) sit at 1.00–1.45:1 on purpose. Asserting 3:1 of them would assert a promise the codebase never made, so their ratio is frozen instead: moving one in *either* direction fails, with the reason in the message.
  - **Scaffolding.** `check_a11y_scaffolding.py` asks one question of every module in `settings.gradle.kts`: if `src/main` declares `@Composable`, is there an accessibility test in `src/androidTest` (an ATF/`AccessibilityChecks` suite, or a `*A11y*Test.kt` semantics test — the project's two shapes), or an allowlist entry saying why not and since when? Seeded with the seven real gaps of today (`:feature:` auth, home, library, music, search, downloads, settings — the audit's four covered modules are `:app`, `:core:ui`, `:player`, `:feature:detail`), so it passes now; a *new* module with screens must ship tests or allowlist itself in writing. Stale entries fail too (module gained a suite, stopped drawing composables, or never existed), so the list cannot become a graveyard.
- **Reason:** the audit's contrast fixes are fifteen single floats and one hex value, and nothing in the gate can see them — Android Lint's contrast check reads static `@color` resources and ATF reads a rendered screen on a device, so a device-less gate had no opinion about `Color.Black.copy(alpha = 0.62f)` over a hypothetical white frame. Same shape on the other side: `connectedDebugAndroidTest` covers whatever suites exist, and nothing was making them exist.
- **Two real violations surfaced and are deliberately NOT fixed here** (a guardrail commit that also changes what the app looks like is two commits). Both are pinned as explicitly-marked `KnownViolation` entries carrying a `TODO`, so the gate stays green and the debt has an address:
  - `DownloadsScreen.UsageBarTrackColor` — white@12% on the stat panel, **1.45:1** against a 3:1 obligation. It is the *fourth* progress track; its three siblings (`MediaCardArtwork`, `ItemDetailHeader`, `DownloadRows`) were all raised 0.22 → 0.40 by wave 1's "progress tracks → 0.40" and carry the reasoning in their KDoc. A textbook missed sibling — the first item on CLAUDE.md's own review checklist. The bar's *filled* half is `primary` at 5.70:1 and it now carries `progressBarRangeInfo`, so the information is not lost, only the scale.
  - `PlayerControls.TAG_TEXT` — the transcoding tag ("TRANSCODING 1080P"), 10sp text at **3.44:1** over a white frame against 4.5:1. Its KDoc reasons about the colour (`primary` itself would be 1.94:1 on the same fill) but records no ratio and claims no exception, so this is an unmeasured token rather than an accepted one; the audit read the tag as one of the three places contrast *had* been reasoned and never computed it.
- **Tests:** the contrast table *is* the test (54 assertions: 52 pairs plus the reference-value and mirror checks); no production code changed and no existing test was touched or weakened. The scaffolding script's failure paths were exercised by removing an entry (module owes) and by adding a covered module, an unknown module and a composable-free module (the three stale shapes) — each fails with its specific reason, and the tree is green with the seeded list.

## 2026-08-21 — the two wide glass bars pin their blur input scale (partial override of PERF-1's `Auto`)
- **Scope:** `:core:ui` `theme/GlassDefaults.kt` (new `WideBarInputScale` token; `glassSurface` gains a fourth parameter and remembers its `hazeEffect` block), `:app` `MiniPlayer.kt` and `GlassBottomNav.kt` (the two call sites that pass it).
- **Plan said:** the PERF-1 entry of 2026-08-08 (above, item 4) chose `HazeInputScale.Auto` for *every* glass surface, explicitly rejecting `Fixed(0.5f)` because "the factor should follow the blur radius, and pinning one here would be a number nobody could later defend".
- **Done instead:** `Auto` stays the default of `glassSurface` and stays in force at every one of its call sites but two. `GlassDefaults.WideBarInputScale = HazeInputScale.Fixed(0.5f)` is passed by the floating nav pill and the mini-player — the app's only two full-width glass bars.
- **Reason:** the rejected number is now defensible, because there is a measurement on one side and still none on the other. On the 2560×1600 test tablet, `Auto`'s factor at the 18dp `BlurRadius` leaves the downscaled backdrop's pixels surviving the blur as visible structure once the surface is large: both bars — 64dp tall, up to 640dp wide — carry an ~8–24px checkerboard across their whole width (device analysis, 2026-08-21). The small `GlassIconButton` circles that were PERF-1's own motivating case show nothing at the same factor, which is why the default does not move. The trade being made is a visible defect that was measured against a GPU saving that never was: PERF-1 itself recorded no measurement, and the half-resolution replacement still discards three quarters of the pixels.
- **Also changed, and load-bearing:** `glassSurface`'s `hazeEffect` block now *captures* something, which the old KDoc's node-reuse argument depended on it not doing (a `composed{}`-shaped modifier that compares equal to nothing was the original bug this factory fixed). The block is therefore `remember(inputScale)`-ed inside the `@Composable` factory, so the element still compares equal across recompositions of a caller on the hot paths — every library tile, the downloads bulk bar, the player controls. Both values callers pass are stable by value (`Auto` an object, `Fixed` a value class over its float), so the key is sound. The comment at the call site was rewritten to state that mechanism rather than the "captures nothing, so it is a singleton" one it replaces.
- **Closed on device (same day):** `Fixed(0.5f)` measured clean on the tablet, both over flat glow and over a colourful poster row — high-pass amplitude p99 dropped 127 → 4-5 against the pre-fix screenshots, and at 3× zoom the residual is a fine uniform texture with no blocking (the remaining faint 4-px lattice is the half-resolution grid at ≤2% amplitude, invisible at 1×). `None` is not needed; PERF-1's saving is kept at half rather than surrendered.
- **Corrected same day: the "small glass hides it" premise fell.** With the bars clean, the user reported the same pixelated texture on the small `GlassIconButton` circles — the surfaces this entry (and PERF-1 itself) assumed too small to show `Auto`'s factor. The wide-bar-only override therefore becomes the rule: `WideBarInputScale` is renamed `DefaultInputScale` and is now `glassSurface`'s default for every glass surface; `Auto` has no remaining call site. PERF-1's "a number nobody could later defend" objection to a pinned factor is answered the same way as above — 0.5 is the one factor with a defence (whole-pixel mapping, half the cost kept), and it now carries two device observations where `Auto` carries none.
- **Corrected again (2026-08-22): half resolution also fell.** `Fixed(0.5f)` measured clean in screenshot analysis (high-pass p99 ≈ 4/255) but the user still saw pixel texture on the physical panel — including on the mini-player the measurement had cleared — so screenshot amplitude demonstrably under-represents what the panel shows, and the scan is retired as an acceptance test for this class of defect. `DefaultInputScale` is now `HazeInputScale.None` (full resolution, the library's own pre-PERF-1 default): PERF-1's saving is surrendered entirely. It was adopted without a measurement and is retired without one costing anything known; if blur GPU cost ever measurably matters, the re-attempt gets judged on the panel, not in a screenshot.
- **Tests:** none added — the change is a rendering parameter with no observable non-visual behaviour, and the equality property it protects is a Compose runtime invariant no unit test in this repo can see. Existing `:core:ui` and `:app` suites unchanged and green.

## 2026-08-21 — ending the music queue: an explicit Stop, and the repo's first swipe gesture
- **Scope:** `:core:common`-backed wiring — `:app` `MusicPlaybackViewModel.stop()`, `:feature:music` `NowPlayingViewModel.stop()` (both thin pass-throughs to the already-implemented, already-tested `MusicController.stop()`); UI — `:feature:music` `QueueSheet.kt` (`QueueSheet`/`QueueHeader` gain `onStop`, a Stop `IconButton` before Close), `NowPlayingScreen.kt` (`NowPlayingActions.onStop`, a Stop `GlassIconButton` in `NowPlayingOverlayNav`), `:app` `MiniPlayer.kt` (new private-to-module `DismissableMiniPlayer`) and `AppScaffold.kt` (the swapped call site); two new strings (`music_now_playing_stop`, `mini_player_dismiss`) in base + 69 locales of each module; two ViewModel tests.
- **Plan said:** `docs/PLAN.md` M13 asks for the music queue and its controls; `MusicController.stop()` — "ends the session: final stop report, player and notification gone, back to Idle" — was built and unit-tested in Phase 3 and had **zero UI callers**. Nothing in the plan says how a user is supposed to reach it.
- **Done instead:** two reachable routes, one explicit and one gestural. Explicit is a Stop button in the queue sheet's header (before Close, because ending the session is the destructive one of the two and the last position is where the muscle memory for "close this sheet" already lives) *and* in `NowPlayingOverlayNav`, unconditionally — the wide layout draws its queue inline with no header at all, so the overlay button is the only Stop it has. Neither navigates: the screen already pops itself off the idle state through the `LaunchedEffect` it has had since Phase 4.
- **The gesture, and the precedent it does and does not set:** `QueueSheet.kt`'s own KDoc declined to hand-roll a drag-to-reorder ("no drag-to-reorder pattern exists anywhere in this codebase to mirror … inventing one for this one sheet is out of scope"). Swipe-to-dismiss on the mini-player is the boundary of that precedent, not a reversal of it: what ships is M3's **stock** `SwipeToDismissBox` with its own state holder and its own thresholds, not a `detectDragGestures` of our own — the reason the queue sheet gave was the cost of inventing an interaction, and a component the design system already owns has no such cost. Both directions stay enabled (`start`/`end` are layout-direction relative, so restricting one would mean an RTL reader swiping the opposite way from an LTR one for no reason the gesture expresses).
- **And the gesture is not exclusive:** `DismissableMiniPlayer` publishes the same verb as a `CustomAccessibilityAction` labelled with the new string, because `SwipeToDismissBox` adds none itself and a swipe no screen reader can perform is a control only some users have.
- **State lifetime, stated because it is the subtle half:** the box is deliberately *not* snapped back after `onDismiss` — the bar is already leaving through `AppScaffold`'s `AnimatedVisibility`, and resetting the offset mid-exit reads as a bounce. What resets it for the next session is **disposal**: the exit empties that `AnimatedVisibility` and takes the `remember`ed state with it, so the next queue composes a fresh one. That is the load-bearing mechanism, and it is written into the file as such. The `LaunchedEffect` keyed on the session's identity (first track id + queue size) covers only what disposal misses — a new queue starting while this bar is still composed, which swaps the session without ever passing through Idle.
- **Reason:** a queue that can be started and paused but never *ended* leaves the bar, the notification and the foreground service alive for the rest of the app's life; `stop()` existed and was correct, and the whole gap was that nothing called it.
- **Deferred, and named rather than fixed:** an external `Player.COMMAND_STOP` — the notification's own affordances, Bluetooth AVRCP, Assistant — reaches the Media3 player directly and bypasses `MusicPlaybackController.endSession()`, so the final progress report and the controller-side teardown do not happen. The command is granted through `DEFAULT_PLAYER_COMMANDS` in `player/.../music/MusicSessionCallback.kt`, which already strips `COMMAND_SET_SHUFFLE_MODE`/`COMMAND_SET_REPEAT_MODE` for the same class of reason. The recommendation is **not** to revoke it the way those two were — stop is a command external controllers legitimately own, and a revoked stop is a dead notification button — but to route it through a forwarding player so the controller sees it. Deferred; nothing in this change touches that path.
- **Tests:** two added, both pinning the new pass-throughs against their controller (`MusicPlaybackViewModelTest.stop forwards straight to the controller — the mini-player's dismiss ends the session`, `NowPlayingViewModelTest.stop forwards straight to the controller — the Stop button ends the session`), mirroring the existing `togglePlayPause`/`next` and `jumpTo`/`removeAt`/`moveItem` pins. No test weakened or removed. The gesture and the custom action are Compose-runtime behaviour with no `androidTest` source set in `:app` for the mini-player yet — the scaffolding gate's standing allowlist covers `:feature:music`, and this is honest residue, not a claim.

## 2026-08-21 — Up Next button in the player + episode detail shortcuts (feature addition beyond plan scope)
- **Scope:** `:player` (new `upnext/UpNextResolver.kt` + `upnext/UpNextController.kt`, `ActiveSession.upNext`, `PlayerViewModel` — prefetch, tick trigger, `loadItem`→`replaceItem` refactor, `playNextEpisode`, ended-race guard, outro-offer absorption; new `ui/UpNextCard.kt`, `PlayerScreen` placement, `PlayerActions` additions); `:feature:detail` (`ItemDetailUiState.nextEpisode`/`seasonEpisodes`, `fetchRelated` episode branch, two new `MediaRow` sections, `EpisodeOriginChips` in `TitleLockup`); `:app` (`onNavigateToItemId` wiring in `JellyfinNavHost`); player + detail strings across base + 69 locales.
- **Plan said:** the detail table scopes related rows to containers — "ItemDetail (Movie/Series/Season) | … `getSeasons`/`getEpisodes`/`getNextUp(seriesId)`; `getSimilarItems`" — an episode page fetches only similar items. The player is a single-item session end to end: M9's only end-of-episode awareness is "Media segments (M9): `getItemSegments(INTRO/OUTRO)` → skip button; per-type pref; server-only", and M13 reaffirmed "`PlayerHandle` untouched" when the local queue was built for music. Nothing in any milestone gives an ending episode a path to its successor — playback ends and `Routes.Player` pops.
- **Done instead:** (A) while an episode's outro plays (OUTRO segment start, else duration−30 s), an Up Next card offers the *positional* next episode (cross-season, via `getSeriesEpisodes` — deliberately not `getNextUp`, which is wrong on a rewatch); tapping it swaps the item in-session through the same seam SyncPlay's `loadItem` uses, with `playWhenReady = true` and the session's quality terms carried. Button only — no countdown, no auto-advance, no preference (user decision 2026-08-21); suppressed entirely in a SyncPlay group, where the server queue owns advancement. The card absorbs the outro Skip offer (strict superset) so the two never contest the same corner. (B) an episode's detail page gains a Next-episode row, a More-from-this-season row (See all → the season), and tappable series/season chips under the title; sibling episodes live in new state fields, never in `episodes`, whose emptiness on episode pages is load-bearing for the season page's batch/download/play semantics.
- **Reason:** serial watching is the dominant TV flow, and both gaps end it with friction no reference client has — an episode ending pops back to detail, and getting from an episode to its neighbours means walking Back up the chain. Everything reuses existing seams (`loadItem`, `getSeriesEpisodes`/`getEpisodes`, `MediaRow`/`ThumbCard`, the segment pipeline); zero data-layer changes. Nothing seeks or advances on its own — the M9 default philosophy holds.

## 2026-08-24 — the up-next card auto-advances at the natural end (reverses the button-only half of 2026-08-21)
- **Scope:** `:player` — `PlayerViewModel.onEnded` (the advance branch), `UpNextController` (dismissal exposed as a query), `PlayerUpNextTest` (the "plays out still closes the screen" pin is deliberately rewritten to assert the advance — it pinned the button-only behavior this entry reverses — plus new pins: film still pops, dismissal still pops, background end advances); `docs/features/playback.md`, `STATUS.md`.
- **Plan said:** the 2026-08-21 entry above recorded the user's decision as "Button only — no countdown, no auto-advance, no preference"; an episode nobody touched popped the route at its end exactly as before the feature.
- **Done instead:** when an episode plays to its natural end solo and a successor is prefetched, the player advances to it automatically instead of popping — the same `playNextEpisode` path the card's tap uses, so the quality/speed carry rules, the stop-report idempotence, and the `advancing` route-pop guard all apply unchanged. Dismissing the card ("Watch credits") now also declines the auto-advance for that episode — the one gesture answers the one question. Everything else stands: no countdown, no preference, inert in a SyncPlay group (the server's queue owns advancement), last episode and non-episodes pop as always.
- **Reason:** user decision 2026-08-24 ("for serie episodes, we should automatically go to the next one at the end of the playback") after living with button-only: on a library with no segment data the card rides the fallback window, and an ending missed by seconds meant a pop back to the detail screen mid-binge. The dismissal-as-opt-out keeps the M9 "nothing acts on its own *against a stated choice*" spirit: the user who said watch the credits is not yanked out of them.

## 2026-08-24 — comment house style: provenance is out, only present-tense constraints stay
- **Scope:** repository-wide — every comment in tracked `*.kt`/`*.kts` (543 files) and the provenance-carrying `*.xml` resource/manifest comments; the spec itself in `.claude/hooks/comment-voice-gate.sh` and the commentary block in `scripts/check_patterns.py`.
- **Plan said:** `docs/PLAN.md` is silent on comment style; the documented house style lived in the gate. `scripts/check_patterns.py` said "House style still WANTS audit citations (\"audit UI-9\") and historical KDoc (\"this used to be a runBlocking\")", and `comment-voice-gate.sh` listed audit/decision-record citations and historical narration under DO NOT FLAG.
- **Done instead:** user directive 2026-08-24 inverted that: audit-finding citations, decision-record/plan/status references, milestone-and-date provenance, and historical narration are now flagged alongside authoring-process voice. The whole tree was swept (~1,570 comments rewritten, ~40 deleted): each comment keeps its technical constraint restated in present tense about the current code; where it came from is dropped. The gate's prompt and the check_patterns commentary now state the new rule, so the pre-commit gate enforces it for every future diff. Kept: quoted protocol/UX semantics, end-user references, code-owned TODOs, external standards (WCAG, RFCs), tool constraints (detekt), measured device/server facts, and Material 3 ("M3") vocabulary.
- **Reason:** provenance describes the conversation and the history, not the code; git, this file, and the audit notes already hold that record. A comment that says where a rule came from goes stale the moment the record moves, while a comment that states the rule keeps earning its place.

## 2026-08-24 — comment cull: only constraints survive (tightens the entry above)
- **Scope:** repository-wide, every comment in tracked `*.kt`/`*.kts`; the gate prompt in `.claude/hooks/comment-voice-gate.sh`.
- **Plan said:** nothing on comment style; the earlier entry today removed provenance but let the narration it decorated stand.
- **Done instead:** user rejected that result — stripping citations while keeping the prose left the noise in place. The bar is now: a comment earns its place only by stating a constraint, invariant, trap, or measured external fact the code cannot show, in as few lines as possible. What-the-code-does narration, name-restating KDoc, @param echoes, and design-rationale essays are deleted; load-bearing constraints inside them survive as single lines. The gate now flags such noise in every staged diff.
- **Reason:** a comment that narrates readable code is a second copy of the code that goes stale for free; the only comments worth maintaining are the ones that stop a wrong edit or record what cannot be re-derived from the source.

## 2026-08-26 — the downloads row records its own kind; the Downloaded tab sections and folds
- **Scope:** `core/database/entities/DownloadEntity.kt`, `DatabaseConstants.kt`, `JellyfinDatabase.kt`, `core/database/schemas/11.json`, `core/database/dao/DownloadDao.kt`, `data/downloads/impl/DownloadEnqueuer.kt`, `data/downloads/impl/DownloadRepositoryImpl.kt`, `data/downloads/DownloadedMetadataRefresher.kt`, `data/downloads/model/DownloadItem.kt`, `feature/downloads/{DownloadsUiState,DownloadsViewModel,DownloadsScreen,DownloadRows}.kt`.
- **Plan said:** `docs/PLAN.md:76` specifies the Downloaded tab as "grouped, sizes, delete" — grouping unqualified, no kind split and no collapsing. Two earlier entries here refine it: 2026-07-29 "only series get a heading in the *Downloaded* tab" (a film is a headerless group of one) and 2026-07-29 "the Downloaded tab gathers films under a shared Movies heading, after every series group". `DownloadEntity.seriesName`'s KDoc documents its double meaning — an episode's series *or* a track's album — as deliberate, and `DownloadEnqueuer` writes `seriesName ?: album` into it.
- **Done instead:** three nullable columns give each fact its own home (`itemType`, `albumName`, `groupId`), `seriesName` goes back to meaning only an episode's series, and the enqueuer writes all four explicitly; database v10 → v11 as an `@AutoMigration`, with `DownloadedMetadataRefresher` backfilling pre-v11 rows through a single SQL-guarded `UPDATE ... WHERE itemType IS NULL`. On that foundation the *Downloaded* tab becomes three ordered sections (MOVIES, SERIES, MUSIC — kind headers drawn only when more than one kind is present), with every series and album group folded by default to a one-line header carrying its item count and size. Expansion is a `Set<String>` of group keys in `LocalState`, in-memory only, like the tab selection beside it. Films keep no heading of their own, so the 2026-07-29 headerless-film rule stands; the shared *Movies* heading is superseded by the MOVIES kind header, which now comes first.
- **Reason:** the crowding was the symptom; one column carrying two meanings was the cause. With an album and a show indistinguishable at the data layer, a Movies/Series/Music split could only be reconstructed in Compose from the joined `item?.type` — a guess layered over a column that had already thrown the answer away, and one that guesses wrong in exactly the degraded state (`DownloadItem.item == null`, a wiped or unreadable item cache) the denormalised columns exist to survive. Grouping on `groupId` rather than the heading text also stops two same-named albums by different artists merging into one group, the same failure the 2026-07-29 entry recorded for same-titled films. Moving albums out of `seriesName` is behaviourally neutral for `SiblingSeeder`'s `(seriesName, quality)` size lookups: `seedPendingSiblingsOf` returns early on `!quality.isTranscoded` and music is always `ORIGINAL` (`planQuality` short-circuits `AUDIO`), so an audio row could never reach them — and their index is unchanged.
## 2026-08-26 — release version identity moves out of the convention plugin (not in plan)
- **Scope:** `build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt`
  (`versionCode`/`versionName` now read via `providers.gradleProperty`, failing the build
  with a named-property message if either is absent); root `gradle.properties`
  (`jellyboost.versionCode=1`, `jellyboost.versionName=0.1.0`).
- **Plan said:** nothing — `docs/PLAN.md` does not mention version code/name handling or
  Play Store release mechanics anywhere.
- **Done instead:** the two literals hardcoded in the convention plugin (`versionCode = 1`,
  `versionName = "0.1.0"`) move to `gradle.properties` as `jellyboost.versionCode` /
  `jellyboost.versionName`, read at configuration time instead of hardcoded. Values are
  set to `1.0.0` — the user picked 1.0 for the first public release (2026-08-26); the
  three-part form keeps the established scheme. A missing property fails the build by
  name rather than falling back to a silent default.
- **Reason:** Play rejects an upload whose `versionCode` is not strictly higher than the
  last one accepted; a literal buried inside a convention plugin is not where a release
  process looks to bump it before every upload.
## 2026-08-26 — GPL-3.0 distribution compliance: the About section grows a source offer, a licence, and a generated third-party list
- **Scope:** `:core:common` (`Routes.Licence`, `Routes.ThirdPartyLicences`); `:feature:settings` (`SettingsActionRow` in `SettingsRows.kt`, the rebuilt `AboutSection` + `SourceCodeRow` in `SettingsScreen.kt`, new `LicenceViewModel.kt`, `LicenceScreen.kt`, `ThirdPartyLicencesScreen.kt`, `res/raw/gpl_3_0.txt`, six new strings in base + 69 locales plus one `translatable="false"` licence name); `:app` (the AboutLibraries Gradle plugin, two new `composable<…>` destinations, two new `SettingsScreen` callbacks); `gradle/libs.versions.toml`; seven unit tests.
- **Plan said:** nothing. `docs/PLAN.md`'s M9 Settings scope is preferences plus the account, and its About section is a single app-version row; no milestone mentions licensing, attribution, or a source offer.
- **Done instead:** three rows under *App version*. **Source code** opens `github.com/landai-n/jellyboost` with `ACTION_VIEW` and shows that URL as its own supporting line — the URL *is* the offer GPL-3.0 §6 requires, and a row that hides where it goes is a worse offer. **Licence** pushes a screen carrying the app's own licence: the repository `LICENSE` bundled verbatim as `res/raw/gpl_3_0.txt`, never translated and never paraphrased, with a translated sentence above it saying what it grants. **Third-party licences** pushes a generated list of every artifact in the shipped bundle.
- **Why the licence body is a raw resource and not a string:** it is a legal document whose text is the thing being conveyed; a `strings.xml` entry would put it in front of 69 translators and `validate_i18n.py` would then demand 69 translations of it. The screen reflows it — the file is hard-wrapped at ~70 columns, which breaks every line twice on a phone — by joining each paragraph's lines and leaving deeply indented headings alone. `LicenceBlocksTest` pins that the reflow loses no word, and `LicenceViewModelTest` pins that the bundled copy is byte-identical to `LICENSE`, so "verbatim" is a claim with a test behind it.
- **Third-party route: `com.mikepenz:aboutlibraries` 15.1.1 — the preferred option, taken.** Its Gradle plugin applies to `:app`, the module whose resolved graph is the one that ships, and emits `R.raw.aboutlibraries`: 223 artifacts and the full text of six licences, read off the real dependency graph at build time, so the list cannot drift from the bundle. `aboutlibraries-compose-m3` draws it. No conflict with AGP 9.3.1 or Kotlin 2.4.10 arose — 15.1.1 is itself built against Kotlin 2.4.10, and its `org.jetbrains.compose.*` dependencies resolve through Gradle module metadata onto the AndroidX artifacts the Compose BOM already pins, so no second Material 3 enters the classpath. The JSON-plus-hand-rolled-`LazyColumn` fallback was therefore not needed. `:feature:settings` renders whatever raw resource it is handed rather than naming `:app`'s `R`, the same seam `appVersion` already uses.
- **Colours are named rather than defaulted:** `LibraryDefaults.libraryColors()` derives the dialog background, the version chip and the content colour from `libraryBackgroundColor`. Setting that to `Color.Transparent`, so the app's own background shows through, would make the dialog and the chip invisible; all four are therefore passed explicitly. The confirm button takes `android.R.string.ok`, the platform's translated one — the library's own default is the literal string `OK`.
- **Reason:** the app is GPL-3.0 and is headed for the Play Store. §4 requires the licence to be conveyed with the binary, §6 requires the corresponding source to be offered, and the dozens of Apache-2.0 AndroidX artifacts in the bundle each require their notice. None of the three had any surface in the app.
- **Tests:** seven added, none weakened. `LicenceViewModelTest` — the bundled text reaching the screen as paragraphs; an unreadable resource leaving the screen empty rather than taking the process down (permanent, not transient: a packaged resource that will not read will not read on a retry); and the byte-identity pin above. `LicenceBlocksTest` — headings standing alone, hard-wrapped prose joining, blank lines separating, and the whole 35 KB document surviving the reflow word for word. The three new rows are Compose semantics, which no unit test here can see; `:feature:settings` stays on `a11y-scaffolding-allowlist.json` and that debt is unchanged rather than newly incurred.
## 2026-08-28 — the build entry point becomes `gradlew-remote`, a delegating wrapper living outside the repo
- **Scope:** `.claude/skills/verify/SKILL.md`, `.claude/skills/milestone/SKILL.md`,
  `CLAUDE.md` (Build environment, subagent note), `README.md`, `docs/PLAN.md:14,30`,
  new `scripts/check_build_entrypoint.py` wired into `/verify` and
  `.claude/hooks/pre-commit-gate.sh`. The wrapper itself, its provisioning script, and
  every host detail live outside the repo, next to `env.sh`.
- **Plan said:** `docs/PLAN.md:30` — "`/verify` — `./gradlew ktlintCheck detekt
  testDebugUnitTest assembleDebug`; fix failures, never weaken tests to pass (use /diverge
  if a test is wrong); touch `.claude/state/last-verify` on green." And `docs/PLAN.md:14` —
  "Java toolchain 21 (env: `source \"../env.sh\"`)". The milestone skill's install step
  named `adb install`/`./gradlew installDebug`.
- **Done instead:** every documented Gradle invocation goes through `gradlew-remote`, a
  wrapper that sources `env.sh` itself (resolving the main checkout via git's common dir,
  which also fixes `source "../env.sh"` being silently broken from worktrees), runs the
  build on a workstation over rsync+SSH when one is reachable, and `exec`s the local
  `./gradlew` otherwise. Device-bound tasks (`install*`, `connected*`, baseline profile)
  always run locally. The milestone install step becomes remote `:app:assembleDebug` +
  local `adb install -r` of the pulled APK — debug-keystore parity between the two
  machines is part of provisioning, so the signatures match. A new gate,
  `scripts/check_build_entrypoint.py`, asserts the verify skill, `CLAUDE.md`, and
  `docs/PLAN.md` all name the same single entry point and that its name can never be a
  hostname or path.
- **Reason:** builds move to a much larger machine when it is on the LAN, without giving
  up offline work. The identifier rule (governance #5) forbids the workstation's
  host/user/IP anywhere in the tree, which forces the wrapper, its config, and its setup
  notes out of the repo; the repo learns exactly one neutral token, the command name. The
  wrapper streams remote Gradle output verbatim (one remote→local path substitution, which
  cannot touch a verdict line), so the `/verify` doctrine — judge only by
  `BUILD SUCCESSFUL`/`BUILD FAILED` — and the mtime-based commit gate are unaffected: the
  push only reads the tree, and the pull writes only under gitignored `build/` outputs.

## 2026-08-28 — the downloads presentation wave: an artist column, a sectioned queue, album headers that carry the cover, and an always-visible cast button
- **Scope:** `core/database/entities/DownloadEntity.kt`, `DatabaseConstants.kt`, `JellyfinDatabase.kt`, `core/database/schemas/12.json`, `core/database/dao/DownloadDao.kt`; `data/downloads/impl/DownloadEnqueuer.kt`, `data/downloads/impl/DownloadRepositoryImpl.kt`, `data/downloads/DownloadedMetadataRefresher.kt`, `data/downloads/model/DownloadItem.kt`; `feature/downloads/{DownloadsUiState,DownloadsViewModel,DownloadsScreen,DownloadRows}.kt`; `player/ui/CastRouteButton.kt`, `player/cast/CastAvailability.kt`, `app/AppActions.kt`.
- **Plan said:** `docs/PLAN.md:76` specifies the Downloads screen as "*Downloaded* tab (grouped, sizes, delete) + *Queue* tab (progress %, speed, pause/resume/cancel, reorder)" — the queue is a flat reorder list with no grouping of any kind. The plan's `DownloadEntity` sketch names no artist, and nothing in it says what a group header draws. The 2026-08-26 entry above added the kind sections and folding to the *Downloaded* tab only, and left the queue flat.
- **Done instead — five user-directed changes (2026-08-28):**
- **1. `artistName` on the download row.** Database v11 → v12, still an `@AutoMigration`; nullable, no default. The enqueuer writes `albumArtist` where it is non-blank and the credited `artists` otherwise (blankness tested **per operand**, or a whitespace `albumArtist` swallows the fallback and the `IS NULL` backfill guard re-derives that same `null` for good); the metadata refresh fills older rows through **two** SQL-guarded statements — the existing `WHERE itemType IS NULL` one, extended, plus a new `backfillArtist` guarded on `WHERE artistName IS NULL`. The second exists because the column is younger than the first guard: a row stamped between the two has an `itemType` and no artist, so the grouping statement can never reach it, and the `IS NULL` test is what stops it overwriting a value an enqueue wrote. `DownloadItem.artistLine` resolves column → cached item, the same order `kind` uses.
- **2. The queue takes the same kind sections as the *Downloaded* tab** (`QueueSection`, `showQueueKindHeaders`), in the same `SECTION_ORDER` and under the same `KindHeader`. **Nothing in the queue folds** — an active transfer must never be hidden behind a header, which is why `QueueSection` is a flat list rather than a `DownloadGroup`. The flat `queue` list is untouched: the stats, the bulk targets and the reorder arithmetic all index into it. Reorder therefore changed too — up/down now targets the **nearest same-kind neighbour**, since swapping with a neighbour of another kind would leave the row exactly where it was drawn and reorder another section instead; no same-kind neighbour in that direction is a no-op, not a clamped move. That neighbour reaches `DownloadRepository.move` as an **id** — see the correction entry of the same date, which is where the reasoning for that lives.
- **3. A music group header carries the album cover and the artist; its track rows drop their artwork.** Both are taken from the first row that has one, so a track whose metadata refresh has not landed cannot blank the header. Series groups are deliberately unchanged: an episode still differs per row and belongs to that row, so hoisting one would misrepresent the rest. Loose tracks in the headerless catch-all keep their own art — no header carries it for them.
- **4. The queue row's status line no longer shares the title's line.** The non-compact tier put title and status in one `Row`, and the size·speed·ETA string is long enough to starve the title to a few characters on a portrait tablet, which is wide enough to get that tier. Both tiers now stack title / progress / status, with only the type scale still chosen by width. The row's `clearAndSetSemantics` description already carried title, percent and status and is unchanged.
- **5. The cast button is always visible** in every state but `CastDeviceState.Unavailable`. It used to stay attached but `INVISIBLE` while `NoDevices` held, which still occupied its 48dp frame and left a hole between the connection-status icon and SyncPlay — permanently, when offline. A tap with nothing discovered opens the standard chooser, which says so itself. The `Unavailable` guard is untouched: it is what lets one APK ship to a device without Play services, and the only thing keeping a GMS class off that device's classpath. The old chicken-and-egg — an attached `MediaRouteButton` is what registers route discovery — is now satisfied unconditionally. Both call sites (the app action cluster and the player controls) pass `glassContainer = true` and get the same treatment, so the sibling does not diverge.
- **Reason:** user direction 2026-08-28, five complaints in one pass — the music group header named only the album, the same cover was repeated on every track row under it, the queue had none of the *Downloaded* tab's structure, the queue row's status crowded its title unreadably on a portrait tablet, and the cast placeholder made the offline-mode icon look separated from the rest of the cluster. The artist is added at the **data layer** rather than reconstructed in Compose from the joined item, which is the house rule and the same cause the 2026-08-26 entry records: a column survives a wiped item cache, a UI heuristic over a lossy join does not.
- **Tests:** none weakened. Added — `SchemaMigrationTest` (v11 → v12 purely additive, `artistName` nullable with no default, no table or index moved); `DownloadEnqueuerTest` (the album artist recorded, the `artists` fallback, a blank credit recorded as none, a film recording none); `DownloadedMetadataRefresherTest` (the extended grouping write, the second statement reaching a row stamped before the column existed, a blank credit written as `null`, and the existing "a row an enqueue already stamped keeps every column" case extended to cover the artist guard); `DownloadRepositoryImplTest` (the grouping columns reaching the row that draws the heading); `DownloadRowsTest` (`artistLine`'s column → cached-item order, several artists joined, a blank column read as absent); `DownloadsUiStateTest` (the album header's subtitle and artwork, one row missing metadata not blanking them, a series header carrying neither, plus the queue's section order, in-section order, one-kind-no-labels, empty queue, and the flat queue left untouched); `DownloadsViewModelTest` (a move skipping a different-kind neighbour in both directions, and a no-op at either edge of a section). `@Suppress("LargeClass")` added to `DownloadRepositoryImplTest`, matching `DownloadsViewModelTest`'s existing one and the house rule of a targeted suppression over a raised global threshold. The layout halves — the stacked queue row, the header thumbnail, the hidden track art, the drawn-in-every-state cast button — are Compose semantics no unit test here can see; `:feature:downloads` remains on `scripts/a11y-scaffolding-allowlist.json` and that debt is unchanged rather than newly incurred.

## 2026-08-28 — the queue move takes a target **id**, not an index (corrects the entry above)
- **Scope:** `data/downloads/DownloadRepository.kt` (the `move` contract), `data/downloads/impl/DownloadRepositoryImpl.kt`, `feature/downloads/DownloadsViewModel.kt`, `docs/features/downloads.md`; five new repository cases and two new ViewModel cases.
- **Plan said:** nothing about the reorder's transport; `docs/PLAN.md:76` says only "reorder". The entry above introduced same-kind reordering and claimed the neighbour's index in the flat queue "leaves the other sections' relative order intact".
- **The claim was false, and an adversarial review of the branch found it.** There are **two** queue orderings and they are different lists: `DownloadsUiState.queue` is `toQueue()` — every unfinished row, `ERROR` and `CANCELLED` included — while `DownloadRepositoryImpl.move` reinserted at that integer into `DownloadDao.pending()`, which filters to `QUEUED`/`DOWNLOADING`/`PAUSED` because that is what the engine picks work from. One failed row at or above the target makes the same integer name two different rows. Two verified traces: `[trackE ERROR, trackA, trackB]` → `moveUp(trackB)` reinserted trackB exactly where it already was and wrote nothing; `[trackA, movieE ERROR, movieM, trackB]` → `moveDown(trackA)` aimed at the wrong row entirely.
- **Done instead:** `move(itemId, targetItemId)`. The ViewModel names the same-kind neighbour by **id**; the repository resolves the insertion index against **its own** `pending()` snapshot. The id doubles as the identity guard the check-then-act rule asks for — a target that finished, failed or was cancelled between the tap and the read is absent from the snapshot, so there is no place left to take and nothing is written. That is a no-op rather than a failure: the row the user aimed at has already left the list they aimed at it in. `DownloadDao.pending()`'s status filter is deliberately **not** touched — the download engine reads it.
- **The invariant is now written to what the code holds:** the moved row ends up where the named row was, and the rows the renumber covers keep their relative order. It does **not** extend to rows outside that set — a failed row keeps its stale `queuePosition` while the pending rows are renumbered from zero, so its place relative to them can still shift. That behaviour predates these sections and is left alone here rather than widened into an engine-ordering change; it is named in `docs/features/downloads.md` instead of being papered over.
- **Four smaller findings from the same review, fixed in the same batch:** (a) blankness in the artist expression was tested *after* the elvis in **both** mirrored writers, so `albumArtist = "  "` swallowed a perfectly good `artists` list — and permanently, since `backfillArtist`'s `artistName IS NULL` guard re-derives the same `null` on every later pass; both now test per operand. (b) `DownloadItem.artistLine`'s cached-item fallback read only `item.artists`, dropping the `item.albumArtist` the mapper populates and inverting the writers' own order; it now mirrors them. (c) `downloadedGroup` emitted two different node shapes under one `DOWNLOADED_ROW` content type, so one reuse pool held both; artless rows get their own constant. (d) `DownloadGroupCache` had no pin for the newly header-drawn artist, so nothing would have caught a future cheap-signature "optimisation" stranding it.
- **Reason:** an index is only meaningful in the list it was taken from, and this one crossed a boundary between two projections of the same table. The fix is the house rule applied literally — check-then-act on shared state needs an identity guard — and it removes the coupling rather than compensating for it.
- **Tests:** none weakened. `DownloadRepositoryImplTest` — the renumber-from-zero and land-at-the-end cases rewritten onto the id contract (same assertions, same behaviour pinned), plus a failed row above the target no longer costing the move, a failed row between the movers not sending the mover to a stranger's place, and a vanished target writing nothing. `DownloadsViewModelTest` — the three existing move cases now assert the id, plus both review traces. `DownloadEnqueuerTest` / `DownloadedMetadataRefresherTest` — the missing blank-`albumArtist`-with-`artists` cell in each writer. `DownloadRowsTest` — album artist outranking track artists in the fallback, and an album-artist-only item still credited. `DownloadGroupCacheTest` — an artist arriving invalidating the memoised sections and reaching the header.

## 2026-08-28 — the adversarial review becomes a gate at the end of every feature/fix wave
- **Scope:** new `.claude/skills/adversarial-review/SKILL.md`; `CLAUDE.md` Workflow expectations. Process only — no code.
- **Plan said:** nothing. The plan's quality gates are the mechanical ones (`/verify`'s five Gradle tasks, the guardrail scripts, the instrumented suite at DoD); review of a finished wave was ad hoc.
- **Done instead:** the multi-agent adversarial review that has now run twice — parallel reviewer lenses over the wave's diff, every finding verified by a refute-biased skeptic, only confirmed findings block — is a named gate, run once per feature/fix wave before its branch merges (or before the final checkpoint on main). The two runs to date confirmed 12 findings with 0 refuted against trees `/verify` had passed green, including an index crossing two projections of the queue table and a freshness key that a common write path never bumps.
- **No duplicated checks, by construction:** the skill carries an ownership table — formatting/style to ktlint, thresholds to detekt, regressions to the unit suite, static a11y to `:app:lintDebug`, hazard patterns/identifiers/docs/redaction/scaffolding/entry point to the six scripts, comment voice to the pre-commit hook, runtime semantics to the instrumented suite — and reviewer prompts must instruct agents to skip those classes. The gate owns only the audit-checklist classes no tool catches (cross-projection identity bugs, unfixed siblings, failure misclassification, lifetime mistakes, per-tick cost, untested doc claims). Its scope boundary against `/checkpoint` is also explicit: checkpoint is per sub-task, this is per wave.
- **Wiring caveat, stated rather than hidden:** the gate needs model access, so unlike every other gate it cannot be enforced by `pre-commit-gate.sh` or CI — `CLAUDE.md` is its wiring, and "merged without review" is to be treated like "committed without verify". If a hook-enforceable proxy ever becomes possible (e.g. a merge-commit marker), it should be added then.
- **Reason:** user direction 2026-08-28 ("Make the adversarial review a gate at the end of a feature/fix. Make sure we are not duplicating a check"), and the evidence above — the semantic defect classes have a 12-for-12 confirmation rate precisely where the mechanical gates are blind.

## 2026-08-28 — the series group header joins the music treatment: the season's poster and its name
- **Scope:** `data/downloads/model/DownloadItem.kt` (`seasonArtworkUrl`), `data/downloads/impl/DownloadRepositoryImpl.kt` (`SeasonArtworkCache`); `feature/downloads/{DownloadsUiState,DownloadsScreen}.kt`; `docs/features/downloads.md`. Extends the *downloads presentation wave* entry of the same date, whose point 3 deliberately left series headers alone.
- **Plan said:** nothing about what a group header draws; `docs/PLAN.md:76` specifies only a "*Downloaded* tab (grouped, sizes, delete)".
- **Done instead:** a **series** header now carries the same two slots the album header got — the **season poster** where the cover goes and the **season name** where the artist goes. Its episode rows keep their own artwork, which is where the parallel stops: an album's tracks all repeated the header's one cover, while an episode still differs per row. The name is the server's `seasonName`, never a `"Season $n"` composed here — the server has already localised it, and composing one would be a template string invisible to the `MissingTranslation` gate and owed a 69-locale pass; **no new strings**. A group is keyed by *series*, so it can hold several seasons: the distinct names are joined with `·` in season order (`parentIndexNumber`, unnumbered last) and the poster is the **first** of them, the season the unfolded list opens with — one thumbnail cannot honestly stand for four. A group no row's season reached keeps exactly its previous one-line header. The header draws both kinds' thumbnails at one square size, so a portrait poster is centre-cropped rather than giving the header a second geometry; `GroupHeader` itself is unchanged but for its KDoc.
- **Resolved at the data layer, not in Compose:** the season's poster is not on the episode (its `primaryImageUrl` is the still), so `DownloadRepositoryImpl` gains a `SeasonArtworkCache` — a second `DownloadMetadataCache` over the season parent rows `DownloadedMetadataRefresher` and `DownloadEnqueuer` already write, memoised on the same `cachedAt` key — and lands the answer on `DownloadItem.seasonArtworkUrl`. One extra narrow `getCacheKeys` per emission, no blob parse while nothing changed, and **no** probe at all for a list with no episode in it. A season row gone from the cache degrades to a header without a poster, never to a wrong one. A per-row lookup was refused for the reason the item join was: this flow re-reads on every throttled progress write, two to six times a second.
- **Reason:** user direction 2026-08-28, after they confirmed the music style — do the same for series, keep the per-row image because episodes genuinely differ, use the season image in the header, and put the season where the artist goes. The house rule that a UI heuristic must not stand in for a lossy join is why the poster is a field on the row rather than something Compose digs out of the joined item.
- **Tests:** none weakened. `DownloadsUiStateTest` — the season line and poster on a single-season group, the poster being the season's while the row keeps its own still, several seasons joined in season order with the first season's poster, an unnumbered season sorting last, one episode still missing its season not blanking the header, a cached-away season costing the poster but not the line, and a series no row's season reached keeping its one-line header; the pre-existing "a series header carries neither" case is kept and renamed to what it now pins — that neither the artist column nor the row's own artwork may reach a series header. `DownloadRepositoryImplTest` — the season join, a wiped season row answering `null`, a season written after the screen opened reaching rows already on it, and a list with no episode making no season query. `DownloadGroupCacheTest` — a season poster arriving invalidating the memoised sections and reaching the header, the sibling of the artist pin. The layout half (a square-cropped portrait poster in the header) is a Compose semantic no unit test here can see; `:feature:downloads` stays on `scripts/a11y-scaffolding-allowlist.json` and that debt is unchanged rather than newly incurred.
- **Correction (same date, from the adversarial review):** the rationale written above and in the KDoc — that the first season is "the one the unfolded list opens with" — was **false**. Rows inside a group sort by episode *title*, so the list can perfectly well open on a Season 2 episode; the multi-season test proves it. The behaviour is unchanged and still correct, but its reason is that the **lowest-numbered** season makes the choice canonical and stable, where "whichever the list opens with" would change the header's poster every time an episode is added or deleted. Corrected in `DownloadsUiState.kt`, `DownloadsUiStateTest.kt` and `docs/features/downloads.md`.

## 2026-08-28 — `items.revisedAt`: a freshness key of its own, because `cachedAt` is deliberately not one
- **Scope:** `core/database/entities/ItemEntity.kt` (`revisedAt`, `ItemCacheKey`), `DatabaseConstants.kt`, `JellyfinDatabase.kt`, `core/database/schemas/13.json`, `core/database/dao/ItemDao.kt`; `data/cache/ItemEntityMapper.kt`, `data/cache/BrowseCacheWriter.kt`, `data/downloads/DownloadedMetadataRefresher.kt`, `data/downloads/impl/DownloadRepositoryImpl.kt`.
- **Plan said:** nothing about cache-freshness keys; `docs/PLAN.md` specifies the Room cache but not how a decoded blob is memoised.
- **The bug an adversarial review of the series-header branch found.** `DownloadMetadataCache` (and so the new `SeasonArtworkCache`) keyed its memo on `cachedAt`, under a KDoc claiming that column "is bumped by every write to an `items` row and by nothing else". It is not: **two** writers deliberately carry the *old* `cachedAt` across an in-place rewrite — `DownloadedMetadataRefresher.store` and `BrowseCacheWriter.mergeRows` — precisely so a bulk repair or a browse write-through cannot reshuffle the offline "recently downloaded" order. That makes the commonest delivery path invisible to an open subscription: the enqueue caches a lean season row, the refresh later replaces it with the real artwork under the same `cachedAt`, and the screen keeps the blob it decoded first until the user leaves and comes back. The comment described code that did not exist, which is the audit's own recidivist class.
- **Done instead — fixed at the data layer, not in the memo:** a new `items.revisedAt` column, `NOT NULL` with a SQL default of `0`, stamped by **every** upsert path. That comes free rather than by discipline: all three writers build their rows through `ItemEntityMapper.toEntity`, which now sets `revisedAt` from the write time it is handed, and both preserving writers move `cachedAt` back with a `copy` that leaves `revisedAt` alone. `cachedAt` keeps its one job (the recency ordering) and stops pretending to a second. `getCacheKeys` selects both columns — still no `dto`, so the steady-state probe is as narrow as before — and the memo compares `revisedAt`. Database v12 → v13, still an `@AutoMigration`; the epoch default is the honest reading of a pre-v13 row and earlier than any real write, so the first rewrite after an upgrade invalidates whatever was held.
- **Deliberate over-invalidation:** `BrowseCacheWriter` advances `revisedAt` even where it preserves a download's rich blob, so an identical blob is occasionally re-decoded. That costs one parse which `distinctUntilChanged` then absorbs; the opposite error — a memo holding a blob that is gone — does not resolve itself at all.
- **Reason:** the house rule that a lossy column is fixed by adding the right column rather than by a heuristic over it, applied to a *sibling* bug the series header only exposed. The item cache had it too, so this heals both at once rather than patching the season path alone.
- **Tests:** none weakened. `SchemaMigrationTest` — v12 → v13 purely additive on `items`, `revisedAt` `NOT NULL` with default `0`, no table or index moved. `ItemEntityMapperTest` — the write time stamped onto `revisedAt`, which is what makes the one-place invariant hold. `DownloadedMetadataRefresherTest` — an in-place rewrite preserving `cachedAt` *and* advancing `revisedAt`, the two halves asserted on the same row (its `entity` stand-in mirrored the real mapper, which it had silently stopped doing). `BrowseCacheWriterTest` — the same pair on the write-through path. `DownloadRepositoryImplTest` — the season rewritten in place reaching an open screen (the case that was falsified), the existing "a rewritten item row is read again" case re-pointed at `revisedAt` with its `cachedAt` deliberately held still, plus the season join's steady-state cost: no re-parse across twenty progress writes, two key probes per emission and two row reads in total.

## 2026-08-28 — M14 scope extension: multi-server, collections, chapters, theming, gestures
- **Scope:** `docs/PLAN.md` (milestones), `STATUS.md`, `README.md`; upcoming work across `:core:ui`, `:core:network`, `:core:database`, `:data`, `:player`, `:feature:*`.
- **Plan said:** "NOT v1 (don't preclude): … multi-server UI …"; dark theme only ("Dark only by design; a light scheme is out of scope for v1", `Theme.kt`); collections/BoxSets unplanned; chapters fetched but deliberately not surfaced ("player chapter ticks" under *deliberately not built*, `docs/features/design-system.md`); player gestures limited to the M9 set (vertical brightness/volume swipes, double-tap seek).
- **Done instead:** added milestone **M14 — Breadth & theming**: multi-server + account switching, BoxSet collections, chapter UI in the player, light theme + Material You dynamic color, pinch-to-zoom and horizontal swipe-seek gestures, and a styled ASS/SSA subtitle-rendering spike.
- **Reason:** user direction 2026-08-28 — round out everyday client breadth now that the offline core and the three approved scope extensions (SyncPlay, Cast, Music) have all landed. Every M14 item was previously "don't preclude" or an explicitly recorded deferral, so none contradicts an architectural decision; the multi-server schema (`ServerEntity`/`ServerAddressEntity`) and the fetched-but-unsurfaced `ChapterInfo` were built for exactly this. Staying out of scope: Android TV, and any player-engine swap (the ASS spike decides an approach within ExoPlayer or records transcode burn-in as the accepted limit).

## 2026-08-28 — M14 track 4: Material You supersedes the pinned brand primary while the user has it on, and the splash stays dark-locked
- **Scope:** `core/ui/theme/Theme.kt` (`JellyfinTheme(themeMode, dynamicColor)`, `JellyfinLightColorScheme`, `LocalIsLightTheme`), `core/ui/theme/JellyfinColors.kt` (`JellyfinLightColors`), `core/ui/theme/PageInk.kt`, `GlassDefaults.kt`, `JellyfinGradients.kt`; `app/src/main/res/values/themes.xml` (unchanged, deliberately).
- **Plan said:** two things, from different places. docs/PLAN.md M14 track 4 asks for "a full light `ColorScheme` beside the dark one, optional Material You dynamic color on API 31+, theme preference (system/dark/light + dynamic toggle) in Settings", and says "every screen incl. player overlays and the download badges must resolve in both schemes". DECISIONS 2026-08-01 ("primary action buttons are white, colorScheme.primary stays #00A4DC") pins the brand primary against the M3 scheme, "for progress, selection, accents and links".
- **Done instead:** two narrow supersessions of that pin, and one exception to "every screen".
  (1) **Dynamic colour replaces the pinned primary while it is on.** `dynamicDark/LightColorScheme` derives *every* role from the wallpaper, primary included; there is no version of Material You that keeps `#00A4DC`. Rather than half-apply it — wallpaper backgrounds under a brand accent, which reads as a bug — the toggle hands the whole scheme over, and **defaults to off**, so the pinned primary remains what the app ships with and what every screenshot and doc describes. The 2026-08-01 pin stands for the default build; it is superseded only for a user who has explicitly asked for their wallpaper's palette. Below API 31 the toggle is not shown and the flag is ignored.
  (2) **The light scheme darkens the brand hues rather than reusing them.** `#00A4DC` measures 2.67:1 on the light page and `#AA5CC3` 3.89:1, both under the 4.5:1 WCAG 1.4.3 asks of the body text and links the pin exists to colour. `JellyfinLightColors.Primary`/`Secondary` keep the hue and saturation and take the lightness down to `#00769E` (4.79:1) and `#6B2F7F` (8.37:1). The pinned *identity* survives; the pinned *hex* cannot, on a ground it was never measured against.
  (3) **`themes.xml` and the splash theme stay dark-locked, permanently.** They draw before Compose exists and before DataStore can answer, so there is nothing to read a preference from; `Theme.Jellyboost.Starting` also force-sets `windowLightStatusBar=false` precisely to stop `Theme.SplashScreen`'s DayNight parent following the *system* independently of the app. A light-mode user therefore sees one dark splash frame before the app paints. This is the player-scrim precedent applied to the window layer, not a gap to close later.
- **Reason:** M14 track 4 asks for dynamic colour by name, and dynamic colour is all-or-nothing by construction; making that explicit here is cheaper than a future audit finding a doc saying the primary is pinned and a build where it is not. The light hues are forced by the same contrast arithmetic the dark palette's KDoc already documents.
- **Tests:** none weakened. `ContrastRatioTest` gains a light-scheme counterpart for every scheme-dependent pair it already asserted — palette roles, the ghost border, the focus ring, both progress tracks, the chip and pill inversions, the banner, and the glass chrome measured over the *darkest* frame rather than the brightest, because the light fill is additive and its worst case flips. Its mirror list is re-pointed at the new `pageInk`/scheme-derived declarations and gains the two over-media discs (`PlayerControls.OVER_MEDIA_DISC`, `NowPlayingScreen.OverMediaDisc`), which pin the claim that those two stay literal white in both schemes. `DataStoreAppPreferencesTest` covers `themeMode`/`dynamicColorEnabled` (default, round-trip, unknown stored name degrading to `SYSTEM`, emission per change).

## 2026-08-28 — M14 track 6: libass arrives as `ass-media` 0.5.1 **without** moving Media3 off 1.9.0
- **Scope:** `gradle/libs.versions.toml` (`libassAndroid`, `libass-media`, `androidx-media3-effect`), `player/build.gradle.kts`, `app/proguard-rules.pro`.
- **Plan said:** M14 track 6 — "styled subtitle rendering under ExoPlayer (e.g. a libass-backed renderer) … implementation only if it requires no player-engine swap". DECISIONS 2026-07-28 pins Media3 to whatever `org.jellyfin.media3:media3-ffmpeg-decoder` has a build for.
- **Done instead:** `io.github.peerless2012:ass-media:0.5.1` on the existing Media3 1.9.0, with `androidx.media3:media3-effect:1.9.0` declared to keep the graph on one version. **No Media3 bump.**
- **Reason — the bump was authorised and turned out to be unnecessary, then unavailable.** The research brief recorded ass-media 0.5.1 as "built against media3 1.11.0"; that is jellyfin-androidtv's own catalog, not the library's. `ass-media-0.5.1.pom` on Maven Central declares `media3-exoplayer`, `media3-ui` and `media3-effect` at **1.8.0**, so 1.9.0 satisfies it by ordinary Gradle resolution. Checked the other way too: `media3-ffmpeg-decoder`'s latest published version is still `1.9.0+1` (Maven Central metadata, `lastUpdated` 2025-12-29), so a 1.11.0 bump would have had no matching decoder build and the 2026-07-28 pin forbids it regardless. Smallest working combination wins, and it is the one already on disk.
- **Binary compatibility, verified rather than assumed:** every `androidx.media3.*` method reference in `ass-media-0.5.1.aar`'s bytecode (74 of them) was resolved against the media3 1.9.0 jars — 70 land directly on the named class and the remaining four (`Player.addListener`, `Player.getApplicationLooper`, `View.addView`, `View.getContext`) on supertypes. `AssRenderersFactory` implements `createSecondaryRenderer`, which 1.9.0's `RenderersFactory` has.
- **The one R8 rule this needs:** `AssMatroskaExtractor` reads `MatroskaExtractor.extractorOutput` and `MatroskaExtractor.subtitleSample` through `Class.getDeclaredField` **in a static initialiser**, and ass-media's `proguard.txt` is empty. Unkept, embedded-ASS MKV playback would fail with an `ExceptionInInitializerError` in release builds only. Both field names verified present in media3 1.9.0; the keep rule is in `app/proguard-rules.pro`. `ass-kt` (the native half) ships its own consumer rules covering all six JNI-visible types, so nothing is repeated for those.
- **Licensing:** bindings MIT; the natives statically linked into `libass.so` are ISC (libass), FTL/GPLv2 (FreeType), "Old MIT" (HarfBuzz), zlib (libunibreak, libpng), MIT (expat), BSD-like (fontconfig) and LGPL-2.1+ (FriBidi). All compatible with our GPL-3.0; no FFmpeg and nothing patent-encumbered. The AboutLibraries disclosure picks it up from the resolved graph automatically.
- **Size:** `ass-kt` ships four ABIs — arm64-v8a costs 3.04 MB `libass.so` + 17 KB `libasskt.so` (+ 1.25 MB `libc++_shared.so`, already in the APK via the ffmpeg decoder). That is **~+3 MB per ABI**, and because this build declares no `abiFilters` and no ABI split, ~+12 MB on the universal debug APK. Paid whether or not the preference is on: the `.so` is packaged, it is simply never loaded.

## 2026-08-28 — M14 track 6 verdict: styled ASS/SSA ships, default off, device validation owed
- **Scope:** `core/datastore` (`styledAssSubtitles`), `feature/settings` (switch + 69 locales), `player/session/AssSubtitleSupport.kt`, `player/session/AssMergeCompat.kt`, `ExoPlayerHandle`, `PlayerViewModel`, `PlayerScreen`, `gradle/libs.versions.toml` (`libass-kt`), `player/build.gradle.kts`, `docs/PLAN.md`, `docs/features/playback.md`, `docs/notes/m14-ass-libass-spike.md`.
- **Plan said:** M14 track 6 — "styled subtitle rendering under ExoPlayer … outcome recorded in DECISIONS, implementation only if it requires no player-engine swap". DoD: "spike verdict logged".
- **Done instead — the verdict, and one correction to the plan's own premise:**
  1. **Feasible, no engine swap.** `ass-media` is a pure Media3 extension: `AssRenderersFactory` *wraps* the existing `DefaultRenderersFactory` (and appends a `NoSampleRenderer`, leaving the ordinary `TextRenderer` in place), `AssSubtitleParserFactory` claims only `text/x-ssa` and delegates every other format to `DefaultSubtitleParserFactory`, and `AssSubtitleView` is a child of the `SubtitleView` already inside our `PlayerView`. ExoPlayer, the ffmpeg decoder extension, `MediaSession`/`PlaybackService`, `media3-cast` and the device profile are all untouched. The DoD's "no player-engine swap" condition is satisfied on the strictest reading.
  2. **Implemented as an experimental, default-off toggle**, matching jellyfin-androidtv's `libass_enabled` and *not* Wholphin's enabled-by-default. Rendered at `AssRenderType.OVERLAY_OPEN_GL`: full animation, HDR-safe (`EFFECTS_*` are not — androidx/media#723), rasterised off the UI thread.
  3. **`docs/PLAN.md`'s framing was imprecise and is corrected in this commit.** The blurb read "versus today's transcode burn-in". Burn-in is not the baseline: `DEFAULT_DIRECT_PLAY_ASS` has been `true` since M5, ASS/SSA is direct-played, and `Encode` only happens when the file is already transcoding for an unrelated reason. The real comparison is against Media3's `SsaParser`, which keeps alignment, two colours, font *size*, B/I/U/S and `\pos`/`\move`/`\an` and strips font family, karaoke, animation, clipping, rotation, margins and MKV font attachments (verified against `SsaStyle.java`; ExoPlayer#8435 open and low-priority since 2021, no SSA work in media3 1.9–1.11).
- **Reason:** doing nothing was not neutral — the built-in subset is frozen upstream — and the integration risk, not the library choice, is what the research flagged. Shipping it off-by-default puts the code in the tree where the owed device walk can exercise it, without changing a single install's behaviour until that walk passes.
- **Deliberately not touched:** `DeviceProfileBuilder.subtitleProfiles` and its `hlsTextSubtitles` branch (the 2026-08-21 subtitle-drift fix depends on it — ASS on the transcode path stays VTT, so libass buys nothing there and could only reopen the drift bug); `CastPlayerHandle` (a separate `PlayerHandle` with no local surface — libass is unreachable from it, and the receiver renders its own subtitles); `TrackSelectionController` and the `external:<index>` id scheme.
- **Id collision, resolved by reading the module rather than the README.** `ass-media`'s README asks for numeric `SubtitleConfiguration` ids "128 or bigger". The actual constraint is its `availableTracks` map, keyed on `Format.id` across embedded (numeric MKV track numbers) *and* side-loaded tracks; `external:<index>` cannot collide with an MKV track number, so the scheme is kept and both `TrackSelectionControllerTest` and `ExoMediaSourceFactoryTest` pass unweakened and unedited.
- **A real ceiling found in the module, and guarded.** `updateTrack()` matches `selectedFormat.id.substringAfter(":")` against the key it stored at parse time, i.e. it strips exactly **one** merge prefix. `MergingMediaPeriod` adds one prefix per merge, and an item with audio sidecars *and* side-loaded subtitles is merged twice (`0:1:external:2`) — no match, and because a non-`CUES` render type hands the `TextRenderer` an `AssNoOpSubtitleParser`, the result would be **no subtitle at all**, not a fallback. `styledAssSurvivesMerge` detects that shape and builds those items with the plain factory: unstyled, but on screen. That combination is a downloaded multi-audio item with subtitle sidecars, which is exactly the anime case the feature targets, so the guard is not theoretical.
- **Failure classification:** a libass load failure is **permanent** for the process (missing ABI, stripped release, refused GL stack) and has a working alternative, so it degrades to `SsaParser` with a warning and never fails the playback; `AssHandler.ass` is touched at creation to force `System.loadLibrary` there rather than at the first subtitle sample. `runCatchingUnlessCancelled` throughout.
- **Size:** ~+3 MB per ABI, unchanged from the dependency entry above and paid whether or not the switch is on — the `.so` is packaged, it is simply never loaded.
- **Still owed, and the feature stays experimental until it is walked** (the seven checks are spelled out in `docs/notes/m14-ass-libass-spike.md`): (1) styled ASS **visible at all** on the production `PlayerView`/`SurfaceView` path at `OVERLAY_OPEN_GL` — the Wholphin #1049 revert was exactly this failure, and it is pass/fail for the feature; (2) embedded MKV ASS with **attached fonts**, animation and karaoke; (3) an external `.ass` sidecar from the download path, with the `external:<index>` mapping intact and the double-merge guard confirmed; (4) **sign-timing offset** measured against server burn-in, quantifying libass-android #71 / androidx/media#2289 (closed upstream as *wont fix: infeasible*) on this hardware; (5) no regression on the **HDR/HEVC** path against the tablet's decoder limits (no Main 10 HEVC, hardware decode capped at 2560x1440); (6) **stability** under surface resize, orientation change, PiP enter/exit, mid-playback track switching, plus a memory check with `maxRenderPixels`; (7) **cast-path inertness** with the switch on, in both transfer directions. If (1) or (4) fails, the honest outcome is to downgrade to *do not implement* and record that here.
- **Tests:** none weakened. New: `AssMergeCompatTest` (four cases pinning the double-merge guard, including the shape that would otherwise render nothing); `DataStoreAppPreferencesTest` gains default / round-trip / emission for `styledAssSubtitles`; `SettingsViewModelTest` gains the write-through and the default-off projection. `PlayerViewModelFixture` and `PlayerViewModelCastTest` construct an `AssSubtitleSupport` whose preference is off, so no test ever asks for a native library.
## 2026-08-28 — M14 track 1: offline layer is single-identity; "schema-ready" claim corrected, prerequisite workstream enlarged
- **Scope:** `docs/PLAN.md` (M14 track 1 wording), `docs/notes/m14-multiserver-design-brief.md` (engineering context, surfaces list, backend workstream); the future backend work touches `core/database` (`UserDataDao`, `DownloadDao`, `DownloadEntity`, `ItemEntity`, `UserDataEntity`, `LibraryViewEntity`), `data/userdata` (`UserDataSyncer`), `data/downloads` (`DownloadedMetadataRefresher`, queue), `core/network` (`SessionRepository`, `SessionGate`).
- **Plan said:** "surface the schema-ready `ServerEntity`/`ServerAddressEntity` in UI … tokens stay per-user in `SecureCredentialStore`; Room user data is already keyed by userId, so watch state survives switching."
- **Done instead:** docs-only correction ahead of any implementation. A code trace (2026-08-28) showed the claim holds for *reads* only: the schema is multi-*address* ready, not multi-server scoped. `UserDataDao.getPendingSync()` is `WHERE toBeSynced = 1` with no identity filter, so a switch drains one identity's pending offline watch-state rows against the other identity's server — and `UserDataSyncer`'s 404-abandon path then silently destroys the only copy of the change, which alone fails the M14 DoD "per-account watch state intact". Below that: `downloads`/`items`/`library_views` carry no `serverId` while Jellyfin GUIDs are per-server (primary-key collision possible); `DownloadDao` has no ownership filters ("delete downloads too" on sign-out deletes every identity's rows); queued downloads rebuild URLs from the live ApiClient, so an unguarded resume fetches from the wrong server; `DownloadedMetadataRefresher` refreshes every row against the current server; and a switch that bypasses `signOut()` skips the browse-cache wipe (HYG-2 would reopen). PLAN.md's track-1 wording now names the offline-scoping prerequisite, and the design brief's "After the canvas is saved" step (1) was expanded from "multi-slot `SecureCredentialStore` + list DAOs" into the full workstream (serverId columns, keyed sync drain, queue gating, refresher filter, switch-path hygiene, scoped delete, identity-verifying `SessionGate`). The brief also gained surface (6): the Downloads tab's shared-device union view keeps foreign-server rows visible and playable, with a provenance label only once a second server's downloads exist, offline-style detail routing, and "Waiting for <server>" held state for unfinished foreign rows.
- **Reason:** governance rule 4-adjacent — a plan claim describing guarantees the code does not provide is the doc-without-test recidivist class at plan scale; correcting it before the switching UI is designed is cheaper than after. The shared-device stance for downloads survives; only its backend footing was understated.
- **Tests:** none touched (docs-only). The workstream carries its own pins when it lands: "pending sync rows for identity A are neither drained nor abandoned while identity B is active" and "a queued download for server A does not run against server B"; DoD extended to a dirty offline sync queue surviving a switch.

## 2026-08-28 — M14 track 4 (review fix): the saved canvas's light palette is adopted, with three values moved for a pinned ratio
- **Scope:** `core/ui/theme/JellyfinColors.kt` (`JellyfinLightColors`), `core/ui/theme/PageInk.kt`, `GlassDefaults.kt`, `core/ui/component/JellyfinButtons.kt`, `JellyfinTextField.kt`, `PillChip.kt`, `ErrorBanner.kt`, `feature/detail/ItemDetailHeader.kt`, `feature/downloads/DownloadRows.kt`, `feature/downloads/DownloadsScreen.kt`, `core/ui/test/ContrastRatioTest.kt`, `design/_shared/tokens.css`, `design/foundations/colors-light.html`, `docs/features/theme.md`, `docs/features/design-system.md`.
- **Plan said:** CLAUDE.md's workflow rule — "strong UI changes / new UI go through Claude Design first … implementation follows the saved canvas". The saved M14 canvas (commit 306b7c6c, "light-theme foundations") specifies the light scheme.
- **Done instead:** the canvas palette is adopted wholesale, superseding the branch's implementation-derived one, **except** the three values that miss a ratio `ContrastRatioTest` pins. Those keep the canvas's hue and move only lightness or alpha, by the minimum the measurement asks for:
  1. **`primary` `#0089B8` → `#00769E`.** The canvas blue is 3.52:1 on its own `#EEF1F7` page and white on a `#0089B8` pill is 3.98:1 — both under the 4.5:1 WCAG 1.4.3 asks of body text, links and a filled button's label. `#00769E` is the *lightest* point on that same hue's ramp clearing both: 4.54:1 on the page, 5.14:1 on a card, 5.14:1 under white. (It is also what the branch shipped, arrived at independently on a different ground.)
  2. **`outline` `#D4DAE6` → `#788AB0`.** `outline` is M3's *meaningful* boundary role, which WCAG 1.4.11 asks 3:1 of — the obligation the dark `#6E6E6E` was remediated for. The canvas value is a 1.24:1 seam on the page and 1.40:1 on a card, which cannot carry it. Hue (220°) and saturation (26.5%) held, lightness 86.7% → 58%: 3.06:1 and 3.46:1.
  3. **`onSurfaceVariant` `#1F2330`@60% → @78%.** The binding ground is not the page (4.05:1 at 60%) but the light scheme's worst text case, `GlassDefaults.LightChromeFill` over the darkest frame — rgb(171,174,178) — where 60% reads 3.06:1. 78% is the first step clearing 4.5:1 there (4.53:1); on the page it is 7.09:1.
  Adopted unchanged: `background` `#EEF1F7`, `surface` `#FFFFFF`, `surfaceVariant` `#E3E8F2`, ink `#191B22`, `secondary` `#9A4DB4` (4.53:1 as drawn), `error` `#B3261E`, the backdrop scrim, and the light `.brand-glow` alphas (.16/.10).
- **Dependent alphas that had to follow the darker ink** (`#191B22` at a given alpha is lighter than `#101010` was, and the page is darker): `pageInk`'s light text alpha 0.60 → **0.65** (3.04:1 → 5.08:1 at the disabled pill, placeholder and bulk-action label) and its light component alpha 0.44 → **0.48** (2.72:1 → 3.04:1 at the focus ring and both progress tracks). `GlassDefaults.LightGhostBorder` (black@44%) still clears 3:1 at 3.18:1 and is unchanged.
- **The canvas's separate light `--image-placeholder` (`#DCE2EE` → `#EAEEF6`) was not adopted as literals.** `JellyfinGradients.ImagePlaceholder` is derived from `surfaceVariant`/`surface`, which is what lets it follow Material You's wallpaper palette; hardcoding a blue-grey pair would leave a wallpaper-tinted app with one un-tinted surface. Under the adopted palette it resolves to `#E3E8F2` → `#FFFFFF`, one step of the same cool ramp. `tokens.css` records the resolved values, per its own "source of truth is the Kotlin theme" header.
- **Also not reconciled (recorded so it does not read as a missed sibling):** `design/_shared/modern.css`'s light block carries a fuller glass layer than `GlassDefaults` does (`--glass-bg` white@62% vs `LightFill`'s 55%, `--elev-*` blue-tinted shadows, `--error-fg` `#A8241C`). That is a surface-layer question, not the palette this entry is about, and none of it is a contrast obligation the test pins.
- **Reason:** design-first governance — the canvas is the settled design and wins over an implementation-derived palette. Contrast is the one thing a canvas cannot settle, because it is arithmetic against grounds the canvas does not render (chrome over a black frame, glass wells, the pill inversion); where the two conflict, the ratio wins and the hue is preserved.
- **Supersedes:** the 2026-08-28 "M14 track 4" entry's clause (2), whose `#6B2F7F` secondary and `4.79:1`/`8.37:1` figures were measured against `#F6F7F8`. The *identity* argument in that clause stands unchanged; only the ground and two hexes move.
- **Tests:** none weakened. `ContrastRatioTest`'s light half is re-measured against the new palette (every `Floor` still passes on its own arithmetic); the light cases that stood in for `pageInk` tokens with a `Color.Black` literal now read `JellyfinLightColors.OnBackground`/`OnSurfaceVariant`, which is what the code actually draws; the `Exempt` records for the banner border (1.60 → 1.59) and the `KnownViolation` for the storage track (1.32 → 1.28) are re-recorded; and the light **disabled bulk-action label** gains the counterpart case it never had (5.23:1 at the new alpha, 3.09:1 at the old one).

## 2026-08-28 — M14 track 6 (review fix): the styled-ASS switch's copy is corrected rather than the player rebuilt
- **Scope:** `feature/settings/src/main/res/values*/strings.xml` (`settings_styled_ass_supporting`, 70 files), `player/session/AssSubtitleSupport.kt` (KDoc), `player/src/test/.../AssPreferenceStalenessTest.kt` (new), `docs/features/playback.md`, `docs/notes/m14-ass-libass-spike.md`.
- **Plan said:** the 2026-08-28 track-6 verdict entry records the contract as "read once per player build … a change in Settings reaches the next playback and not the one on screen", and the shipped switch said "applies to the next video you start."
- **Done instead — the copy is made true, not the code.** The contract's second half is only true when the player is *rebuilt* in between, and a music session deliberately prevents that: `MusicPlaybackController.relinquishToOther` hands the player over with `onPlayer { release() }` — the music *adapter*, not the player — because the claimant prepares on the same instance, and `ExoPlayerHandle.release()` additionally defers while `PlaybackService` is up. So toggling the switch with music loaded leaves the next video on the player built for the album, unstyled, while the switch reads on. Casting holds the instance the same way. The string now reads "applies to the next video you start **with nothing else playing**", in English and all 69 translations, and `playback.md`, the spike note and the `AssSubtitleSupport` KDoc carry the condition and the mechanism.
- **The rebuild was considered and rejected, with the blocker named.** Rebuilding at video-prepare time is not a local change: `PlaybackService` builds its `MediaSession` around the live `ExoPlayer` (through `SyncPlayAwareForwardingPlayer`), so a rebuild means re-pointing that session under a foreground notification, plus a second `AssHandler` alive across the swap and a `PlayerView` re-bind. `PlayerViewModel` reads `playerHandle.player` *after* `sessionController.open` returns, so the UI half would in fact be safe — but the session swap is a media-session change that only a device walk can clear, and the walk this feature already owes has not run. Paying that risk for a default-off experimental toggle, to close a window that only opens when a user changes a subtitle setting mid-album, is the wrong trade. If the owed walk passes and the feature comes off experimental, the rebuild is the right follow-up; the test below is what will tell whoever writes it which copy and docs must move with it.
- **Accepted staleness, stated plainly:** with a music or cast session alive, a change to `styledAssSubtitles` does not reach the next video; it reaches the first video started after the shared player is released.
- **Reason:** governance rule 4-adjacent and the audit's "every doc claim needs a test" — a shipped sentence promising behaviour the code does not provide is the recidivist class. Between correcting the sentence and rebuilding a media session for an experimental default-off feature, the sentence is what should move.
- **Tests:** none weakened. New `AssPreferenceStalenessTest` pins the three source facts the copy rests on — the preference is read in exactly one place and that place is `buildPlayer()`, `requirePlayer()` reuses an existing instance, and the music handover releases the adapter rather than the player. It fails the day someone adds the rebuild, which is when the copy has to change back. `MusicPlaybackControllerTest`'s handover case already pins the release-not-stopAndRelease behaviour from the music side. `validate_i18n.py` is green across 759 locale files.

## 2026-08-28 — M14 track 6 (device fix): libass is handed a fontconfig configuration, because the one compiled into `ass-kt` cannot exist on a device
- **Scope:** `player/session/AssFontConfig.kt` (new), `player/session/AssSubtitleSupport.kt`, `player/src/test/.../AssFontConfigTest.kt` (new), `player/src/test/.../PlayerViewModelFixture.kt`, `docs/notes/m14-ass-libass-spike.md`, `STATUS.md`.
- **Plan said:** the 2026-08-28 track-6 verdict entry records the integration as *wrapping* Media3 and nothing else — "`ass-media` is a pure Media3 extension … ExoPlayer, the ffmpeg decoder extension, `MediaSession`/`PlaybackService`, `media3-cast` and the device profile are all untouched" — and lists a seven-check device walk as owed. Nothing in it anticipates the app configuring the *native* library's environment.
- **Done instead — the first device run passed check (1) and produced a new finding, and the fix reaches outside the wrapping.** Styled ASS is drawn on our `PlayerView`/`SurfaceView` path at `OVERLAY_OPEN_GL` (the Wholphin #1049 failure does not reproduce), but **the words ran together**: glyphs, colours, outlines and positions correct, inter-word gaps absent.
  1. **Root cause, from the shipped binary.** `ass-kt` 0.5.1's `libass.so` carries its build-tree fontconfig paths verbatim — `.../lib_ass/.cxx/RelWithDebInfo/<hash>/<abi>/etc/fonts`, `.../share/fontconfig/conf.avail`, `.../var/cache/fontconfig`, all under the CI runner's home. None exists on Android, so fontconfig takes its *"No usable fontconfig configuration file found, using fallback"* path: a built-in document with `/system/fonts` and `/product/fonts` but **no `conf.d`**, and an absent cache directory.
  2. **Why that removes spaces specifically.** `AssKt.c` calls `ass_set_fonts(renderer, NULL, "sans-serif", ASS_FONTPROVIDER_FONTCONFIG, NULL, 1)`, and libass's fontconfig provider builds its whole fallback list once by running `FcFontSort` over a pattern whose only family is `sans-serif` (`ass_fontconfig.c: cache_fallbacks`). Without `conf.d` there is no alias to resolve it, so the sort is an arbitrary ordering of every font on the device and `get_fallback` serves each codepoint from the first entry covering it. Letters are covered only by real text fonts and therefore still render correctly; **U+0020 is covered by nearly every font installed**, icon and clock faces included, and those have a zero space advance. `default_font` is `NULL` in the same call, so there is no last-resort file underneath.
  3. **Fix.** `AssFontConfig` writes a `fonts.conf` into the app's `filesDir` and names it in `FONTCONFIG_FILE` through `android.system.Os.setenv`, from `AssSubtitleSupport.createHandler()` — before anything can load libass, because the variable is read once inside the `ass_set_fonts` call `AssHandler` makes while building its renderer. It carries the Android font directories, **the `sans-serif` alias** (`Roboto`, `Noto Sans`, `Droid Sans`, `DejaVu Sans`) which is the load-bearing part, and a writable `cachedir` under `cacheDir` so a session's first subtitle stops paying an uncached scan of `/system/fonts`.
- **Reason:** it is the smallest fix that addresses the cause, and it has shipping precedent for the same platform gap — ffmpeg-kit exposes `FFmpegKitConfig.setFontconfigConfigurationPath` precisely because Android ships no fontconfig configuration and a library assuming one must be handed one. It is recorded here because "the app sets a process environment variable and writes a file for a native dependency" is outside the wrapping the verdict entry describes, and would otherwise read as unexplained.
- **Rejected alternatives.** *A bundled fallback font* registered through `AssHandler.addFont`: unnecessary — `/system/fonts` is present and readable, only unreachable through a broken sort — and it would not fix the sort, since libass matches the embedded provider by a font's real family name and would still resolve `sans-serif` through fontconfig. *A library bump*: 0.5.1 is the latest release (2026-08-11), nothing since it touches fonts, and libass-android has no issue reporting this; a bump would have been a change with no fix in it. *Patching upstream*: worth doing, but it does not help an install today.
- **No sibling.** `sans-serif` is the only generic family libass ever asks fontconfig for — both as `family_default` and as the `cache_fallbacks` pattern — so `serif`/`monospace` aliases would be inert and are omitted. Attached MKV fonts are unaffected: they reach libass through `ass_add_font` and its embedded provider, which never consults fontconfig.
- **Failure classification:** permanent for the process and **not** fatal. If the file cannot be written or the variable cannot be set, libass keeps the platform's unusable defaults — the behaviour that shipped before this — so it is logged at warn and playback continues rather than losing styled subtitles altogether.
- **Tests:** none weakened. New `AssFontConfigTest` pins the document's font directories, the `sans-serif` alias *and its preference order*, the writable cache directory, the rewrite-only-on-change behaviour (so a cache fontconfig has already built survives), and — as a source check, since an `AssHandler` cannot be constructed off a device — that the environment is set before the handler that reads it. `PlayerViewModelFixture` gains a relaxed `Context`; its preference stays off, so nothing in the suite reaches either the file or the native library.
- **Still owed:** checks (2)–(7) of `docs/notes/m14-ass-libass-spike.md`, plus a spacing re-check on the same walk — real gaps between words, and a style whose family is absent now falling back to Roboto rather than to whatever sorted first.

## 2026-08-29 — M14 track 4: image territory is dark-scrimmed in both themes; the light page begins at the artwork's edge
- **Scope:** `core/ui/theme/OverMedia.kt` (new), `core/ui/theme/ChromeBackdrop.kt` (new), `core/ui/theme/JellyfinGradients.kt`, `core/ui/component/{JellyfinButtons,PillChip,BackdropHeader}.kt`, `feature/home/{HomeHero,HomeScreen}.kt`, `feature/detail/{ItemDetailHeader,ItemDetailScreen}.kt`, `app/{AppScaffold,AppActions}.kt`, `core/ui/src/test/.../ContrastRatioTest.kt`, `design/_shared/tokens.css`, `design/screens/{home-light,detail-landscape}.html`, `docs/features/theme.md`.
- **Canvas said:** the saved `screens/home-light.html` page now states the doctrine directly — *"On artwork the light-theme scrim (fading to #EEF1F7) milks out the picture and leaves the white glass chrome unreadable. Image territory stays dark-scrimmed / light-on-image in BOTH themes; the light surface begins at the hero's bottom edge."* It names the values: a `#0C0E14` ramp (0 → .30 at 42% → .78), white title, white@.78 eyebrow, white@.74 meta, a white@.32 certificate edge, `#0A0C12`@.42 glass with a white@.22 edge, and the **dark** halo strengths in both themes.
- **Plan said:** nothing at this resolution — `docs/PLAN.md`'s M14 track 4 is "light theme"; this is the canvas resolving what that means over artwork, and it supersedes yesterday's `ca962094`, which was a calibration of the *page-fade* approach this replaces.
- **Done instead / done:** the doctrine, with three deliberate departures from the canvas's own numbers and one from its scope, each recorded below.
  1. **`BackdropScrim`'s light branch is the pinned ink ramp**; the dark branch still ends on the real `colorScheme.background`, because there the page colour *is* the ink and that keeps a dynamic-colour dark page seamless. `WideHeroScrim`'s two branches collapse to one set of stops — only the colour ever differed. `heroHalo` drops its dimmed light pair: it draws on image territory, which has no light ground to stain.
  2. **`OverMedia` is a new token object, not `pageInk` with a second alpha.** It is the artwork half of the rule `PlayerControls` already states for video, and it is what `HomeHero`, the compact detail lockup, and the over-media pill/chip/badge variants read. `OverMedia.artworkDissolvesIntoPage` is the one *layout* bit it publishes: the wide hero's rail fade and its 48dp overlap are drawn only where the artwork reaches the page. The wide copy's bottom inset stays `HeroRailOverlap` in both schemes, so every calibrated height threshold in `HomeHero` is still measured against one number and `HomeSizingTest` is untouched.
  3. **The ghost pill's edge keeps white@40%, not the canvas's white@22%.** On `OverMedia.GlassFill` the canvas value measures 2.03:1 and a ghost pill's edge is its whole boundary (WCAG 1.4.11 asks 3:1); 40% — the dark scheme's own `GhostBorder` — is 3.54:1. Same precedent as `a9a4a9d0`, where three of the canvas's light hexes moved for a pinned ratio.
  4. **Chrome over artwork takes `#101010`@72%, not the canvas's `#0A0C12`@42%.** The 42% fill is specified for buttons inside a copy lockup, where the scrim is already under them (13.97:1 for white). Chrome floats over *unscrimmed* artwork — the hero's top corner — and there the same fill leaves white at 2.85:1 against 7.70:1 for the chrome tint. `OverMedia.ChromeFill` is therefore `GlassDefaults.DarkChromeFill`, which is the ratio `ContrastRatioTest` already pins.
  5. **The wide detail stage keeps a page-fading scrim** (`JellyfinGradients.StageScrim`, the eased light ramp `ca962094` calibrated) and its lockup keeps scheme ink. It is the app's one layout where the page's own content is drawn *across* the artwork's foot — the poster and the facts column both start inside the backdrop and finish below it — so there is no bottom edge for a light surface to begin at, and splitting the lockup's ink at the seam would read worse than either side of it. `design/screens/detail-landscape.html` is the canvas that shows this, and it still uses the page-fading token.
- **Reason:** the canvas is the design authority for what the light theme looks like, and its complaint is exact — a scrim that fades to `#EEF1F7` raises the artwork's luminance until nothing drawn on it has a ground. Departures 3 and 4 are the standing house rule that a pinned contrast ratio outranks a canvas hex; departure 5 is a layout fact the canvas's home page does not speak to.
- **Chrome's over-media state is threaded, not guessed.** The band and the action cluster are siblings of the nav host and cannot see the hero, and the hero is inside a `LazyColumn` whose scroll decides the answer — so `ChromeBackdrop` is published downward by `AppScaffold` and written by `HomeScreen` from a `derivedStateOf` over the list's offset against the hero's height, cleared on dispose. It is deliberately **not** a theme bit: the ground under the bars changes as the hero scrolls away, in both schemes.
- **Deliberately not changed:** `ItemDetailScreen`'s overlay nav circles. The canvas asks for dark glass on glass over artwork, but these keep `GlassDefaults.ChromeFill` — the *unscrimmed* top of a detail backdrop is where they sit, which this change does not touch (the new ramp is transparent there), both schemes' chrome tint is derived against the darkest frame **and** the page, and the detail screen's scroll state is not visible where the overlay is drawn, so pinning them dark would put a black disc on a light page the moment the page moved. `GlassTopNav` is left alone for the same reason plus one more: over the hero it now sits on the pinned dark band, which is the darkest-artwork case its light fill was derived against.
- **Tests:** none weakened. Ten cases added to `ContrastRatioTest`, all measured over a fully white backdrop: the lockup's title/eyebrow/meta at the scrim's 78% foot (9.89 / 6.78 / 6.29), the same title and meta at the wide wash's 72% mid stop (7.88 / 5.20), the over-media pill's label and edge on its glass (13.97 / 3.56), the chrome glyph (7.70), the primary pill's inversion (19.03), and the certificate's edge frozen as `Exempt` at 2.48 with its reason. Three `MIRRORED_DECLARATIONS` entries pin the hero's and the detail lockup's over-media *call sites*, as most of the player's already were — **corrected 2026-08-29:** "as the player's already are" was too strong. `UpNextCard`'s Close circle pinned only its glyph and left its fill and edge following the page; the review found it and the entry below fixes it. The mirror list covered the tokens it named, not every call site that owed one.

## 2026-08-29 — M14 track 4 (review fix): the scrims are anchored to the copy in dp, because a fraction of the banner is not where the copy is
- **Scope:** `core/ui/theme/{JellyfinGradients,OverMedia,ChromeBackdrop}.kt`, `core/ui/component/{JellyfinButtons,PillChip,BackdropHeader}.kt`, `feature/home/{HomeHero,HomeScreen}.kt`, `feature/detail/ItemDetailHeader.kt`, `app/{AppScaffold,AppActions}.kt`, `player/ui/UpNextCard.kt`, `core/ui/src/test/.../{ContrastRatioTest,BackdropScrimGeometryTest}.kt`, `app/src/test/.../ChromeGlassTest.kt`, `core/ui/src/androidTest/.../ChromeBackdropTest.kt`, `feature/home/src/test/.../HomeSizingTest.kt`, `design/_shared/{tokens.css,modern.css}`, `docs/features/{theme,design-system}.md`.
- **Entry this supersedes:** the 2026-08-29 entry above. Its doctrine stands; its *geometry* did not, and nine confirmed `/adversarial-review` findings are fixed here.
- **The root finding, and the root fix.** The light ramp was the canvas's own three stops — transparent, .30 at 42%, .78 at the foot — and the new contrast cases pinned the inks at that **foot**. The copy is not at the foot: the compact hero's lockup starts 231dp above it and the compact detail's 228dp, which on their banners is 100–220dp higher up the ramp, at ~0.35–0.60 alpha. Measured on a white backdrop that left the compact eyebrow at ~2.2:1 and the meta at ~3.8:1 — under the 4.5:1 the neighbouring cases demanded, and under what the *dark* ramp gives at the same altitude. A fraction ramp protects a fraction; a lockup is measured in dp and climbs the picture as the font scale grows.
  `BackdropScrim` and `WideHeroScrim` are therefore no longer `Brush`es but `Modifier.backdropScrim(copyZone)` and `Modifier.wideHeroWash(copyEdge)` over the measured size — `heroHalo`'s precedent, which exists in this file for the same class of bug. The vertical ramp climbs out of transparent over 140dp and **holds the .78 plateau from the lockup's own ceiling down**; the wash holds it past the copy column's far edge (24 + 420 + 24dp) and then fades over 280dp. `copyZone` is computed by the layout that draws the copy — `compactHeroCopyZone` from `HomeHero`'s existing sizing constants (231dp at scale 1.0, 386dp at 2.0, shedding with the lockup), `detailLockupCopyZone` from the detail lockup's, both over-measuring on purpose because a taller copy zone only starts the plateau higher.
  **The plateau is the canvas's own .78** — no value moved, only the shape. Both schemes take one plateau, so there is one ground and one set of ratios; the dark `#101010` is the lighter of the two inks and is the case `ContrastRatioTest` now pins (title 9.67, eyebrow 6.65, meta 6.19). The dark ramp keeps a 140dp tail from the plateau to an opaque page, because there the artwork still dissolves.
- **The wash's second flaw was geometric in the same way and in *both* branches** — the dark one had it too, pre-existing. Its .38 mid stop was a fraction of the window while the copy column's right edge is a fixed 444dp, so on every wide window narrower than ~1168dp (the wide layout starts at 600dp) the copy's right portion sat on thinning or transparent wash, and the KDoc and both wide cases were false. It is now dp-anchored and mirrored under RTL.
- **`BackdropScrimGeometryTest`** pins the claim the whole doctrine rests on and no colour test can see: that the plateau is already held at the ceiling, that every altitude below it keeps at least the plateau, that a growing font scale takes the plateau up with the lockup, that a banner with no room starts part-way up the climb rather than jumping, that the dark tail still reaches the page, and that the wash holds past the copy column on the narrowest wide window.
- **Chrome (findings 4, 6).** The ground swap was a one-frame `if` and it fired late: on a tab switch the outgoing screen stays composed for the whole `NAV_TRANSITION_MILLIS` cross-fade, so `onDispose` held the hero's dark glass over the *incoming* page. The report is now gated on the nav entry being `RESUMED` — an entry leaves `RESUMED` when the transition starts — and both consumers cross over a tween off one shared fraction (`chromeGroundProgress`), the band as a true crossfade of its two calibrated ramps rather than a lerp that would be a third ramp, the circles through `ChromeGlass`. `OverMedia.ErrorAccent` moves off the dark scheme's `#CF6679`, which measured **2.15:1** on the chrome fill over a white frame — below 1.4.11's 3:1 and a regression on the light combination it replaced — to `#F0A3AE`, the tint the error banner's dark side already uses, at 3.89:1.
- **Half-fixes closed (findings 5, 7).** `UpNextCard`'s Close circle pinned only its glyph and left fill and edge following the page: in light that is a white@55% disc with a black@10% edge inside a pinned-dark card, glyph ~1.9:1. It now passes the fill and the edge too, and the mirror list pins the call site — which is the correction the entry above needed. `ActionPillChip`'s over-media edge moves from `BadgeBorder` (white@32%, 2.80:1) to `GlassBorder` (white@40%, 3.54:1): a chip is a control, so its edge is its whole boundary. `BadgeBorder` stays the certificate's alone, frozen `Exempt` at 2.46 — an inert label, not a control.
- **`ChromeBackdrop`'s cleared-on-dispose guarantee is now pinned** (finding 8), which it was not: it was asserted in three places and deleting the `onDispose` left `/verify` green. The reporter moved into `:core:ui` as `ReportChromeBackdrop` so there is one implementation, and `ChromeBackdropTest` composes it, toggles it and removes it. **Instrumented, not JVM** — the guarantee is a composition-lifetime one and the unit source sets have no Compose runtime host (no Robolectric; `ui-test-junit4` is wired to `androidTestImplementation` only). It therefore runs on the device as milestone DoD rather than in `/verify`; the alternative was a source-text check, which pins the line and not the behaviour.
- **Tests:** none weakened. Every ratio quoted anywhere in this wave now names the ground it is measured on and has a case that measures that ground; `OverMedia.Accent` gained the case its "every ratio here is pinned" claim owed (3.38:1 on the plateau). `HomeSizingTest` pins the copy zone at both scales, its shedding, and the copy column's edge.
## 2026-08-29 — Settings becomes a category hub with pushed pages, and adopts the navigation-chrome rule ahead of the rest of the app
- **Scope:** `feature/settings/SettingsScreen.kt`, `SettingsHub.kt` (new), `SettingsCategory.kt` (new), `SettingsSummaries.kt` (new), `SettingsCategoryScreens.kt` (new), `SettingsRows.kt`, `feature/settings/src/main/res/values*/strings.xml` (10 new strings × 70 files), `core/ui/component/ScreenHeader.kt`, `core/ui/theme/JellyfinTypeExtras.kt`, `core/common/Routes.kt`, `app/JellyfinNavHost.kt`, `scripts/a11y-scaffolding-allowlist.json`, new unit and instrumented suites, `design/` (the mirrored canvas), `docs/features/settings.md`.
- **Plan said:** `docs/PLAN.md` describes Settings as one surface — "prefs, account, storage location picker, sign out" — reached "behind top-bar avatar", and M9 delivered it as a single flat scroll of six sections. Nothing in the plan anticipates a hub, per-category destinations, or a two-pane tablet shape. The plan's navigation line is "bottom nav bar Home / Libraries / Search / Downloads; Settings behind top-bar avatar", silent on what a pushed screen's header carries.
- **Done instead — the flat scroll becomes a hub plus six pushed pages, per the saved design canvas.** The canvas (`design/screens/settings-hub.html`, `settings-playback.html`, `settings-downloads.html`, `settings-appearance.html`, `settings-landscape.html`, `design/components/settings-rows.html`, `design/foundations/navigation-chrome.html`) is the settled design and CLAUDE.md's design-first rule makes it win over the shipped shape. Concretely:
  1. **The hub is a summary list, not a table of contents.** Each category row carries the category's *current state* — "Skip automatically · Picture-in-picture on", "Wi-Fi only on · 12.3 GB on this device" — which is the only thing that pays for the extra tap. Derivation is pure (`SettingsSummaries.kt`) and returns resource *ids*, never text: a summary resolved into a `String` would carry the build's language rather than the reader's, the `UiText` lesson from audit H8.
  2. **Section headings become the design system's eyebrow** (11sp/W600/0.14em, uppercase in the UI locale, `onSurfaceVariant`) instead of the 17sp primary `SectionTitle`, and rows now sit on 16dp-radius panels with hairlines *inside* a panel and gaps between them. They keep `heading()` semantics and gain a sentence-case `contentDescription`, the `KindHeader` pattern (UI-9).
  3. **Rows inside a category carry no leading icon**; icons identify a category on the hub only.
  4. **Nothing a control does changed.** Every row keeps its string verbatim, its inert inner control, its 48dp target, its `selectableGroup()`, its live region and its confirm dialogs. The storage-location group still hides below two volumes, still announces assertively when the chosen volume is missing, still carries the recovery action hint, and still confirms a switch that would delete downloads.
- **Also done: Settings is the first surface to draw Back as its only leading control.** `ScreenHeader.onHome` becomes `(() -> Unit)? = null`, drawing the Home button only when a caller passes one, so every existing caller (`LicenceScreen`, `ThirdPartyLicencesScreen`, `LibraryGridScreen`, `SyncPlayGroupsScreen`) is byte-identical in behaviour. The rule card describes a system-wide direction — two adjacent glass circles look like one affordance and do different things, and Home is already on the nav bar — but **rolling it out to Library, Detail and Player is deliberately a separate wave**: those screens have their own escape-hatch arguments (Detail can be entered by deep link with no back stack) and changing them here would put an unreviewed nav change inside a settings restructure.
- **The tablet two-pane is width-only at 840dp.** The same `AuthTwoPaneMinWidth` cutoff `ServerSetupScreen` splits at, so the app has one width at which a screen becomes two panes. Unlike `isWideHome` it carries no height or landscape condition: a rail beside a scrolling pane is legible in any 840dp window, and a landscape condition would drop an 840dp portrait tablet to the phone flow for no reason a user could see. The open category is `rememberSaveable` state on the Settings destination, hoisted **above** the width branch — parked inside the two-pane arm it would be remembered by a host that rotating into portrait destroys. `SettingsSizingTest` pins the cutoff, including that the test tablet splits in landscape (1138dp) and pushes in portrait (711dp).
- **New copy, and the one place it does not reuse an existing string.** Ten new translatable strings: two on/off frames (`%1$s on` / `%1$s off` — format strings, not concatenation, so a language can put the state word first), a storage frame, six sub-section eyebrows the canvas introduces ("During playback", "Subtitles", "On this device", "Over the network", "Quality", "Colour"), and `settings_section_network`. The last is the only case where the hub does **not** reuse an existing label: the canvas names the category "Network" while the rows under it were written for a section called "Connectivity", which is still the heading *inside* the page. Two more are `translatable="false"` because neither half is translated: `settings_licence_short` (the SPDX identifier) and `settings_hub_version` (a brand name plus a version).
- **Deliberately not built, though the canvas draws them.** The Account page's *Switch account* and *Manage servers* rows belong to M14 track 1, hard-gated on the server-scoping backend workstream in `docs/notes/m14-multiserver-design-brief.md`; the Account page holds exactly what `AccountSection` held. The Playback mock's dimmed *Gestures* group is placement for M14 track 5, not a spec, and is absent.
- **Two pieces of state upgraded from `remember` to `rememberSaveable`** while they moved: the storage-switch confirmation (`pendingVolumeId`) and the sign-out dialog. Both are dialogs that a rotation previously dismissed; on the tablet two-pane the sign-out dialog is now hosted by the Account *pane*, so switching category dismisses it — which is what leaving the page should do — while a rotation, which does not leave it, keeps it.
- **Reason:** design-first governance (CLAUDE.md) — the canvas is the settled design, and the flat scroll was already the app's longest screen at ~30 rows with ~40 due once M14's remaining tracks land. The growth rule the canvas states ("a category splits at roughly seven rows") is what the hub buys; a seventh section on a flat scroll buys nothing.
- **Tests:** none weakened. New `SettingsSummariesTest` (every summary's exact parts, both switch positions, the API-31 case where the wallpaper row is absent so the summary must not name it, and that every category and pane has a title and a route of its own) and `SettingsSizingTest` (the 840dp cutoff and both test-tablet orientations). `SettingsViewModelTest` and `SettingsRowsTest` are untouched because nothing they pin moved — the ViewModel is unchanged and `choiceRowDescription` is unchanged. `:feature:settings` **leaves** `scripts/a11y-scaffolding-allowlist.json`, having grown the instrumented suite it has owed since 2026-08-05: `SettingsHubA11yTest`, `SettingsCategoryPagesA11yTest` and `SettingsTwoPaneA11yTest` sweep every new screen with ATF at the default scale and at fontScale 2.0, and pin the invariants a restructure is most likely to drop (one-node rows that speak their summary, the inert switch and radio, both skip groups repeating their own name, the info row not being clickable, exactly one Back and no Home). They are written but **not yet run on the device** — `connectedDebugAndroidTest` is milestone DoD and is owed with this wave's device walk.
- **Owed:** a device walk. The two-pane shape, the fontScale-2.0 pass and the light scheme on the Appearance page (the one page drawn light in the canvas, and the one a user opens to change the theme) have been reasoned about but not seen.

## 2026-08-29 — Settings review follow-ups: the storage meter ships without progress semantics, an eyebrow needs a second section, and a category has one name
- **Scope:** `feature/settings/SettingsRows.kt`, `SettingsCategoryScreens.kt`, `SettingsSummaries.kt`, `SettingsCategory.kt`, `feature/settings/src/main/res/values*/strings.xml` (two strings deleted from 70 files), `SettingsSummariesTest`, `SettingsCategoryPagesA11yTest`, `design/screens/settings-appearance.html`, `design/components/settings-rows.html`, `docs/features/settings.md`.
- **Plan said:** nothing about any of this; these are refinements of the 2026-08-29 hub entry above, from the design review of it.
- **Done — (1) the storage row gets its meter back, with no progress semantics at all.** The Downloads mock draws a bar inside the storage info row. The earlier omission argued the info row must stay one merged node; the row does, and the bar does not threaten that, because it is a *visual restatement* of the used/free figures the node already speaks. It carries `clearAndSetSemantics {}` and no `progressBarRangeInfo`, following `MediaCardArtwork.InsetProgressBar`, and `theStorageMeterAddsNoProgressNodeToTheRowItIllustrates` pins the absence so that adding the semantics back reads as the regression it is.
  **This is deliberately the opposite call from `:feature:downloads`' `UsageBar`, which does carry an explicit range** — and the difference is the text beside each. That one is drawn loose, three to a wide layout, with no sentence naming the volume it measures, so an explicit range is the only thing that makes it speak. This one is inside a row whose own text says "12.3 GB used · 41.0 GB free on this device". Both KDocs now name the other so the pair is not "unified" later.
  Height, radius and track ink match `UsageBar` exactly. `storageUsedFraction` duplicates its `usageFraction` arithmetic because features never depend on each other and one division does not earn a `:core:common` seam; the denominator is the whole volume (used + free), and a volume reporting nothing draws an **empty** track, because an unknown size is not a size of zero and a full bar would read as a device out of room.
- **Done — (2) an eyebrow only earns its place on a page carrying more than one section.** On a single-section page the screen title already does that work, and an eyebrow reading "THEME" above a group captioned "Theme" says it twice. Appearance and Network become one panel with no eyebrow. **Applied to Account and About as well**, which the review did not name but which are single-section pages with the same duplication — the alternative was a rule that holds on two pages and not on the two beside them. The choice group's own caption stays: it is the group's a11y anchor, repeated into each row's `contentDescription`, and is not a heading.
- **Done — (3) a category is called the same thing on its hub row and on its own page.** `settings_section_connectivity` is **deleted** from all 70 files, along with the now-unused `settings_eyebrow_colour`; rule (2) removed the last use of both. `aCategoryHasOneNameNotTwo` pins that `SettingsPane.titleRes()` agrees with `SettingsCategory.titleRes` for every category, so a long-form alias cannot be reintroduced quietly.
- **Not done, and flagged rather than guessed: the Appearance artboard's `.caption`.** The updated artboard draws "Android 12 and later only. On older devices the row is absent, not disabled — there is no wallpaper palette behind it." under the wallpaper-colours row. It is not shipped, because it reads as a note to a designer rather than user copy: it describes the row's own absence, which no user who can read it can observe, and the row is only ever drawn on API 31+, so "Android 12 and later only" is trivially true of what is on screen. Every other caption in the artboards maps to an existing shipped string (`settings_quality_supporting`, `settings_storage_location`); this one has none. Adding it means a new string in 70 files, so it is a decision to take rather than infer. The row keeps its supporting text, which is the artboard's `.sb` and is real copy.
- **Reason:** design-first governance; all three are the review's calls on the saved canvas, and the two rules are now written into the canvas's own metrics note.
- **Tests:** none weakened. `SettingsSummariesTest` gains the meter's arithmetic (empty, full, the mocks' 23%, an unknown volume, and clamping against a platform that reports nonsense) and the one-name rule. `SettingsCategoryPagesA11yTest` gains the absent progress node, the eyebrow count on a single-section page (zero) and on a multi-section one, that an eyebrow is spoken sentence-case, and that the theme group keeps its caption with no eyebrow above it. The instrumented suites still have not run on a device.

## 2026-08-29 — M14 track 6: the device walk runs, four checks pass, and two of the remaining three are blocked by the library rather than by the code
- **Scope:** `docs/notes/m14-ass-libass-spike.md` (device checklist rewritten with results), `STATUS.md`. No code changed.
- **Plan said:** the 2026-08-28 track-6 verdict entry lists a seven-check device walk as owed, and says the feature stays experimental until it is walked. It also says: "If (1) or (4) fails, the honest outcome is to downgrade to *do not implement*."
- **Done instead — the walk ran and the checklist is now a result, not a promise.** Debug build of `53e31530` on the test tablet against the dev server. **(1) spacing re-check, (2) embedded MKV, (5) HDR/HEVC, (6) stability: PASS. (3): the styled-sidecar branch passes, the double-merge branch could not be built. (4): not measured, and not constructible as specified. (7): blocked, no receiver.** Details in the note; the parts that are decisions rather than observations:
  1. **(4) is not a failure — it is a check that cannot be run as written, and that is the finding.** It asks for an offset "against server burn-in", but this app has no burn-in path: on a transcode it delivers subtitles as in-manifest VTT by design (the 2026-08-21 drift fix), so ASS never reaches the client there. There is nothing in-app to measure against. Measuring against the source file instead was attempted and defeated by content, not method: every ASS-bearing title in this library is near-static dialogue (mean inter-frame |Δ| ≈ 0.6 of 255 over the matching region), so frame-matching a screen recording back to the source is degenerate — many captured frames match one source frame — and onset cannot be resolved to better than several frames. No gross (~0.5 s) lateness was visible, which is worth something and is *not* a pass. **The verdict entry's "if (4) fails" clause is therefore not triggered; (4) is still open.**
  2. **(3)'s guard branch is unreachable from this library, and that is a content gap, not a code doubt.** Audio sidecars are planned only when `quality.isTranscoded`, and `DownloadEnqueuer.planQuality` stamps `ORIGINAL` on any transcode that would not save 10 % (`ORIGINAL_THRESHOLD = 0.9`). Every multi-audio ASS item here is low-bitrate enough to be downgraded — a 2.3 Mbps x265 episode estimates *larger* at `LOW` (475 MB against 379 MB, logged verbatim by the enqueuer) — and the single item that does transcode has one audio track. Closing it needs a multi-audio ASS source above ~4 Mbps. Until then `styledAssSurvivesMerge` is pinned only by `AssMergeCompatTest`.
  3. **New finding, and it belongs in the feature's copy eventually: a transcoded download loses the MKV's font attachments.** The server's output carries video and audio only (`ffprobe` on the downloaded file's header: `h264`, `aac`, no attachment streams), and the sidecar is a bare `.ass`, so libass has no embedded font provider to consult and logs `fontselect: Using default font family: (AG Foreigner-Roman, 700, 0) -> /system/fonts/Roboto-Regular.ttf, Roboto-Bold`. Positioning, colour, scale, blur and fades survive; the typeface does not. An `ORIGINAL` download keeps the whole MKV and therefore keeps its fonts. This is a fourth "when it steps aside" case, weaker than the other three (it degrades one property rather than the whole feature), and it is recorded here rather than shipped as copy because the feature is still default-off; it should reach `playback.md`'s table when the switch graduates.
  4. **`AssFontConfig` is confirmed on hardware, twice over.** No *"No usable fontconfig configuration file found"* line appears in any capture, `Using font provider fontconfig` appears in every session, words are spaced, and the attachment-less fallback above lands on Roboto-Bold rather than an arbitrary face — which is precisely what the `sans-serif` alias was added to guarantee. The 2026-08-28 device fix is verified.
  5. **Karaoke is untested and untestable here.** No `\k`/`\kf`/`\ko` tag exists in any ASS track in this library, so check (2)'s "karaoke" clause was dropped rather than claimed; "animation" is covered only as `\fad`/`\blur`/`\fscx`, not `\t`.
  6. **A method note that cost this walk two passes, now written into the checklist as step (0):** `uiautomator`'s `checked=` on the settings row is not a reliable read of the preference — it was misread twice and sent a whole pass down the wrong branch. The authority is `files/datastore/app_preferences.preferences_pb`, where `styled_ass_subtitles` is followed by `12 02 08 01` for on. And because the preference is read once per player build, a relaunch that reuses the process keeps the old player and the old answer, so every A/B needs a `force-stop` between toggles.
- **Reason:** governance rule 3 and the audit's "every doc claim needs a test" at documentation scale — a checklist that says "nothing below has run on hardware" while four of its items have is exactly the doc-describing-code-that-does-not-exist class, in reverse. Recording (4) as unconstructible is the load-bearing part: leaving it as "owed" would have kept a check on the list that no amount of walking can discharge.
- **Not done:** no code changed, no default flipped, no copy moved. The switch stays default-off and the feature stays experimental; graduation still needs (3)'s guard branch, (4) and (7).
- **Tests:** none touched, none weakened (docs-only). The walk exercised `AssMergeCompatTest`'s subject only on its passing branch; the guard branch remains unit-pinned.

## 2026-08-29 — M14 track 6 (device fix): a transcoded download carries the container's fonts, and they go to `Ass` rather than to `AssHandler`
- **Scope:** `core/common/model/DownloadFileType.kt` (`FONT`), `data/downloads/plan/DownloadUrlFactory.kt` (`attachmentUrl`), `data/downloads/plan/DownloadFilePlanner.kt` (`fonts()`), `data/downloads/offline/DownloadedMedia.kt` (`DownloadedFont`), `data/downloads/offline/DownloadedMediaProvider.kt`, `data/downloads/engine/SubtitleSidecarTopUp.kt`, `player/model/PlaybackMediaSource.kt` (`LocalFont`), `player/model/PlaybackMediaItemSpec.kt` (`FontSpec`), `player/resolve/LocalPlaybackResolver.kt`, `player/resolve/ExoMediaSourceFactory.kt`, `player/session/AssSubtitleSupport.kt` (`addFonts`), `player/session/ExoPlayerHandle.kt`, `scripts/pattern-baseline.json`, tests, `docs/features/playback.md`, `docs/notes/m14-ass-libass-spike.md`, `STATUS.md`.
- **Plan said:** the 2026-08-28 verdict entry lists the integration as *wrapping* Media3 and records the ways the feature "steps aside" — a libass load failure, the double-merge shape, transcodes, casting. None of them is "the faces are missing", because nothing had walked a downloaded transcode yet.
- **Done instead — the walk's one real defect is fixed rather than documented.** The 2026-08-29 walk found that a transcoded download draws styled ASS in the fallback family: the server's re-encode carries video and audio only (`ffprobe` on the downloaded file's header: `h264`, `aac`, no attachment streams), the sidecar is a bare `.ass`, and libass logged `fontselect: Using default font family: (AG Foreigner-Roman, 700, 0) -> /system/fonts/Roboto-Regular.ttf, Roboto-Bold`. Positioning, colour, scale, blur and fades all survived; only the typeface was wrong.
  1. **The plan fetches the attachments.** A new `DownloadFileType.FONT`, one file per `MediaAttachment`, through `VideoAttachmentsApi.getAttachmentUrl`. Three filters, each of which is the difference between a useful file and wasted bytes: the row's **quality** must be a transcode, exactly as `audioSidecars` is guarded and for the same reason (an `ORIGINAL` download *is* the container, so `withAssMkvSupport` reads the faces out of the file already on disk); the plan must contain an **ASS/SSA** sidecar (a font is only ever reached through an ASS style); and the attachment must look like a font by **mime type or extension** (Matroska carries cover art and credits too, and older servers say `application/octet-stream`). One with no file name is skipped for want of something to name the stored file after — not, as this entry first said, for want of a lookup key, which is the face's own family names.
  2. **`addFonts` goes to `handler.ass`, not to `AssHandler.addFont`, and that is the whole fix.** The obvious call does not work, and the device said so before the reasoning did: with 13 fonts registered, every style still resolved to `Roboto-Bold`. `AssHandler.addFont` hands a face to libass only when the handler already has tracks and parks it in `pendingFonts` otherwise; that list is drained by `createTrack` — *after* its first statement, `createRenderIfNeeded()`. libass builds its font lookup exactly once, inside the `ass_set_fonts` call that creating the renderer makes, so a face parked before the first track arrives one step too late and is ignored for the whole session. `Ass.addFont` is the same native call without the detour. Verified by disassembling `AssHandler` (`javap -c`), then re-walked: the same item now logs `fontselect: (AG Foreigner-Roman, 700, 0) -> AGForeignerRomanMedium` and draws in the attached face.
  3. **The read is blocking, deliberately.** The bytes must be in the library before the first `createTrack`; posting them to another thread would reopen by luck the race (2) closes by construction. Tens of KB per face, on a path already opening the media file.
  4. **The top-up is widened from `SUBTITLE` to `SUBTITLE + FONT`, which is a decision the old test explicitly demanded be one.** `SubtitleSidecarTopUpTest` carried the comment "the `type == SUBTITLE` filter is the whole guard, and widening it has to be a decision"; that comment now names the widening and its date. Fonts qualify on exactly the grounds audio does not: tens of KB rather than ~165 MB, and useless without the subtitle beside them. It makes every download taken before this shipped repair itself on the next connectivity edge — confirmed on device: 13 faces appeared, including the one that had been falling back.
- **Reason:** the walk exists to find things the tests cannot, and this is one — no unit test can see that a server strips attachments, and none can see that an upstream method defers a call past the point where it would matter. Documenting the gap and shipping it would have left the feature's headline case (a downloaded anime with styled signs) drawing in the wrong face.
- **Deliberately not done:** no `clearFont` between items. `AssHandler` outlives the item and dropping the accumulated set would also drop attachments an extractor added for a container playing right now; the bound is one video session's items at tens of KB a face, and a name collision resolves to the same face anyway.
- **The ratchet baseline moves by one, and this is the explanation the rule asks for.** `DownloadedMedia.kt` goes from 4 public top-level declarations to 5: `DownloadedFont` joins `DownloadedMedia`, `DownloadedSubtitle`, `DownloadedAudio` and `DownloadedTrickplay`, which are public for the same single reason — `:player` consumes this file as the hand-off out of the download pipeline. Splitting it into its own file would have satisfied the per-file count while scattering one model family, which is working around the gate rather than answering it.
- **Tests:** none weakened. New: eight `DownloadFilePlannerTest` cases (a transcode fetches them; `ORIGINAL` does not; a SubRip-only sidecar set does not; cover art and credits are left behind; an `application/octet-stream` font is caught by its extension; a `../..` file name cannot escape the item directory; a nameless attachment is skipped; no font is essential), two `SubtitleSidecarTopUpTest` cases (a pre-existing download gains its faces; one already on disk is not refetched), three `DownloadedMediaProviderTest` cases (carried with their names; a vanished file is dropped; none reported when there are none), two `LocalPlaybackResolverTest` cases and two `ExoMediaSourceFactoryTest` cases (they reach the spec and take no merge child; a streamed source carries none). The device re-walk is the evidence for (2), which no local test can reach.

## 2026-08-29 — M14 track 6 (adversarial review): the font branch gains the quality guard its own prose claimed it did not need
- **Scope:** `data/downloads/plan/DownloadFilePlanner.kt` (`fonts()` gains a `quality` parameter and guard), `core/common/model/DownloadFileType.kt` (KDoc), `data/downloads/plan/DownloadUrlFactory.kt` (KDoc), `player/model/PlaybackMediaItemSpec.kt` (`FontSpec` KDoc), `data/downloads/plan/DownloadFilePlannerFontsTest.kt` (new, the eight font cases moved out plus one), `DownloadFilePlannerTest.kt`, `docs/features/playback.md`, `DECISIONS.md`.
- **Plan said:** the 2026-08-29 fix entry, `fonts()`'s KDoc, `DownloadFileType.FONT`'s KDoc, `DownloadUrlFactory.attachmentUrl`'s KDoc and `docs/features/playback.md` all justified the *absence* of a quality guard the same way: "an `ORIGINAL` plan has no sidecars at all, so the case falls out for free".
- **Done instead — the premise was false, and three of the five review lenses found it independently.** `subtitles()` plans a sidecar when `stream.isExternal || quality.isTranscoded`. The quality half is only about *embedded* streams; an **external** subtitle — a `.ass` file sitting beside the video on the server, which is the ordinary shape in the libraries this feature targets — is planned at *every* quality, and the repo already had a test pinning exactly that. So an `ORIGINAL` download of such an item reached `fonts()` with a styled sidecar in hand and an untranscoded container behind it, and downloaded every attached face a second time: bytes already inside the `.mkv` the same plan was storing whole, then surfaced by the provider, carried into the spec, and blocking-read at every `prepare`. No rendering defect — `withAssMkvSupport` reads the container's own copies and a name collision resolves to the same face — but redundant network, redundant storage and redundant work, in flat contradiction of four documented claims.
  1. **`fonts()` is now guarded on `quality.isTranscoded`, exactly as `audioSidecars()` is and for the same reason**, and the KDoc says why it has to be its own condition rather than a corollary of the sidecar one.
  2. **The test that "pinned" the ORIGINAL case was the one that hid it.** It passed `external = false`, the single value for which the old claim held. It keeps its case and gains the sibling — `external = true` at `ORIGINAL`, asserting the sidecar *is* planned and the fonts are *not*.
  3. **Two KDocs said the opposite of the code and are corrected.** `FontSpec.path` named `AssHandler.addFont` — the exact call this feature exists to avoid, so a maintainer following it would have reintroduced the silent fallback the fix was written for. And `fonts()`'s third filter claimed a missing `fileName` makes an attachment unaddressable "because libass matches on it", which contradicts `sanitisedFileName`'s KDoc four lines below saying (correctly) that the lookup key is the face's own family names; the skip is real but its reason is "nothing to name the stored file after".
- **Reason:** governance rule 4-adjacent and the audit's "fix the sibling too" — `subtitles()`'s two-part condition *is* the sibling, four functions above the new code, and the wave read only half of it. This is the class the checklist names as the most recidivist in the repo, and the gate caught it doing exactly what it was written to catch.
- **Also done, to keep detekt honest without moving a threshold:** the eight font cases move to their own `DownloadFilePlannerFontsTest`, because adding the ninth pushed the parent class past `LargeClass`. Splitting a cohesive new branch out is the answer to that rule; raising it would not be. `FakeDownloadUrlFactory` becomes `internal` so both classes share one fake. `fonts()` itself carries a targeted `@Suppress("LongParameterList")`, matching `plan()` and `media()` beside it.
- **Reviewed and deliberately not changed** (raised by the gate, refuted on verification, recorded so they are not re-raised): the blocking `File.readBytes()` on `prepare` and the never-cleared font set are both recorded trade-offs in the entry above, and the "registered %d of %d" log cannot count faces libass accepted because `Ass.addFont` returns `void`.
- **Review result:** 5 confirmed of 15 raised across 5 lenses, all low severity; three were this one defect seen from three angles, two were the KDoc contradictions. 10 refuted.
- **Tests:** none weakened. `DownloadFilePlannerFontsTest` holds nine cases; the new one is the external-sidecar-at-ORIGINAL sibling.

## 2026-08-29 — subtitle appearance: size and background for the subtitles the app draws itself, defaulting to the device
- **Scope:** `core/common/model/SubtitleAppearance.kt` (new), `core/datastore` (`AppPreferences`, `DataStoreAppPreferences`, `PreferenceKeys`), `player/ui/SubtitleAppearanceStyle.kt` (new), `player/ui/PlayerScreen.kt`, `player/ui/PlayerUiState.kt`, `player/ui/PlayerViewModel.kt`, `feature/settings` (`SettingsUiState`, `SettingsViewModel`, `SettingsScreen`, `SettingsCategoryScreens`, `SettingsRows`, `SettingsSummaries`), 70 `strings.xml`, tests, `docs/features/playback.md`, `docs/features/settings.md`.
- **Plan said:** nothing. `docs/PLAN.md`'s M9 settings scope lists skip modes, PiP, download quality/Wi-Fi, storage and theme; M14 track 6 is the ASS/SSA spike. Subtitle *appearance* — how large the app draws a subtitle and what it draws behind it — appears nowhere, for any format.
- **Done instead — user-requested scope addition, built on the established row idiom.** Two preferences in Settings → Playback → Subtitles, above the styled-ASS switch: **Text size** (Follow the device / Small / Normal / Large / Larger) and **Background** (Follow the device / None / Translucent / Solid).
  1. **Both default to `SYSTEM`, and that is the load-bearing decision.** `PlayerView` untouched calls `setUserDefaultTextSize()` and `setUserDefaultStyle()`, which read Android's `CaptioningManager`. Any other default would silently override a caption size a user set in accessibility settings and would change how every existing install looks on upgrade. `SYSTEM` is not "no preference" — it is the explicit choice to defer, and the two `null`s that carry it are what route back to those two Media3 calls.
  2. **Applied through two independent calls, not one style object**, so size can follow the device while the background is overridden or the reverse. `NORMAL` is deliberately `SubtitleView.DEFAULT_TEXT_SIZE_FRACTION` (0.0533): the option a user reads as "normal" has to be what the player would draw with no preference at all.
  3. **The outline rides with the background rather than being its own setting.** It is only load-bearing when there is no box — white-on-white is unreadable — so `NONE` is outlined and the other two are not. Offering it separately would let a user build the one combination that cannot be read.
  4. **Collected, not read once — the opposite of the styled-ASS switch beside it.** These reach `PlayerUiState` and are applied in the `AndroidView`'s `update`, so a change made in Settings redraws the cue on the playback already on screen. That is possible here and not for libass because nothing about the renderers, extractors or parser depends on them; DECISIONS 2026-08-28 records why the ASS toggle cannot do the same.
  5. **Media3's renderer only, and the copy says so.** With styled ASS on, an ASS/SSA cue is parsed by `AssNoOpSubtitleParser` and drawn by libass from the script's own styles, so `SubtitleView` has no cue of that track to draw and these settings have nothing to act on. Every other format — and ASS/SSA whenever that switch is off — is drawn here. The group's supporting line states it rather than leaving a user to discover that one format ignores the size they chose.
- **Reason:** the request. It is also the gap the styled-ASS A/B made visible on device: with libass off, an SSA line falls back to the platform caption style — an opaque black box — and nothing in the app could change it.
- **Design-first rule, and why this is exempt:** CLAUDE.md sends new UI through Claude Design. This adds no visual pattern — two `SettingsChoiceGroup`s of `SettingsChoiceRow`s, the same components the skip modes, download quality and theme already draw, in an existing section of an existing page. The one component change is an optional `supportingText` on `SettingsChoiceGroup`, defaulting to `null` so every existing caller is untouched. A **subtitle preview** would be new UI and is deliberately not built here; it is the obvious follow-up and belongs on a canvas first.
- **Not done:** no per-item override, no colour, no font, no position, no edge style beyond the outline that comes with `NONE`, and nothing in the player's own subtitle sheet — the picker there still only chooses a *track*. The playback summary row is unchanged: both settings default to following the device, and a summary naming a setting nobody had touched would crowd out the two that say something (its KDoc, which said "four preferences", now says six and why).
- **Tests:** none weakened. New: `SubtitleAppearanceStyleTest` (SYSTEM is the only deferring option for both; both defaults are SYSTEM; the sizes are a strictly increasing ramp in declaration order, which is the order the picker draws; `NORMAL` equals Media3's own default fraction; the background ramp runs clear → opaque and only the clear one is outlined; an unknown stored name decodes to SYSTEM). `DataStoreAppPreferencesTest` gains the two defaults, a round trip, an unreadable-name decode and an emission case. `SettingsViewModelTest` gains the write-through for both and the follow-the-device projection. `PlayerViewModelTest` gains the default and — the one that matters — that a change mid-playback reaches the item on screen. `SettingsCategoryPagesA11yTest` gains two cases: "Follow the device" now appears twice on the Playback page, so each row's description must repeat its own group name, and the new group caption is drawn without being spoken. `validate_i18n.py` green across 759 locale files.
## 2026-08-29 — Settings owns the Wi-Fi-only switch outright; the Downloads screen answers "why is nothing moving" instead
- **Scope:** `core/network/connectivity/ConnectivityMonitor.kt`, `AndroidConnectivityMonitor.kt`, `data/downloads/DownloadRepository.kt`, `impl/DownloadRepositoryImpl.kt`, `engine/MeteredConnection.kt` (KDoc only), `feature/downloads/DownloadsUiState.kt`, `DownloadsViewModel.kt`, `DownloadsScreen.kt`, `feature/downloads/src/main/res/values*/strings.xml` (three strings added and three removed across 70 files), `DownloadsUiStateTest`, `DownloadsViewModelTest`, `DownloadRepositoryImplTest`, `ConnectionStateProviderTest`, `docs/features/downloads.md`, `docs/features/offline-read.md`, `docs/ARCHITECTURE.md`.
- **Plan said:** `docs/PLAN.md` names the preference only as an *input* — M7's enqueue step takes "constraints from prefs (UNMETERED if Wi-Fi-only…)" and the M7 DoD is "Wi-Fi-only honored". It says nothing about where the control the user flips lives, and nothing about the Downloads screen's chrome beyond the pipeline it drives. So the plan is silent, and this is logged anyway: it is a deliberate reversal of shipped behaviour, removing a control the user could reach from the Downloads tab since M7.
- **Done instead — the switch leaves the Downloads screen entirely, and a conditional notice replaces it.**
  1. **`WifiOnlyToggle` and `NetworkStatPanel` are deleted.** Both wrote `AppPreferences.downloadOverWifiOnly`, and so does Settings › Downloads' own row: one key, two controls, which is a duplicated *control*, not a state bug. `StorageCard` becomes storage-only and `WideSummary` drops from three equal panels to two. Settings is the sole owner.
  2. **`WaitingForWifiNotice` appears only when the preference is *currently* the reason nothing is moving** — `wifiOnly && onMeteredNetwork && wifiBlockedCount > 0`, derived on `DownloadsUiState` as constructor-body `val`s like everything else there (the queue emits two to six times a second; a `get()` would re-walk it per read). The rest of the time the screen carries no preference at all, which is the point: a setting nobody is currently blocked by is Settings' business.
  3. **`wifiBlockedCount` counts `QUEUED` and `DOWNLOADING` and nothing else.** `DownloadStatus`' own KDoc is the authority: `PAUSED` is a user decision that survives process death, and a download stopped by leaving Wi-Fi goes back to `QUEUED` so the constraint resumes it. A user-paused or errored row is not waiting for a network, and letting it raise the notice would make the app blame the connection for the user's own tap.
  4. **`DownloadsChromeState.wifiOnly` becomes `queuePausedForWifi`** — the derived verdict, not the raw preference. The chrome's stated rule (every field a scalar or a value type from this module) is unchanged; it simply no longer needs to know what the preference says, only what follows from it.
- **`ConnectivityMonitor` gains `isMetered`, from the *same* registration.** `AndroidConnectivityMonitor` now derives both flows from one private shared `Flow<NetworkFacts>`: `NetworkCapabilities` answers "has internet" and "is metered" in one object, so a second `registerDefaultNetworkCallback` would be a second system registration for a fact the first one already has. The `NET_CAPABILITY_INTERNET`-not-`VALIDATED` choice, its LAN-Jellyfin rationale, the null-`ConnectivityManager` fallback and the `distinctUntilChanged().conflate().shareIn(WhileSubscribed(replayExpiration = 0), replay = 1)` treatment are all preserved verbatim on the shared upstream.
  **`isMetered` is `false` when there is no network at all**, and is gated on the same `NET_CAPABILITY_INTERNET` `hasNetwork` reads, so the two can never disagree about whether a transport counts. "Not on a metered network" is the honest answer when there is no network to be metered; a notice saying "waiting for Wi-Fi" at an offline device would be a lie, and that device already has the offline banner. The null-manager fallback is `false` here — matching `AndroidMeteredConnection`'s existing "no connectivity service reads as unmetered" rule — while `hasNetwork`'s stays `true`.
- **Routed through `:data:downloads`, not a new module edge.** `feature/downloads/build.gradle.kts` carries a deliberate "no `:core:network` edge" comment; it still does. `DownloadRepository` gains `onMeteredNetwork: Flow<Boolean>`, delegated in the impl to the injected `ConnectivityMonitor.isMetered`, and the ViewModel's projection `combine` takes it as a fourth source.
- **The metered-connection sibling is documented in both directions rather than unified.** `engine/MeteredConnection` stays exactly as it was — an `internal`, synchronous, one-shot answer for `SubtitleSidecarTopUp`, which runs on the application scope outside the worker's `UNMETERED` constraint and must decide once before it starts. Its KDoc and `DownloadRepository.onMeteredNetwork`'s now each name the other and say why both exist: collecting a flow for a single boolean would cost a coroutine and a subscription, and polling a one-shot on a timer would give a UI that lags the radio. Undocumented, this is exactly the duplicated-sibling class the audit checklist names.
- **Copy.** Three new strings in all 70 files (`downloads_wifi_wait_title` / `_body` / `_action`), three removed from all 70 (`downloads_wifi_only`, `downloads_stat_network`, `downloads_stat_network_helper` — each confirmed unreferenced first). The action reads *Turn off Wi-Fi only*, naming the Settings row verbatim: it flips a **persistent** preference, so it must not read as a one-time exception ("Use cellular just now"), and it must name the thing the user will later look for to undo it.
- **Accessibility.** Title and body are one merged node (`semantics(mergeDescendants = true)`) carrying `LiveRegionMode.Polite`; the `TextButton` deliberately stays outside that merge as its own focusable action, and carries `Dimens.MinTouchTarget`. **Polite, not Assertive**, and the code says so where the reader will ask: `SettingsCategoryScreens`' missing-storage-volume warning a few files away is Assertive, and the difference is that a vanished volume is losing data right now while a metered connection is merely waiting. The notice is not `:core:ui`'s `ErrorBanner` — red and failure-shaped for a state that resolves by itself is the wrong register.
- **Drawn in both layout branches.** The notice sits inside `DownloadsChrome`, above `DownloadsTabRow`, on the one code path both the compact and the wide arm run through — the sibling-branch trap this screen has already paid for once.
- **Reason:** two controls over one key meant the Downloads screen owned a setting it had no reason to own, and the screen's own failure mode — a queue that sits still and does not say why — went unexplained by the very control sitting above it. Moving the switch to its one home and replacing it with a conditional explanation costs the user nothing (the notice's action reaches the same preference) and makes the stall self-explaining.
- **Tests:** none weakened. `DownloadsUiStateTest` gains a `queuePausedForWifi` truth table (on + metered + queued → true; in-flight counts; empty queue → false; a queue of only `PAUSED`/`ERROR` → false; unmetered → false; preference off → false) and pins `wifiBlockedCount`'s status set directly against the whole `DownloadStatus` enum, so adding a status silently to the count fails. `DownloadsViewModelTest`'s `chrome.wifiOnly` assertion was **updated** to `chrome.queuePausedForWifi` (its subject legitimately changed), and it gains the metered signal reaching the state and the notice clearing itself when the network un-meters. `DownloadRepositoryImplTest` pins the delegation both statically and as the monitor moves.
- **The notice's action stacks under its text, rather than sitting beside it (orchestrator review).** The first cut put icon, text and `TextButton` in one `Row` with the text column weighted. The button is not weighted, so it takes its intrinsic width first and the message gets what is left — and the message loses that race twice over. On a 390dp compact layout the inner width after `PanelPadding`, `SpaceLarge`, the icon and two gaps is about 274dp, while the English *Turn off Wi-Fi only* at fontScale 2.0 wants roughly 290dp on its own; and several translations are half again as long as the English (`values-tr`'s *Yalnızca Wi-Fi seçeneğini kapat* is 31 characters), which crosses the budget nearer fontScale 1.2. A fontScale breakpoint in the shape of `cardTitleMaxLines` would have been the local idiom, but every new locale re-opens the question it answers; stacking removes the contest instead. The icon is `Alignment.Top` rather than centred for the same reason — at large scales the body wraps to several lines and a centred icon floats off the title it belongs to. `:feature:downloads` has no instrumented suite, so nothing would have caught this on a gate.
- **`AndroidConnectivityMonitor` is unit-tested without Robolectric.** The first pass left it untested on the grounds that `:core:network` has no Robolectric and adding one is a decision to take rather than infer — true, but the premise was wrong: `LicenceViewModelTest` already mocks `android.content.Context` and `Resources` with MockK in a plain JVM unit test, so the framework classes are mockable here and no module needs to grow a Robolectric dependency. `AndroidConnectivityMonitorTest` mocks `ConnectivityManager`, captures the registered `NetworkCallback` and drives it: 8 cases covering the unmetered and metered seeds, an absent network, a transport with capabilities but no `NET_CAPABILITY_INTERNET`, a Wi-Fi→cellular transition that must flip metered *without* dropping the network, `onLost`, the null-`ConnectivityManager` fallback, and — pinning the KDoc's own claim — that collecting **both** flows costs exactly one `registerDefaultNetworkCallback`. Checked against a mutant: dropping the `hasInternet` gate from `isMetered` fails the no-internet case and nothing else, so the suite is not passing vacuously.
- **Owed:** `:feature:downloads` has no `androidTest` source set (it is on `scripts/a11y-scaffolding-allowlist.json`), so the notice's polite live region and 48dp target are pinned by code review and nothing else — `config/lint/lint.xml` disclaims Compose semantics outright and does not carry `TouchTargetSizeCheck`, so `:app:lintDebug` sees neither of them. The instrumented case belongs with the suite that allowlist entry owes. A device walk of the notice at fontScale 2.0 is unrun.

## 2026-08-29 — M14 (adversarial review, subtitle-appearance wave): the blocking font read comes off the main thread, and the caveat nobody could hear starts speaking
- **Scope:** `player/model/PlaybackMediaItemSpec.kt` (`FontSpec` carries bytes, not a path), `player/resolve/ExoMediaSourceFactory.kt` (reads them), `player/session/PlaybackSessionController.kt` (builds the spec on IO; `ioDispatcher` is a required constructor parameter), `player/session/AssSubtitleSupport.kt` (KDoc), `feature/settings/SettingsRows.kt` (`SettingsChoiceGroup`'s caption is no longer silenced), `SettingsCategoryPagesA11yTest.kt`, `ExoMediaSourceFactoryTest.kt`, `PlaybackSessionControllerTest.kt`, `DownloadFilePlannerFontsTest.kt`, `PlayerViewModelFixture.kt`, `PlayerViewModelCastTest.kt`, `STATUS.md`, `DECISIONS.md`.
- **Plan said:** two claims this repo had already written down and defended. The entry above records the blocking `File.readBytes()` inside `prepare` as **raised by the previous gate and refuted on verification** — "a recorded trade-off". And `SettingsChoiceGroup`'s KDoc said its `supportingText` "is silenced … and stays a visual aid".
- **Done instead — both were wrong, and the second review found them:**
  1. **The font bytes are read where the spec is built, not where it is prepared.** The earlier refutation conflated *reading the bytes* with *calling `Ass.addFont`*. Only the second has to happen on the player's looper before the first `createTrack`; the first is ordinary file I/O that was landing on the main thread because `PlaybackSessionController.open` runs there (it must — `prepare` binds Media3 to this looper). An item with 13 attached faces — the repo's own device-walk item — therefore opened and fully read 13 files on the UI thread at playback start, again on every `reopen` and every next-episode. `ExoMediaSourceFactory` now reads them while building the spec, `open` calls it inside `withContext(ioDispatcher)`, and `FontSpec` carries the bytes. `addFonts` is unchanged in what it guarantees and now does no I/O at all, so **the ordering fix that this whole feature turns on is untouched**: the native calls still happen inside `prepare`, before any track exists.
  2. **`ioDispatcher` has no default, unlike `mainDispatcher`.** The main one defaults because a plain-JVM test cannot resolve `Dispatchers.Main`; no such excuse exists here, and a default is exactly how a caller would silently lose the hop that keeps those reads off the UI thread. Five test constructions name a test dispatcher instead.
  3. **The subtitle-appearance caveat is spoken.** *Applies to subtitles Jellyboost draws. Styled ASS subtitles keep their own.* is the only place in the app that says the two new preferences do not touch a libass-drawn track — and it was `clearAndSetSemantics {}`, so it existed in no semantics node at all. The group's KDoc had even written the rule it was breaking ("a group whose caveat a screen-reader user needs must put it in the rows' own descriptions instead"). The two options are both worse than the third: folding it into the five rows says it five times, and silencing it loses it. The caption now gets **one traversal stop of its own**; the group *label* stays silenced, because every row does repeat that. The KDoc now states the distinction rather than one half of it.
  4. **The test that pinned (3) could not fail.** `onNodeWithContentDescription` reads `SemanticsProperties.ContentDescription`; a `Text` publishes `SemanticsProperties.Text`. The assertion held whether or not the node was cleared, and the "is drawn" half of its own name was never asserted. It now asserts the caption is present as text exactly once and appears in no row's description — each half failing under the opposite mistake.
  5. **`sanitisedFileName`'s two guarantees get the tests its language twin already had.** `takeLast` rather than `take` (so a 500-character name keeps its extension) and the `?: "font"` fallback were both unpinned while `sidecarLanguage`'s identical pair was pinned four functions above. The recidivist class again, in the test file this time.
- **Reason:** the wave's own `/adversarial-review`, which had not run before it reached `main` — it went out under "merge and push" while the gate was still owed. It raised 9, all 9 survived a refute pass, and the two substantive ones are above. A refute pass that kills nothing is itself suspect, so each was re-checked by hand against the code before being acted on.
- **Recorded, not fixed — `d08a3304` does not compile standing alone.** Its own fake gained `override val isMetered`, a member `ConnectivityMonitor` did not have until `273317a8` on the parallel `m14/downloads-wifi-notice` branch, which is not an ancestor of it (`git merge-base --is-ancestor` says no). The commit was verified in a worktree that already carried the other branch's work — the shared-main-tree hazard, in the very commit whose message warns about trusting a green line. `dad3ea67` merges the branch and every commit from there on is fine; only a bisect landing exactly on `d08a3304` or `bf9882d3` sees it. Rewriting pushed history to repair a two-commit window is the larger harm, so it stays and is written down here instead.
- **`scripts/pattern-baseline.json`'s `SubtitleAppearance.kt` line was added a commit late.** Governance rule 6 wants the baseline move in the same commit as the file it exempts; `bf9882d3` added the file and `d08a3304` added the line. The justification is sound and was given (all 16 siblings under `core/common/model` carry the same count — a shared model is public because it is shared), but it was given under a build-fix subject. Named here so the deliberate act has a record where the rule expects to find one.
- **Tests:** none weakened. New: `the spec is built off the calling thread, because that is where the fonts are read` (a recording dispatcher proves the hop happens and that it completes *before* `prepare`), `a font whose file is gone is dropped, and the rest still reach the spec`, `an overlong font file name is bounded from the tail, so the extension survives`, `a font file name that sanitises to nothing falls back rather than ending in a dot`. Changed subjects: `downloaded fonts are read into the spec` now writes real files to a `@TempDir` and asserts bytes rather than paths (its subject legitimately changed); the a11y caption case is rewritten as described in (4) and renamed to what it now checks.

## 2026-09-27 — M12 (device fix): cast transcodes re-encode their video, capped at 20 Mbps for Auto and at 1080p / level 4.2 always
- **Scope:** `player/resolve/PlaybackInfoResolver.kt` (`toPlaybackInfoDto`, `negotiateUnderTranscodeCeiling`, `withMeasuredCap` KDoc), `player/deviceprofile/CastDeviceProfile.kt` (H.264/HEVC `CodecProfile.container`), `PlaybackResolveCastTargetTest`, `CastDeviceProfileTest`, `CastSpecMapperTest`, `docs/features/chromecast.md`, `docs/features/auto-quality.md`, `STATUS.md`.
- **Plan said:** M12 — "negotiates PlaybackInfo with a static conservative `CastDeviceProfile` (H.264 High L4.2 ≤1080p + AAC/MP3 direct, HLS-ts transcode otherwise, VTT external subs, image subs burned in)". The shipped reading of "HLS-ts transcode" (H.264 + AAC) left the server free to stream-copy compatible video into the segments, and cast Auto was exempt from the 20 Mbps transcode ceiling (DECISIONS 2026-08-15, Auto quality).
- **Done instead:**
  1. **No video stream copy for a cast transcode.** A cast `PlaybackInfoDto` carries `allowVideoStreamCopy = false`; a local one leaves the field `null` (the server's default). Jellyfin 10.11 passes the flag into `StreamBuilder`'s options, where it only affects `GetVideoTranscodeProfile`'s copy ranking — direct play and direct stream never consult it — and `MediaInfoHelper.SetDeviceSpecificData` appends `&allowVideoStreamCopy=false` to the returned `TranscodingUrl`, so the encoder request carries it with no help from `CastSpecMapper` (which passes the URL through unchanged; a test pins that). Audio copy stays at the server default.
  2. **Cast Auto transcodes get the ceiling.** `negotiateUnderTranscodeCeiling` now applies to cast: a cast Auto negotiation that comes back `TRANSCODE` with no cap (the profile's 120 Mbps) is re-negotiated once at `AUTO_TRANSCODE_CEILING` (`PlaybackQuality.HIGH`, 20 Mbps). Cast Auto is still never *measured*, a cast direct play keeps the uncapped answer, and a hand-picked quality is never touched. A `null` cap counts as over the ceiling for cast only, so local behaviour is unchanged.
  3. **The cast video codec profiles are containerless**, mirroring `DeviceProfileBuilder`. Scoped to `mp4`, the H.264 level/width/height conditions never applied to the `ts` transcode output, so a 4K source could be transcoded to 4K H.264 above level 4.2. Direct play is unaffected (`mp4` is the only container H.264/HEVC are direct-played in, and the conditions are identical); VP8/VP9 in `webm` carry no video codec profile, so nothing new constrains them.
- **Reason:** measured on a Chromecast Ultra (Default Media Receiver) against 10.11.11 with a typical library file (mkv, H.264 1080p, EAC3 5.1): the server stream-copied the video and laid the playlist out on the file's keyframes (1.4–14 s segments), but ffmpeg restarted mid-file with `-ss` (every resume, transfer, or seek past the encoded range) cuts at `-hls_time` from its restart point. Segments then went missing (a request for one returned a later one's content) or differed from their listed duration and start, and the receiver, which trusts the playlist, stalled in `BUFFERING` forever — reproduced four times at four positions. The same request with `AllowVideoStreamCopy=false`, `VideoBitrate=20000000` and `MaxWidth=1920` re-encoded (hardware, ~14× realtime on the test server) into fixed 3.003 s segments [corrected 2026-09-27: the length is a whole number of frames and depends on the frame rate — 3.003 s at 23.976 fps, 3.000 s at 24 fps; see "a cast transcode starts early in its segment"] that matched their files, even from mid-film. Forcing the re-encode at the uncapped cast Auto's measured `VideoBitrate=119616000` would have traded one stall for another, hence (2); (3) is the sibling of the containerless fix local playback already carries.
- **Cost, accepted:** a transcode that could have been a cheap copy now occupies the server's encoder; a server without hardware encoding may not keep 1080p realtime, and the quality picker is the lever there. Local playback keeps stream copy: ExoPlayer was never measured stalling on it.
- **Tests:** none weakened. New in `PlaybackResolveCastTargetTest`: `a cast negotiation forbids video stream copy, and a local one leaves it to the server`, `a cast direct play is still offered when stream copy is forbidden`, `a cast auto transcode is re-negotiated at High's rung`, `a cast auto direct play keeps the uncapped answer`, `a hand-picked cast cap above the ceiling is transcoded at exactly what was asked for`, `a missing cap is over the ceiling for cast only, never for an unmeasured local transcode`. New in `CastDeviceProfileTest`: `the video caps are not scoped to a container, so they bound the ts transcode too`, `unscoping the video caps leaves VP8 and VP9 in webm unconstrained`. New in `CastSpecMapperTest`: `the server's no-stream-copy flag reaches the receiver on the transcode URL`. The existing `a cast auto request is still sent uncapped` holds unchanged (pass 1, direct play).
- **Owed:** a Chromecast device walk (STATUS.md).

## 2026-09-27 — Cast device-walk fixes: play/pause reverses the player's intent; one SyncPlay control test's setup follows
- **Scope:** `player/session/PlayerHandle.kt` (new `playWhenReady`, `PlayerEvent.Buffering`, `RemoteItemMissing`/`RemoteItemMissingCleared`), `ExoPlayerHandle`, `RoutingPlayerHandle`, `cast/CastPlayerHandle`, new `cast/RemoteItemPresence`, `cast/CastSessionCoordinator`, `cast/CastStatusHolder` (`suspended`), `cast/CastSessionMonitor`, `cast/CastPlaybackHost`, `ui/PlayerViewModel`, `ui/PlayerCastBridge`, `ui/PlayerUiState`, `ui/PlayerControls`, `ui/PlayerScreen`, two strings in all 70 files, `test/.../ui/PlayerSyncPlayTest.kt`.
- **Plan said:** M12: "Full control parity: transport, …" and "`CastSessionCoordinator` `@Singleton` owns session state, flips routing, and keeps the progress ticker on the detached scope after the screen closes." Nothing about what the toggle reads, buffering, a receiver dropping the item, or a suspended session.
- **Done instead:** not a divergence from the plan's architecture — the same seams, filled in — but a change of shipped semantics worth recording. (1) `PlayerViewModel.togglePlayPause` reverses `PlayerHandle.playWhenReady` rather than `snapshot().isPlaying`: a receiver's snapshot is invalid (all zeroes) for seconds after every load, and a player buffering toward play is not "playing" yet a tap on it means pause. Locally the two agree in steady state. (2) A receiver that drops the item while the session stays up is judged gone after a 10 s grace period by the coordinator; with a screen attached it is **not** auto-reloaded (the screen goes paused, Play re-sends it), without one the coordinator sends the one stop report and stops its ticker. (3) `PlayerCastBridge.castSource` is `null` once the session's stop is reported, so a screen leaving after a natural end no longer hands the coordinator a source to report a second time at session end.
- **Test adjusted (setup only, assertion unchanged):** `PlayerSyncPlayTest` › *solo, the very same actions still drive the player directly* opened a session with `playWhenReady = true`, never let it start playing, and asserted a toggle calls `play()`. Under (1) that tap correctly pauses — the old expectation encoded exactly the device-walk bug (a player buffering toward play answered a tap with play). The test's subject is that solo actions reach the player directly, so its setup now makes the player explicitly paused before the tap; `playCount shouldBe 1` and every other assertion stand. The pause direction is pinned by the new `PlayerTransportTest`.
- **Reason:** found on a device walk with a Chromecast Ultra: pause sent play, ±10/30 s skips seeked to 0:00, a buffering receiver showed a Play icon, and a receiver that unloaded the item left the app ticking "Skipping a progress tick" for five minutes before silently routing home.


## 2026-09-27 — Cast: a casting bar in the chrome, reattach instead of reload, and a notification that keeps the back stack
- **Scope:** new `player/cast/CastNowPlaying.kt` (`CastNowPlaying`, `CastingItem`, `DetachedCast`), new `player/cast/CastNotificationActivity.kt` (+ `CastNotificationIntents`), `cast/CastSessionCoordinator.kt` (`detached` flow, `heldSourceFor`, orphan stop in `attachHost`, `readReceiver`, `receiverBuffering`, `toggleDetachedPlayback`), `cast/CastPlaybackHost.kt` (`heldSourceFor`, `CastReceiverHold`), `cast/JellyboostCastOptionsProvider.kt`, `player/src/main/AndroidManifest.xml`, `ui/PlayerCastBridge.kt`, `ui/PlayerViewModel.kt` (`adoptCastSession`); `:app` — `MiniPlayer.kt` (`CastingBar`, shared `MiniPlayerSurface`/`MiniPlayerRow`), `AppChrome.kt` (`showsCastingBar`, `castingBarAction`, `showsMiniPlayer(castingBarShown)`), `AppScaffold.kt`, new `CastingBarViewModel.kt`, new `CastNotificationRoute.kt`, `MainActivity.kt`, `MainViewModel.kt`; two strings in all 70 `:app` files; `docs/features/chromecast.md`, `docs/ARCHITECTURE.md`, `STATUS.md`.
- **Plan said:** M12 — "Deferred to M12-phase-2: … post-process-death session reattach, Output Switcher, styled-receiver branding …", and the phase plan (`docs/notes/chromecast-m12-plan.md` decision 10): "**PlayerScreen is the remote control** while casting … no separate mini-controller in v1." `docs/features/chromecast.md` listed "A mini-controller, a styled receiver, the Output Switcher" as not in v1.
- **Done instead:**
  1. **A casting bar in the chrome** — the divergence. Whenever this app has a film on a receiver and no player screen is attached (the coordinator holds a detached source), the chrome's bar slot shows it: artwork, title, "Casting to <device>" ("Reconnecting to <device>…" while suspended), a progress line, one play/pause button that drives the receiver, and a tap that opens the player. **No new visual design:** it is the music `MiniPlayer`'s own surface (glass pill, `BottomNavFill` tint, `popShadow`, 2 dp progress line, `RadiusXl`, 640 dp max width, 64 dp min height), row (44 dp artwork, `SpaceMedium` gaps, the same title/subtitle styles and marquee) and slot (same alignment, `miniPlayerBottomOffset`, the same enter/exit animations, the same `chromePadding` clearance) — both bars now render through the shared `MiniPlayerSurface`/`MiniPlayerRow`, the music bar unchanged. Only the transport differs: one button instead of three, with the player's buffering treatment (Pause kept, a ring inside the button's bounds). That is why this stays inside CLAUDE.md's exemption for minor, non-novel UI and did not go through Claude Design. **Cast wins the slot**: music never casts (M13), but it can play locally once the film's screen has closed; the bars would share one slot, and the television has no other way back.
  2. **Reattach instead of reload.** Opening the player for the item the receiver already holds adopts the coordinator's detached source: no `PlaybackInfo`, no `prepare`, no start report, no stop report. "Holds" in code: the detached source's `itemId` equals the route's (compared as a `UUID`, so case never matters), the session is connected, the coordinator is not inside a dropped-item grace period, and the receiver's reading is valid **or** it is buffering (`PlayerEvent.Buffering`). The screen attaches with that very instance as its `castSource`, which `attachHost` recognises by identity; its ticker then reports under the same play session id the coordinator's ticker was using. Not claimed through the video/music handover — nothing is prepared on this device's player.
  3. **The orphan's stop.** `attachHost` used to drop a detached source silently. A source the attaching screen did not adopt (another item, or the same item renegotiated, or a receiver that had let go) is now stop-reported there, once, at the last valid reading anyone took for it (`readReceiver`, seeded at detach and refreshed by the ticker and the bar) — by then the receiver is loaded with the new item and its reading belongs to that.
  4. **The notification opens the player without wiping the app.** `setTargetActivityClassName` names a new trampoline, `CastNotificationActivity` (in `:player`, so the options provider names it directly and `:player` still does not depend on `:app`), with its own `taskAffinity`, `noHistory`, `excludeFromRecents` and `Theme.NoDisplay`. The framework's `NEW_TASK | CLEAR_TASK | TASK_ON_HOME` now clears only the trampoline's own task; the trampoline starts the launcher activity (resolved at runtime) with `NEW_TASK | SINGLE_TOP` and `ACTION_OPEN_CASTING_PLAYER`, then finishes. `MainActivity` turns that into a request (`MainViewModel.openCastingPlayerRequested`, a state so a tap during the splash waits for the graph) in `onCreate` (fresh start only; a Recents relaunch is ignored) and `onNewIntent`, and `AppScaffold` routes it (`castNotificationRoute`): the casting item's player, left alone if a player for it is already on top, replacing a player for another item; nothing if the player on top is the attached one; Home if nothing is cast; nothing while signed out.
- **Reason:** found on a device walk with a Chromecast Ultra. Leaving the player while casting left the television playing with no way back but the Cast icon; opening the same film from Resume stopped and restarted the receiver and started a second server transcode; and a tap on the Cast notification from inside the player destroyed the player screen and landed on Home.
- **Still deferred:** reattach after **process death** (the coordinator's detached source dies with the process, so the bar and the notification's player route are empty then — the notification opens Home), the Output Switcher, a styled receiver.
- **Tests:** none weakened. `PlayerViewModelCastTest`'s setup moved verbatim into a new `PlayerViewModelCastFixture` so the reattach cases could live in their own `PlayerViewModelCastReattachTest` (detekt's `LargeClass`); every existing test and assertion is unchanged. New: `PlayerViewModelCastReattachTest` (8), `CastSessionCoordinatorTest` (+17), `CastNowPlayingTest` (10), `CastNotificationIntentsTest` (4), `:app` `CastingBarTest` (15, three classes), `MainViewModelTest` (+1), and an instrumented `CastingBarSemanticsTest` (4; compiled, not run — no device in this session).
- **Owed:** a device walk (STATUS.md).

## 2026-09-27 — Cast (data-loss fix): a stop is sent at the last valid reading, a positionless one is sent `failed`, and a film comes home where the television was
- **Scope:** `player/report/PlaybackReporter.kt` (`reportStop`, `sendStopReport`), `cast/CastSessionCoordinator.kt` (`onCastEnded`, `detachHost`, `heldSourceFor`), `cast/CastPlaybackHost.kt` (`CastPlaybackHost.lastValidReading`, `CastReceiverHold.lastValidReading`), `ui/PlayerCastBridge.kt`, `ui/PlayerViewModel.kt` (`ActiveSession.lastValidReading`, `rememberReading`, `vouchedReading`, `onCastEnded`, `adoptCastSession`, `endCurrentSource`, `reopenSession`, `onResolveFailed`), `PlaybackReporterTest`, `CastSessionCoordinatorTest`, new `PlayerViewModelCastEndTest`, `PlayerViewModelCastReattachTest`, `PlayerViewModelCastFixture`, `docs/features/chromecast.md`, `STATUS.md`.
- **Plan said:** M12 — the coordinator "sends the final stop report when a session ends with nobody watching"; the cast→local transfer reopens the film where the cast player was. The shipped rule (DECISIONS 2026-09-27, device-walk fixes; CAST-01) was: a stop whose snapshot is invalid "carries no position", and a cast session ending on an invalid snapshot comes home at the source's `startPositionTicks`.
- **Done instead:**
  1. **Root cause, as reproduced on a device.** A session disconnected from the Cast notification ends with the receiver already gone, so the coordinator's final `routing.snapshot()` is invalid. `PlayerViewModel.onCastEnded` then (a) reopened the film locally at `current.startPositionTicks` — for a reattached source that is where the film was *first sent* (0 for the reproduced film), never the live position — and (b) closed the session through `endCurrentSource(at = invalid)`, whose `reportStop` sent `POST /Sessions/Playing/Stopped` with **`PositionTicks = null`, `Failed = false`**. Jellyfin's `SessionManager` reads a positionless, non-failed stop as "played to completion" and resets the user's `PlaybackPositionTicks` to 0 (it logs "Stopped at unknown") — that is the report that wrote 0 (and bumped last played). The paused local reopen then kept the loss: its progress ticks reported 0 every five seconds and wrote 0 into the local user-data row too. The coordinator's detached end (`reportStopDetached(orphaned, last)`) and an orphan with no reading had the same positionless stop.
  2. **The last valid reading is tracked per session and preferred everywhere.** `ActiveSession.lastValidReading` (lifetime exactly the source's; a new session starts `null`, a reattached one is seeded from the coordinator's `CastReceiverHold.lastValidReading`) is fed by every reading the screen takes of its own player — the UI tick and the reporting ticker. `onCastEnded` resolves the resume point synchronously — routing is already local by then, so the next tick would read the idle local player's zero — (valid `at` → last valid reading → the source's start only if nothing valid was ever read), reopens there, and hands that same snapshot to the stop. `endCurrentSource`'s default, `reopenSession` and `onResolveFailed` use the same rule. The screen hands its reading to the coordinator on detach (`CastPlaybackHost.lastValidReading`); the coordinator's detached `onCastEnded` uses `last` if valid, else its `lastHeldReading`. Not `RemoteItemPresence.lastHeld` (lives per cast load inside the handle) nor `PlaybackPositionTracker` (moved by optimistic seeks — a position asked for, not read).
  3. **A stop that still has no valid position is sent `failed = true`.** The plan's and CAST-01's "carries no position" was meant to leave the user's data alone, and against a real server it does the opposite. `failed` is the only field that makes the server skip the user-data update while still closing the session; the encoder kill and the "nothing written locally" rule are unchanged. An *ended* item (`hasEnded`) with an invalid snapshot is not flagged: "played to the end" is then the truth.
  4. **The adopted session's position** (`adoptCastSession`) starts from the coordinator's last valid reading rather than the source's `startPositionTicks` when the receiver is still buffering. The source itself is **not** rewritten with the live position: `attachHost` recognises adoption by instance identity, and a copy would be reported as an orphan.
- **Tests:** none weakened. **One expectation changed on purpose:** `PlayerViewModelCastReattachTest` › *a receiver still buffering the film is reattached to, and shown buffering* asserted the screen shows `source.startPositionTicks` when the hold's reading is invalid — exactly the fallback that produced 0:00 on the device. It now asserts the coordinator's last valid reading (the television's position); the rest of the test is unchanged. `PlaybackReporterTest` › *an invalid final snapshot closes the session without touching the position* keeps every assertion and gains `failed shouldBe true`. New: `PlaybackReporterTest` (+1), `CastSessionCoordinatorTest` (+3), new `PlayerViewModelCastEndTest` (4; split from `PlayerViewModelCastTest` for detekt's `LargeClass`), `PlayerViewModelCastReattachTest` (+3). The server's positionless-stop behaviour is Jellyfin's `SessionManager.OnPlaybackStopped` as matched by the device log; no server source is vendored here, so it is not unit-testable — the device walk in STATUS.md confirms it.
- **Owed:** a device walk (STATUS.md).

## 2026-09-27 — Cast (data-loss fix, second): a zero after a later valid reading is never a position, and a torn-down cast player reads invalid
- **Scope:** `player/model/PlaybackSnapshot.kt` (new `contradicts`), `cast/CastPlayerHandle.kt` (`reading()`), `cast/CastSessionCoordinator.kt` (`readReceiver`, `onCastEnded`, `onItemLost`), `ui/PlayerViewModel.kt` (`vetted`, `rememberReading`, `vouchedReading`, `onTick`, the reporting ticker, `onCastEnded`, `onCastItemLost`, `seekTo`, `seekBy`, `releaseSession`), new `PlaybackSnapshotTest`, `PlayerViewModelCastEndTest`, `PlayerViewModelCastReattachTest`, `CastSessionCoordinatorTest`, `docs/features/chromecast.md`, `STATUS.md`.
- **Plan said:** as in the entry above; CAST-01 made `PlaybackSnapshot.isValid` the only test of whether a reading belongs to our item.
- **Done instead:**
  1. **Root cause (the device walk after the first fix).** The log's "Bringing … back to this device at 0 ticks" came from `PlayerViewModel.onCastEnded`, whose `known = at.takeIf { it.isValid } ?: lastValidReading` accepted a **valid** reading at position 0. `CastSessionCoordinator.onCastEnded` reads the routing handle *before* switching it to local (that order was right), but the cast handle's reading was already stale. media3-cast 1.9.0's `RemoteCastPlayer.setCastSession(null)` (read from the bytecode) nulls `remoteMediaClient` and fires `onCastSessionUnavailable` **without** `updateInternalStateAndNotifyIfChanged`, so its timeline still holds our item. `CastPlayerHandle.reading()` then passes `holdsLoadedItem()`, and `getCurrentPosition()` falls back to `lastReportedPositionMs`, the last `onProgressUpdated`, which is 0 once the receiver has been stopped by the notification's X. The same zero could also reach `lastValidReading` through a UI or reporting tick in that window, and the idle local ExoPlayer, valid at 0 by definition, answers any read after the routing switch (the screen's ticker, `endCurrentSource`'s default). So the stop went out as `PositionTicks = 0`, and the paused local reopen at 0 kept writing 0 through its progress ticks and the `UserData` push behind each. The coordinator's hypothesis (a read after the switch) is real as a sibling path, but not the one the log shows, since "Bringing … at 0" is logged before any such read. It is guarded as well.
  2. **The zero rule.** `PlaybackSnapshot.contradicts(lastValid)`: valid, not ended, position 0, while the last valid reading is further in. Such a reading is treated as invalid wherever a reading is used (`PlayerViewModel.vetted`, `CastSessionCoordinator.readReceiver`, the detached end and the detached dropped item). The only legitimate zero after progress is the user's own seek, so `seekTo` moves the session's last valid reading to the target first. Accepted cost: a receiver restarted at 0:00 by another sender or the television's remote is ignored until its next reading past zero (about a second); the stop or progress in that second carries the previous position instead of 0.
     **Amended the same day after the wave's review — the rule was too broad.** "Only `seekTo` makes a zero believable" is false for a local player: SyncPlay commands (`SyncPlayCommandScheduler` seeks the player directly; in a group `seekTo` returns before its update) and media-session / notification / Bluetooth seeks (`SyncPlayAwareForwardingPlayer`) move it without passing through the screen, and those zeros were being refused, so the stop reported the stale position. The rule now applies only where a reading cannot be vouched for: in `PlayerViewModel.vetted`, a receiver's reading for a session opened on the receiver (`ActiveSession.onReceiver`), plus a new, stricter case — any reading from the *other* player than the session was opened on (the idle local player after routing fell back, at 0 or at its pre-cast position) is invalid outright. The coordinator keeps it only for the session end's final read and a detached dropped item's last held reading; `readReceiver` (the detached ticker, the bar) records a zero as it is, so a restart from the television's remote while detached is a real position. The anchor-on-seek-discontinuity alternative (`onPositionDiscontinuity` SEEK through the event bridge) was not taken: for a local session the rule no longer applies, and for a receiver `RemoteCastPlayer` reports a SEEK discontinuity only for its own `seekTo`, which the screen's `seekTo` already covers. A receiver sent to 0:00 by the television's remote while a screen is attached is still ignored until its next nonzero reading (about a second).
  3. **No live client, no reading.** `CastPlayerHandle.reading()` is invalid while `remoteMediaClient()` is `null`. It can't be unit-tested without a Cast stack; the consumer-side rule in (2) is what the tests pin, and it holds whether the stale zero reaches us through the handle or anything else.
- **What the `POST /UserItems/{id}/UserData` every 5 s is:** `PlaybackReporter.reportProgress` → `UserDataRepository.setPosition`, which stores the row and immediately pushes the whole row (`pushFullState`). It writes whatever the tick carried. After the transfer home it wrote 0 because the reopen started at 0; it now starts at the last valid position, and a contradicting zero never reaches a tick.
- **PlayCount +1:** most likely the local reopen's `POST /Sessions/Playing`, since Jellyfin counts a play at playback start. This is not verified against server source (none is vendored here).
- **Tests:** none weakened, no expectation changed. New: `PlaybackSnapshotTest` (4), `PlayerViewModelCastEndTest` (+4), `PlayerViewModelCastReattachTest` (+2, one being the device sequence: the torn-down zero before the routing switch, the idle local zero after it, and the ticker firing in between), `CastSessionCoordinatorTest` (+3). All but the seek-to-zero case fail on the code before this change (8 of 9 run; the seek case already passed and pins the exception).
- **Owed:** the same device walk (STATUS.md).

## 2026-09-27 — Cast wave review: detached readings must be about the detached source, loads carry the intent, the label is the tap's rule
- **Scope:** `session/PlayerHandle.kt` (`preparedSource`, public `tapPlays`), `session/RoutingPlayerHandle.kt`, `cast/CastPlayerHandle.kt` (`preparedSource`, the load through `loadOnReceiver`), `cast/CastMediaItemConverter.kt` (new `loadOnReceiver`), `cast/CastSessionCoordinator.kt` (`readReceiver`/`detachedReading`/`receiverHoldsDetached`, `heldSourceFor`, `onCastEnded`, `onCastStarted`, `receiverSettledPaused`), `cast/CastPlaybackHost.kt` (`onCastStarted(…, playWhenReady)`), `cast/CastNowPlaying.kt` (`CastingItem.isSettledPaused`), new `cast/CastStatusAnnouncement.kt`, `ui/PlayerCastBridge.kt`, `ui/PlayerViewModel.kt` (`vetted`, `receiverVetted`, `meansToPlay`, `ActiveSession.onReceiver`, `onCastStarted`, `reopenSession`, `onResolveFailed`, `onTick`), `ui/PlayerUiState.kt` (`receiverSettledPaused`), `ui/PlayerScreen.kt` (`CastingBackdrop`), `:app` `AppChrome.kt` (`castingBarAction`), `MiniPlayer.kt`; tests and docs listed below.
- **Plan said:** M12's reporting and transport rules as amended by the three 2026-09-27 cast entries above.
- **Done instead:**
  1. **A detached source's readings must be about it** (review finding, medium). `PlayerHandle.preparedSource` names the source behind a handle's readings; `CastSessionCoordinator` records or reports a reading for the detached source only when that is the very instance it holds, and a buffering receiver holds it only then. A handle that tracks no source (`null`) is judged by validity alone, as before. Freezing `lastHeldReading` on a prepare reaching routing was considered and not taken: the identity check freezes it at exactly that moment already, without a second channel from the handle to the coordinator.
  2. **The zero rule narrowed**: see the amendment to the entry above.
  3. **Loads carry the intent** (review finding, medium). `reopenSession`, `onResolveFailed` and the handover load with `playWhenReady && !isSettledPaused` (`meansToPlay`; the handover's read by the coordinator before routing moves), never `snapshot().isPlaying`.
  4. **The label is the tap's rule** (review finding, low, a11y). `tapPlays(playWhenReady, isSettledPaused)` is the toggle's decision on its own, public so `:app`'s `castingBarAction` uses it; the player screen's `showsPlaying` is `isPlaying && !receiverSettledPaused`. Scope: the stale-intent case the review named. A local player whose intent and `isPlaying` disagree without buffering (audio focus lost while `playWhenReady` stays `true`) still labels from `isPlaying`; unchanged from before this wave and not a Cast finding.
  5. **The recovery is announced** (review finding, low, a11y). Both cast status lines stay a polite live region from their first reconnect on (`rememberCastStatusIsLive`, state scoped to the line's own composition); still not live at session start, where the transfer snackbar speaks.
  6. **The autoplay claim is pinned end to end** (review finding, low, governance). `CastPlayerHandle.prepare`'s load moved into the pure `Player.loadOnReceiver`; a test captures the `MediaItem` handed to a mocked player and asserts `castSpec()?.autoplay == playWhenReady` for both values.
- **Tests: one reversed on purpose.** `CastSessionCoordinatorTest` › *a zero reading after a later valid one is not the receiver's position, for the ticker or the bar* (written in the second fix) pinned the over-broad rule the review rejected. It is replaced by *a restart from the television's remote while detached is where the film is, for the ticker and the bar*, which asserts the opposite. No other test was changed. `CastSessionCoordinatorTest`'s `RecordingHost` gained the new `onCastStarted` parameter (a signature change, and it now also records the flag). The session-end zero tests from the second fix all still pass.
- **New tests:** `PlayerViewModelZeroRuleTest` (2), `PlayerViewModelCastIntentTest` (4), `PlayerViewModelCastReattachTest` (+1), `CastSessionCoordinatorTest` (+5 besides the replacement), `CastSpecMapperTest` (+2), `CastNowPlayingTest` (+1), `CastStatusAnnouncementTest` (3), `:app` `CastingBarActionTest` (+2), `CastingBarSemanticsTest` (+2, instrumented, compiled only — its first device run and fix are the 2026-09-27 entry below, *CastingBarSemanticsTest: "not read twice" is asked of the merged tree*: 6/6 on the test tablet).
- **Owed:** a device walk (STATUS.md).

## 2026-09-27 — CastingBarSemanticsTest: "not read twice" is asked of the merged tree
- **Scope:** `app/src/androidTest/.../CastingBarSemanticsTest.kt` › *theRowIsOneSentenceWithItsTapAndTheTextsAreNotReadTwice*. No product code changed.
- **Finding (first device run of the test from a990dd9f):** it failed with `expected:<0> but was:<1>` on `onAllNodesWithText(TITLE, useUnmergedTree = true)`. The unmerged tree printed on the tablet shows that the one match is `Text = [Arrival]` (node #9), a child of the title column (#8, `ClearAndSetSemantics = 'true'`) inside the row (#5, `MergeDescendants`, `ContentDescription = [Arrival, Casting to Living Room TV]`, OnClick "Open player"). The status line (#10) sits in the same place. In the merged tree, the one TalkBack reads, #8 to #10 are gone: the row carries only its sentence and no `Text`, and the play/pause button (#12, "Pause") is the only other stop. Compose's unmerged test tree keeps the children of a clearing node, because they are still laid out and drawn. The product is right; the test's query was wrong.
- **Changed:** for the title and for the status line, the test asserts that the line is still in the unmerged tree (drawn, and so the check below is not vacuous) and that no node of the merged tree has it as text (`substring = true`, so a merged "Arrival, Casting to …" text also counts). **Proved to still fail when the text is readable twice:** with `textSemantics = Modifier` (the clearing removed) the merged-tree assertion fails, `expected:<0> but was:<1>`, on the device. With the code as it is, the whole class passes 6/6 on the device.

## 2026-09-27 — Cast wave second review: the detached source is compared as a load, and a receiver's finish is an end
- **Scope:** `model/PlaybackMediaSource.kt` (new `isSameLoadAs`), `cast/CastSessionCoordinator.kt` (`receiverHoldsDetached`, `attachHost`'s adoption check, new `onReceiverFinished` on `PlayerEvent.Ended`), `cast/RemoteItemPresence.kt` (new `onFinished`, `ended`, `ReceiverFinish`), `cast/CastPlayerHandle.kt` (the receiver's `MediaStatus` read for `IDLE`/`FINISHED`; `reading()`'s dead `STATE_ENDED` arm removed), `docs/features/chromecast.md`. `PlayerViewModel` untouched.
- **Plan said:** M12's reporting rules as amended by the 2026-09-27 cast entries above; the "detached readings must be about the detached source" entry compared the held source with `PlayerHandle.preparedSource` by **identity**, as `attachHost` did.
- **Done instead:**
  1. **Same load, not same instance** (review finding, high). A track chosen in place on the receiver (subtitles off, a side-loaded subtitle) replaces `session.source` with a `withSelectedSubtitle` copy while `preparedSource` keeps the loaded instance; after the screen left, identity refused every detached reading (bar and ticker frozen, a reopen reloading and rewinding the television, the adopted source reported as an orphan, the session's end reporting a stale position). Both comparisons now use `isSameLoadAs`: item + media source + play session (a local file: its URI), selected tracks excluded. A re-negotiation is always a new play session, so it is still a different load. Chosen over keeping `preparedSource` in step with every in-place replacement: that would put a write into `PlayerViewModel`'s audio and subtitle paths and a new `PlayerHandle` method, for a fact (which load the receiver holds) that does not change there.
  2. **A finish is an end** (review finding, medium). media3-cast 1.9.0 never produces `STATE_ENDED`, so a film played out went down the item-lost path. `CastPlayerHandle` reads `RemoteMediaClient.getMediaStatus()` for `PLAYER_STATE_IDLE` + `IDLE_REASON_FINISHED`; `RemoteItemPresence.onFinished` accepts it only for an item armed since the last load, and only when the status names the loaded item or names nothing while it was still held. It then emits `PlayerEvent.Ended` once (after `RemoteItemMissingCleared` if a drop had just been noticed) and the handle's readings are the ended one, at the duration, until the next load. Attached: the screen's existing `onEnded` (ended stop, up next). Detached: the coordinator's new `onReceiverFinished` sends the one stop at the ended reading and clears the source.
- **Tests:** none changed in expectation, none weakened. New: `PlaybackMediaSourceLoadTest` (4), `PlayerViewModelCastInPlaceTrackTest` (4), `PlayerViewModelCastFinishTest` (3), `RemoteItemPresenceTest` (+7), `CastSessionCoordinatorLoadTest` (6, split from `CastSessionCoordinatorTest` for detekt's `LargeClass`). With the fixes disabled (identity restored, `Ended` ignored by the coordinator, `onFinished` answering `null`), 13 of them fail; the rest pin guards (the attached screen's `onEnded` already handled a fake `Ended`; the attached case's defect lived in the handle, which the presence tests pin).
- **Owed:** a device walk: let a short item play out on a Default Media Receiver with and without the screen open, and confirm which naming rule its finished status meets (`mediaInfo` kept or dropped).

## 2026-09-27 — Cast review 2: the label is the tap's whole rule, a receiver letting go is not ours to toggle, and the bar's exit is announced
- **Scope:** `ui/PlayerUiState.kt` (`playWhenReady`, `receiverLetGo`, `showsPlaying`), `ui/PlayerViewModel.kt` (`publishTransport`, `ActiveSession.receiverLetGo` / `receiverHasLetGo`, `togglePlayPause`, `seekTo`, `resendLostCastItem`, the `Buffering` / `RemoteItemMissing` / `RemoteItemMissingCleared` events), `cast/CastSessionCoordinator.kt` (`isLosingItem`, `toggleDetachedPlayback`), `cast/CastNowPlaying.kt` (`CastingItem.receiverLetGo`), `:app` `AppChrome.kt` (`CastingBarAction.OPEN_PLAYER`, `castingStopped`), `MiniPlayer.kt` (`CastingBar`), `AppScaffold.kt` (`CastingStoppedEffect`).
- **Plan said:** M12's transport rule as amended by the entry "Cast wave review" above. Its item 4 left a local player whose intent and `isPlaying` disagree (audio focus lost) labelled from `isPlaying`.
- **Done instead:**
  1. **Amends item 4 of the entry above.** `showsPlaying` is now `!tapPlays(playWhenReady, receiverSettledPaused)`, the tap's exact rule, with `playWhenReady` published into the UI state (`publishTransport`: on every player event, tick, tap and open). The second review showed two windows where label and tap disagreed: the 10 s item-lost grace and a transient audio-focus loss. In both the screen showed Play while the tap paused. Buffering still draws Pause, because it is only ever set with `playWhenReady` true.
  2. **During the item-lost grace the player screen treats the receiver as already gone.** `RemoteItemMissing` marks the session (`receiverLetGo`). The label says Play. The tap resends the film, as it does after the grace, and first closes the old session at its vouched reading (`endingAt`). A skip moves only the resume point, and the receiver's buffering is not shown. `RemoteItemMissingCleared` or any new load clears the mark. Before, the tap and the skips acted on whatever the receiver held, which could be another sender's media.
  3. **The casting bar: Play that opens the player** (the task offered this or a disabled button). The coordinator refuses `toggleDetachedPlayback` while `isLosingItem` (its `itemLostJob` is running), which is the same rule `heldSourceFor` applies. `CastingItem.receiverLetGo` carries the flag, with `isBuffering` forced `false`. `castingBarAction` then returns `OPEN_PLAYER`, which is drawn and spoken as "Play" with the click labelled "Open player", and the tap opens the player. During the grace `heldSourceFor` does not adopt, so the player opens the film again from the bar's position, playing, and `attachHost` closes the orphan. **Reason:** a disabled button is a dead end, while this keeps "Play" true: the film plays again, just as the player's own Play does in the same window. It is also the screen that reports the stop.
  4. **The bar's exit is announced.** `castingStopped(previous, current, onPlayer)` is non-null when the bar's item goes from something to `null` while the player route is not on top, which happens when the receiver drops the film or the session ends. `CastingStoppedEffect` then shows the existing "Playback stopped on <device>" (`player_message_cast_stopped`, already in every locale, "your TV" when the receiver is unnamed) in the chrome's snackbar, which M3 makes a polite live region. The one silent exit is opening the player, because that screen becomes the remote control. No new string.
- **Tests:** none changed or weakened. New: `PlayerTransportTest` (+2: audio-focus loss, and label against tap across every reachable playWhenReady/settled/buffering state), `PlayerViewModelCastGraceTest` (4, new: grace label and resend, the old session closed once, a skip inside the grace, a film that comes back), `CastSessionCoordinatorTest` (+2), `CastNowPlayingTest` (+2), `:app` `CastingBarActionTest` (+2), `CastingStoppedTest` (4), `CastingBarSemanticsTest` (+1, instrumented, compiled only).
- **Owed:** a device walk: Stop pressed on the television with the bar showing, and with the player open.

## 2026-09-27 — Cast review 2: the item-lost stop is handed off, not launched
- **Scope:** `ui/PlayerViewModel.kt` (`onCastItemLost`); `PlayerViewModelCastTest`, `PlayerViewModelCastEndTest`.
- **Plan said:** M12's rule that every source's stop is reported exactly once. `onCastItemLost` met it with `viewModelScope.launch { endCurrentSource(lastHeld) }`, which marks the stop reported before the suspending report runs, so leaving the screen right after the "Playback stopped" message cancelled the report and nothing resent it.
- **Done instead:** the stop is handed to `reporter.reportStopDetached` synchronously, as `releaseSession` and the coordinator's orphan path already do.
- **Tests, expectation changed:** two existing tests ("the dropped session is closed once, where the television left it"; "a receiver that drops the item holding a stale zero is closed at the last valid reading") now expect `reportStopDetached` instead of `reportStop`. Same strength: exactly once, at the same reading, never at zero; they also assert the cancellable `reportStop` is not used. New: the item lost, then the screen released at once, still reports once.
- **Also pinned:** `vetted`'s other-player term by a non-zero stale local reading (`PlayerViewModelCastEndTest`); it fails with the term removed.

## 2026-09-27 — A cast transcode starts early in its segment
- **Scope:** new `cast/HlsSegmentSnap.kt`; `cast/CastMediaSpec.kt` (`hlsSegmentMs`), `cast/CastSpecMapper.kt` (`hlsSegmentMsOf`), `cast/CastMediaItemConverter.kt` (`loadOnReceiver` snaps the load's position and the queue item's start time), `model/PlaybackMediaSource.kt` (`RemotePlaybackMediaSource.videoFrameRate`), `resolve/PlaybackInfoResolver.kt` (fills it). Tests: new `HlsSegmentSnapTest`, `CastSpecMapperTest` (+5), new `PlaybackInfoResolverFrameRateTest` (2; its own file because `PlaybackInfoResolverTest` is at detekt's `LargeClass` limit); `PlayerFixtures` gains `videoStream` and a `videoFrameRate` parameter.
- **Plan said:** M12 loads the receiver at the resume/transfer position as negotiated (`startPositionTicks`), wherever it falls.
- **Done instead:** for a transcoded HLS cast load only, the start is moved to at most 1 s into its HLS segment (`start = pos − offset + min(offset, 1 s)`, at most ~2 s earlier, never later, never 0 unless asked). Direct play and direct stream are untouched.
- **Reason:** device-measured stall. A 24 fps film (3.000 s segments) loaded 2.881 s and 2.590 s into a segment sat in `BUFFERING` forever; starts 0.648–1.88 s in played (the 1.59 s and 1.88 s ones were −10 s seeks that recovered the stalls). The server's restarted segments are correct; the first job (for `0.ts`, no `-ss`) was probed at +83 ms against them, the likely reason a late target lands past the first restarted segment's audio.
- **Where the segment length comes from, and why:** the source video stream's frame rate from the `PlaybackInfo` the load was negotiated with (`RealFrameRate`, else `ReferenceFrameRate`, else `AverageFrameRate`), as `ceil(3 × fps) / fps`. Verified against the server's own ffmpeg command lines: a 24 fps film restarts at `-ss N × 3.000` with `-g 72`; a 23.976 fps film at `-ss 00:03:09.189` and `00:22:07.326` — exactly 63 and 442 × 3.003 — with `-g 72`; the 24 fps film's `main.m3u8` lists `EXTINF:3.000000` segments with `actualSegmentLengthTicks=30000000`. The alternatives: the `TranscodingUrl` (`master.m3u8`) carries no segment length (only the variant playlist's segment URLs do), so reading it would mean fetching `main.m3u8` before every load — a network round-trip on the load path, which the frame rate already in hand makes unnecessary. A `SegmentLength` the URL does carry replaces the nominal 3 s. The grid is only trusted when the URL carries the server's `allowVideoStreamCopy=false` (a stream copy is laid out on keyframes) and no `Framerate` / `MaxFramerate` (the output rate could differ); otherwise, and whenever the frame rate is unknown, nothing is snapped.
- **Seeks:** not snapped. No seek was measured stalling, and the brief allowed the snap there only on evidence. Recorded as a follow-up (chromecast.md › *A start late in a segment*).
- **Positions:** the tracker opens at the requested start and then follows the receiver's readings, which are at the snapped start; nothing compares a reading with the requested start, and a snapped start is never 0 for a nonzero request, so the zero rule is not triggered (pinned in `HlsSegmentSnapTest`).
- **Tests:** none weakened or changed in expectation. With the snap removed from `loadOnReceiver` (mapper and pure function kept), `CastSpecMapperTest` › *a transcode load late in a segment carries the snapped start* fails (the load went out at 3 056 881 ms instead of 3 055 000 ms).
- **Owed:** a device walk: resume a transcoded film at a position late in a segment (24 fps and 23.976 fps) and confirm it plays.

## 2026-09-27 — Segment snap: a frame-rate cap at or above the source's keeps the grid
- **Scope:** `cast/CastSpecMapper.kt` (`hlsSegmentMsOf`); `CastSpecMapperTest`.
- **Plan said:** the entry "A cast transcode starts early in its segment" skipped the snap for any URL naming `Framerate` or `MaxFramerate`.
- **Done instead:** only an explicit `Framerate`, an unreadable cap, or a `MaxFramerate` below the source's own rate turns the snap off. The cast profile puts a `MaxFramerate` on every transcode URL (the measured stall's was `MaxFramerate=24` on a 24 fps film), so the first rule disabled the snap for every real load; the device walk showed the load still going out at 3056.881 s and stalling.
- **Tests:** none changed. New: a cap at or above the source's rate keeps the 3.000 s / 3.003 s grid; an unreadable cap and an explicit rate still give none. The existing "23.976 cap on a 24 fps source gives none" case still holds (tolerance is float rounding only).

## 2026-11-02 — A jellyfin-web Branding theme and splash ship beside the client
- **Scope:** new `extras/jellyfin-web-theme/` — `jellyboost.css` (Dashboard → Branding → Custom CSS for jellyfin-web 10.11), `jellyboost-splash.svg` + `jellyboost-splash.png` (1920×1080 Branding splash), `render-splash.py` (rebuilds the PNG). No app module, build file or test touched.
- **Plan said:** "We are building **Jellyboost**: a brand-new, 100% native Android app (zero WebView) with a UI similar to jellyfin-web".
- **Done instead:** a server-side companion that runs the other direction — it restyles jellyfin-web toward Jellyboost's design system (tokens from `core/ui/theme` and `design/_shared/`: both schemes, glass chrome, pill tabs, 12dp cards, the brand mark) so the web client a household also uses looks like the app. It lives under `extras/`, outside every Gradle module, and nothing in the client depends on it.
- **Reason:** user request. Kept out of the app so the plan's scope (a native client) is unchanged; the files are static assets with no gate to wire. The splash's background is computed and dithered in `render-splash.py` rather than rasterised from the SVG, because an 8-bit render of the faint glow banded visibly; its stops are a copy of the SVG's and must be kept in step by hand (noted in the script).
- **Limits, measured against the live server:** jellyfin-web does not load Branding CSS on the admin dashboard, so the dashboard keeps its stock look; detail-page logo placement uses CSS anchor positioning where supported, with fixed spacing as the fallback (a movie with both logo art and an original-title line is unverified in browsers without anchor positioning).

## 2026-11-03 — The jellyfin-web theme moves out of this repo
- **Scope:** removes `extras/jellyfin-web-theme/` (added 2026-11-02); its four files now live in the separate `jellyboost-server` folder beside this checkout.
- **Plan said:** "We are building **Jellyboost**: a brand-new, 100% native Android app (zero WebView) with a UI similar to jellyfin-web".
- **Done instead:** the server-side theme is kept outside the client repo entirely rather than under `extras/`.
- **Reason:** user request. It brings the repo back to the plan's scope; the 2026-11-02 entry stays as the record of the theme's design and limits.

## 2026-12-11 — M15 Jellyboost parity milestone approved (beyond plan v1 scope); stock compatibility becomes a gate
- **Scope:** new milestone M15 in `docs/PLAN.md`, detailed plan `docs/notes/jellyboost-m15-plan.md`; new governance rule 7 in `CLAUDE.md`; new `scripts/check_stock_compat.py` wired into `/verify`, `.claude/hooks/pre-commit-gate.sh` and `.github/workflows/ci.yml`. No app module touched yet.
- **Plan said:** "We are building **Jellyboost**: a brand-new, 100% native Android app (zero WebView) with a UI similar to jellyfin-web" — against a stock Jellyfin server, with no notion of server-specific features.
- **Done instead:** the app gains viewer-side parity with the owner's Jellyfin server fork and web fork: Discover with requests, Leaving soon / Keep it / Keep forever, the Better version panel, Out of sync, per-user languages, missing seasons and episodes with Request, plain-language track pickers, seamless intro, trailer previews on touch. Fork-only routes are reached through one seam package behind a capability probe. Compatibility with an unmodified Jellyfin server is enforced mechanically: `check_stock_compat.py` fails on a fork-only route outside the seam, a `feature/*` or `player` import of the seam, or a route area with no `*StockServerTest.kt`.
- **Reason:** user request (2026-12-11), with three user decisions: the app must stay compatible with stock Jellyfin and that compatibility must be a gate, not a convention; M11–M14 close and tag before any M15 feature code lands; Request / Find it controls mirror the server's own permission answer. The gate lands ahead of the features so the first fork-only call already has to pass it.
- **Staying out of scope:** every admin surface (download queue, archive, pruning and Discover settings, services), the login redesign, Discover's websocket push (30 s polling instead), inline YouTube previews.
- **Device walks:** run by the agent over adb on the test tablet, on both a Jellyboost server and a stock Jellyfin 10.11 server (user directive, same day).

## 2026-12-11 — A lost SyncPlay membership is also re-asked when connectivity returns on screen
- **Scope:** `player/.../syncplay/SyncPlayController.kt`, `player/.../syncplay/SyncPlayRejoinPolicy.kt`, `player/.../syncplay/presence/SyncPlayPresenceCoordinator.kt`, `SyncPlayRejoinPolicyTest`, `SyncPlayPresenceCoordinatorTest`, `docs/features/syncplay.md`.
- **Plan said:** decision 10 as amended by "2026-07-31 — an involuntarily lost membership is remembered past `Idle`, and retried on foreground": the remembered loss is re-asked "exactly once per foreground", on `ProcessLifecycleOwner` `ON_START` only; the offline section of `docs/features/syncplay.md` says "no rejoin on reconnect".
- **Done instead:** an offline→online edge of `ConnectionStateProvider` while the app is in the foreground (`ON_START` seen, no `ON_STOP` since) and the controller is `Idle` runs the same silent re-check (`SyncPlayRejoinPolicy.resumeLostMembership()`): once per edge, inside the same 10-minute window, with the same exclusions (deliberate leave, sign-out, access denied and group gone never rejoin; the player is not started). An edge while backgrounded still does nothing — that case stays with `ON_START`. Both triggers share one single-flight `rejoinJob`, and the stand-up re-verifies inside the membership lock that the memory it was launched for is still the remembered one, by identity, so a sign-out or leave landing between a trigger and the stand-up cannot be undone by it.
- **Reason:** M11 device walk (2026-12-11): a ~14 s Wi-Fi drop with the app on screen exhausted the in-group rejoin attempts while still offline, the loss was remembered, and when Wi-Fi came back nothing asked for it — the viewer had to leave and re-enter the app. Connectivity returning on screen is the same "the user is here and the server may be reachable again" moment `ON_START` stands for; it is bounded per edge, so there is still no retry loop. A failed edge re-check keeps the memory (transient: the next edge or `ON_START` may try again); a dissolved group clears it (permanent).

## 2026-12-11 — In a group, *every* video play is the group's, decided in one place
- **Scope:** new `feature/detail/.../VideoPlayLauncher.kt` (+ `VideoPlayLauncherTest`; it lives in `:feature:detail`, which `:app` already depends on, because a new public top-level declaration in `:data` would need a `check_patterns` baseline bump), new `app/.../VideoLaunchViewModel.kt` (+ `VideoLaunchViewModelTest`), `app/.../JellyfinNavHost.kt` (home hero and Downloads video rows), `app/.../AppScaffold.kt` (group-play snackbar), `feature/detail/.../ItemDetailViewModel.kt` (builds a launcher from the repository and session it already holds and delegates to it; its series-tail expansion moved into the launcher, so `ItemDetailGroupActionsTest` — unchanged — now exercises the shared code), `core/common/.../Routes.kt` (KDoc), `docs/features/syncplay.md`.
- **Plan said:** M11 — "in-group transport never acts locally"; DECISIONS 2026-07-31 made the ordinary Play button play for the group, scoped to the detail page (`ItemDetailViewModel.onPlay`).
- **Done instead:** the rule now covers every entry point. `VideoPlayLauncher` is the single decision (no group ⇒ open the player, no network call; group ⇒ `SetNewQueue` with the series tail, no navigation; an unplayable kind still opens locally). The detail page calls it directly; the home hero's *Resume* and the Downloads tab's video rows go through `VideoLaunchViewModel`, which navigates only for a solo answer and shows the detail page's "Asked the group to play this." for a group one.
- **Reason:** M11 device walk (2026-12-11): a Downloads row navigated straight to the player while in a group. The player opened in-group (transport routed to the group) for an item the group never queued, so the other member stayed home and Play only sent an `Unpause` nobody answered. The home hero had the same direct navigation. One decision point, named in `Routes.Player`'s KDoc, keeps the next entry point from repeating it. Outside a group nothing changes: same route, no network call, offline launches untouched.

## 2026-12-11 — M14 track 1: the server-scoping backend lands as schema v14, with seven choices the brief left open or said otherwise
- **Scope:** `core/database` (schema v14, every DAO, `ServerScopeDao`), `core/network` (`SessionIdentity`, `SessionGate`, `LegacyRowClaimer`, sign-out hygiene), `:data` (browse cache, offline reads, user-data sync), `:data:downloads` (enqueue, queue, refresher, deleter, repository), `gradle/libs.versions.toml`.
- **Plan said:** "The server-scoping backend workstream in `docs/notes/m14-multiserver-design-brief.md` ("After the canvas is saved") is a prerequisite that lands before any switching UI ships." The brief's list: "Multi-slot `SecureCredentialStore` + additive DAO list queries"; "`serverId` column on `downloads`, `items`, `user_data`, `library_views` (Room auto-migrations …). Resolution by `(serverId, itemId)` wherever a bare GUID primary key could collide across servers"; "Download queue gating: rows whose `serverId` ≠ current session are held, not run"; "The switch path runs sign-out hygiene minus credential deletion".
- **Done instead:** the workstream lands as written, except where listed here.
  1. **`library_views` is keyed by user as well as server** — `(id, serverId, userId)`. The brief asks for a server id only. Which libraries exist is a per-account answer, and a row per account lets an account switched to offline still see its own list without a sign-out wipe.
  2. **Rows written before v14 are attributed when a session is established, not by the migration.** The migration is still a Room auto-migration (it rebuilds four tables to widen their keys) and gives every old row a placeholder owner. `ServerScopeDao.claimLegacyRows` then runs before a restore or sign-in publishes its session: pending user data and downloads go to the server of the `users` row that wrote them, another server's download takes its item and parent rows with it, everything else goes to the session. The signed-in server is held by the credential store, not the database, so a migration step cannot know it. Unclaimed rows match no server and are therefore held, never drained or fetched.
  3. **`user_data` keeps its `(itemId, userId)` key**; `serverId` is a filter column. A user id is a random GUID and already names its server, so the key cannot collide.
  4. **The multi-slot `SecureCredentialStore` and the switch operation itself are not in this wave.** Sign-out hygiene now takes the outgoing identity and clears only that server's browse cache, so a switch can call it; the store and `switchTo` land as the first step of the UI wave, with the surfaces that exercise them. `ServerDao.getServers()` is the one additive list query added (`UserDao.getUsersForServer` already existed).
  5. **Opening or playing a download that belongs to a non-active server waits for the UI wave.** Offline resolution is strictly the active server; there is no "same id on another server" fallback, because progress would then be reported under an identity nothing verified. Until navigation carries a server id, such a row is listed, deletable and held, but not openable. This is a regression only for an install that already holds downloads from two servers.
  6. **Queue gating is per server, as the brief says, not per account.** A second account on the same server continues the first account's queue.
  7. **`org.xerial:sqlite-jdbc` is added as a test-only dependency of `:core:database`.** It runs the generated 13 → 14 migration and the claim statements against a real SQLite on the JVM. The module's other DAO consumers are tested through in-memory fakes, which prove nothing about a statement, and this bump is the first that is not purely additive.
  8. **With nobody signed in, the browse cache writes nothing and offline reads return nothing.** Before, a write-through with no user still cached the item metadata, and offline lists and library views were readable without user data. An item row now needs a server to be filed under, and a read needs one to scope to. `BrowseCacheWriterTest`'s "writes no user data when nobody is signed in" asserted the old half ("the metadata half still runs", `itemDao.upsert` once); it now asserts that neither half writes. No screen reads the cache while signed out — the auth flow is the only graph shown.
  9. **A residual race is accepted, not closed.** A session that goes A → B → A while one request is in flight passes every identity re-check, so server B's answer would be filed as A's. Closing it needs a per-session generation counter on the client; no path can produce the sequence until the switch operation exists, which is where the counter belongs.
- **Reason:** (1), (3) and (6) keep the schema at what the collision analysis needs. (2) is forced by where the session lives. (4) and (5) keep this wave free of UI and of an untestable store rewrite. (7) is the only way a table rebuild that drops and recreates the parent of a cascading foreign key can be exercised without a device.

## 2026-12-11 — The offline artist page keys on every artist credit, not only the first album artist
- **Scope:** `core/database/.../ItemEntity.kt` (DB v15, `artistIds` column), `ItemDao` (`albumsOfArtist`, `getParentRefs`), `data/.../cache/ItemEntityMapper.kt`, `data/.../OfflineJellyfinRepository.kt`, `data/downloads/.../DownloadEnqueuer.kt`, `DownloadedMetadataRefresher.kt`, `DownloadDeleter.kt`, `docs/features/music.md`.
- **Plan said:** `docs/notes/music-m13-plan.md` §8: offline `getArtistAlbums` reads the `albumArtistId` column; the album and its album artist are cached as `ItemSource.DOWNLOAD` parents.
- **Done instead:** `ItemEntity` gains `artistIds` (every credited artist: album artists plus `ArtistItems`, newline-joined, `NOT NULL DEFAULT ''`, an additive `@AutoMigration(14, 15)`). Offline, an artist's albums are the downloaded albums whose album artist is them, whose credits name them, or that hold a downloaded track crediting them; top tracks are the downloaded tracks crediting them as album artist or track artist — the online `artistIds` semantics. A download caches every credited artist as a `DOWNLOAD` parent, and the orphan prune keeps any artist a surviving download still credits.
- **Reason:** M13 device walk (2026-12-11): a fully downloaded album's byline artist opened an offline artist page with no albums and no tracks. The byline links `artistRefs.first()`, which for an album is its `ArtistItems` (the union of its tracks' artists, featured credits included), while Room kept only the *first album artist's* id — the one-id column threw the rest of the credit list away, so any other credited artist matched nothing. Online, a featured artist's page lists albums only by album-artist credit; offline it also lists the downloaded album crediting them, because offline there is no other query to fall back to and an empty page dead-ends the DoD's artist → album → tracks walk. Rows written before v15 carry an empty `artistIds` until next rewritten (re-download or metadata refresh); their album-artist path is unchanged.

## 2026-12-11 — Downloaded artwork is a fallback behind the URL, wired into the shared image loader; failed images retry on reconnect
- **Scope:** `app/.../DownloadedArtworkInterceptor.kt` (+ registration in `JellyboostApplication.newImageLoader`), `data/downloads/.../offline/DownloadedMediaProvider.kt` (`artworkFile`), `DownloadDao.artworkFiles`, `player/.../session/ImageLoaderBitmapLoader.kt` (+ `PlaybackService`), `core/ui/.../JellyfinAsyncImage.kt` + `ReconnectRetry.kt` (`LocalNetworkAvailable`, provided in `AppScaffold`), `docs/features/downloads.md`.
- **Plan said:** the file plan stores `primary.webp` first "(queue artwork)", plus backdrop and series-primary images, so a downloaded item renders offline. It does not say how a screen reaches those files; until now nothing read `IMAGE_*` rows at all, and offline artwork depended on Coil's URL-keyed disk cache.
- **Done instead:** a Coil interceptor on the app's one image loader. A URL loads first; only an `ErrorResult` triggers a lookup of a stored file for the same item image (own file first, then a file fetched from the same address), active server only, file on disk only. The media session gets a Coil-backed `BitmapLoader` so the notification and lock screen share the loader. `JellyfinAsyncImage` retries a failed load on the next network-available edge.
- **Reason:** user-reported (M13 walk): a downloaded track first played offline drew an empty mini-player cover, and stayed empty after Wi-Fi returned until the host recomposed. Fixing it at the loader covers every surface — mini-player, Now Playing, notification, Downloads rows, offline album/artist/detail screens, episode stills and series posters — instead of a per-screen fallback. Fallback rather than first choice because the stored copy is one fixed width (480 px), smaller than what Now Playing asks for online; offline the network attempt fails immediately, so the cost is one failed request.

## 2026-12-11 — A Shuffle with no track named starts on a random track; the app hands Media3 the shuffled play order
- **Scope:** `MusicController.play` (`startIndex: Int?`), `MusicPlaybackController.startQueue`/`restartQueue`, `MusicPlayerPort.setQueue(shuffleOrder)`, `ExoMusicPlayerAdapter`, `MusicScopeModule.provideShuffleRandom`, `MusicPlaybackViewModel.shuffle`; tests `MusicShuffleStartTest`, `MusicPlaybackViewModelTest`.
- **Plan said:** a local queue with shuffle/repeat (Media3 shuffle mode). Nothing on where a shuffled queue starts or on who owns the order.
- **Done instead:** `startIndex = null` means "no particular track"; with `shuffled` the controller draws the start from an injected `Random`. Every shuffled `setQueue` passes an explicit order that begins on the start and covers the queue. `MusicPlaybackViewModelTest`'s `shuffle starts the queue at index zero, shuffled` pinned the defect itself (index 0); it now asserts `startIndex = null` under a new name — the contract changed, the check is as strict as before.
- **Reason:** M13 walk: an album header's Shuffle opened on track 1 four times out of four, failing DoD item 4 (docs/notes/music-m13-dod-walk.md). The start index is always played first, so a fixed `0` meant a fixed opener; Media3 draws its own permutation without regard to the start, so the app now owns the order to make "starts here, then every other track once" explicit and testable.

## 2026-12-11 — Cast and SyncPlay are excluded where every session starts; a group play that was not sent says so
- **Scope:** `app/.../AppActions.kt` (+ `AppActionsCastTest`), `app/.../AppScaffold.kt`, `app/.../CastingBarViewModel.kt`, `app/.../VideoLaunchViewModel.kt`; new `player/.../cast/CastGroupExclusion.kt` (+ `SyncPlayCastExclusionTest`), `player/.../cast/CastSessionCoordinator.kt` (+ new `CastSessionCoordinatorSyncPlayTest`), `CastSessionMonitor.kt`, `CastPlaybackHost.kt`, `CastNowPlaying.kt`, `player/.../ui/PlayerCastBridge.kt`, `PlayerViewModel.kt`, `player/.../di/PlayerModule.kt`; `player/.../syncplay/SyncPlayController.kt` (+ new `SyncPlayControllerCastTest`), `ControllerSyncPlaySession.kt`; `core/common/.../SyncPlaySession.kt`; `feature/detail/.../VideoPlayLauncher.kt`, `ItemDetailViewModel.kt`, `ItemDetailUiState.kt`, `ItemDetailScreen.kt`, one new string in all locales; `docs/features/chromecast.md`, `docs/features/syncplay.md`.
- **Plan said:** M12 decision 6 / DECISIONS 2026-07-31 decision 4 — "Cast ⊕ SyncPlay: mutually exclusive. Button hidden in-group; a session connected via system UI leaves the group with a message." 2026-08-28 item 5 made the cast button "always visible"; it discussed only the no-devices state. The reverse direction — a group joined while casting — was never specified. `SyncPlaySession.playForGroup` was fire-and-forget, and every group play was answered "Asked the group to play this."
- **Done instead:**
  1. **The top-bar cast button is composed out in a group**, as the player's already was. 2026-08-28 item 5 stands for every other state; it does not override decision 4.
  2. **`CastSessionCoordinator` leaves the group** on every session start — no longer `PlayerViewModel`, which only could while a player screen was open with an item loaded. With no screen attached the chrome's snackbar shows the existing "Left the SyncPlay group to cast to …" (`CastNotice`); with one attached the screen is told and shows it. A pending join or rejoin counts as a group; with none, a remembered lost membership is forgotten so the next foreground cannot rejoin it over the live session.
  3. **A group joined while casting ends the cast session** (`endCurrentSession(true)`, what the cast dialog's "Stop casting" does): the later choice wins, and the film comes home through the ordinary cast → local edge.
  4. **A group play reports whether it reached the server.** `playForGroup` returns `Boolean`, awaiting `SetNewQueue` through `SyncPlayController.sendNewQueue`; `VideoPlayLauncher` answers `GROUP_REFUSED` when nothing was sent, which still does not navigate and says "Couldn't ask the group to play this." on the detail page and in the chrome.
- **Reason:** M12 device walk (2026-12-11, test tablet + the Chromecast): in a one-member group the top-bar button connected a session with nothing playing; no `SyncPlay/Leave` went out and the group badge stayed. On a film's page "Resume for <group>" then did nothing at all — no `SetNewQueue`, no player, no message. The coordinator is the one place every session passes through, so the exclusion holds whatever starts the session. Why that tap was entirely silent could not be reproduced from the code: the launcher sends and shows its message whenever a group is active, and the request path drops only when the controller is not `InGroup`. Item 4 closes every silent path that exists; items 1–3 make the in-group-while-casting state unreachable.
- **Tests:** none weakened. `PlayerViewModelCastTest`'s "a receiver that connects during a group leaves the group, and says so" now runs over the real `SyncPlayCastExclusion` in its fixture and still verifies exactly one `leaveGroup`. The fixtures of `VideoPlayLauncherTest`, `ItemDetailViewModelFixture` and `VideoLaunchViewModelTest` answer `playForGroup` with `true` (a relaxed mock's `false` would now read as a refusal); `ControllerSyncPlaySessionTest` verifies `sendNewQueue` where it verified `setNewQueue`, with the same arguments; `CastSessionCoordinatorTest`'s recording host takes the new parameter.

## 2026-12-11 — The Cast notification's actions go through the app's own receiver, and a stop key stops casting
- **Scope:** new `player/.../cast/CastMediaIntentReceiver.kt` (+ `CastMediaIntentReceiverTest`), `player/.../cast/JellyboostCastOptionsProvider.kt`, `player/src/main/AndroidManifest.xml`, `docs/features/chromecast.md`.
- **Plan said:** M12 — "`NotificationOptions` targeting the launch activity …"; the framework's notification, with its default receiver (`MediaIntentReceiver`), takes over while casting.
- **Done instead:** `CastMediaOptions.setMediaIntentReceiverClassName(CastMediaIntentReceiver)`, a subclass of the framework's receiver declared in `:player`'s manifest. It logs every action the notification sends, and ends the session with `endCurrentSession(true)` — what "Stop casting" does — on a media **stop** or **close** key, which the framework otherwise ignores. Everything else is the framework's own handling, unchanged.
- **Reason:** M12 device walk (2026-12-11): on the test tablet's OEM ROM, the Cast notification's ✕ did nothing (twice), with no stop report and no log line, while play/pause from it worked. Read from the pinned framework (22.1.0): the ✕ is the `STOP_CASTING` action, which both of the framework's paths honour — the notification button's broadcast to the receiver and the media session's custom action each call `endCurrentSession(true)`. Its media session, however, has no `onStop`, advertises no `ACTION_STOP`, and answers every media key but play/pause by doing nothing. A ROM that redraws the notification from the session and maps its ✕ to stop, a stop key, or a dismissal therefore reaches nothing. This change makes the paths that do reach the app visible and honours the stop key wherever the framework routes it to the receiver (the session inactive). It cannot honour `stop()` on the framework's *active* session: that needs the app to own the cast media session (`setMediaSessionEnabled(false)` and a session of its own), which changes the notification's look and the volume keys' routing and is deferred until the device shows which call the ROM makes.
- **Tests:** none weakened; new `CastMediaIntentReceiverTest`. The receiver itself is a framework `BroadcastReceiver` and is exercised only on the device (`STATUS.md`, M12, fix C2).

## 2026-12-11 — Three Settings instrumented tests were wrong, not the screens; corrected at M11 close
- **Scope:** `feature/settings/src/androidTest/.../SettingsCategoryPagesA11yTest.kt`, `SettingsTwoPaneA11yTest.kt` (test code only; no production change).
- **Plan said:** the instrumented suite is milestone DoD (`/milestone finish`); a failing test is fixed, never weakened (governance rule 4).
- **Done instead:** the suite ran on the test tablet for the first time (it had always been refused at install) and five tests failed, all for test-side reasons. (1) Four category sweeps called `setContent` once per page inside a loop; the rule accepts one call per test, so each crashed before asserting anything. They now set content once and swap the page through a `MutableState`, asserting after `waitForIdle` — every page is still swept, with the same assertions. (2) The two-pane test looked up the "Skip intro" and "Storage location" group captions as accessible text; `SettingsChoiceGroup` draws a caption with cleared semantics by design (each row repeats the group name in its own description, documented on the composable). The test now finds the group by one of its rows' full description, which is stricter: it proves the row is there *and* names its group.
- **Reason:** the tests had never executed; their failures were construction errors, not findings. Result after the fix: 27/27 in `:feature:settings`, with `:app`, `:core:ui` and `:player` green on the same device.
- **Tests:** none weakened; no assertion removed.

## 2026-12-11 — M14 track 1 backend: switching is its own transition, pre-auth has its own client, every session carries a generation
- **Scope:** `core/datastore` (`CredentialSlots`, `SecureCredentialStore`, `EncryptedSecureCredentialStore`), `core/database` (schema v16: `users.lastUsedAt`; `UserDao`/`ServerDao` list queries), `core/network` (`ApiClientProvider.authClient`, `SdkJellyfinApiFacade`, `SessionRepository.switchTo`/`leaveForSignIn`, `AuthRepository`, `SavedAccountsRepository`, `SessionIdentity.generation`, `SessionStateHolder.credentialsVersion`), `data` (`UserDataRepositoryImpl.pushToServer`), `data/downloads` (`DownloadedMetadataRefresher`, `DownloadNotifier`), `player` (`PlaybackStopSignOutHook`, `HandoverActivePlayback`, `PlaybackHandover.stopOwner`, `MusicPlaybackController.stopAndAwait`).
- **Plan said:** PLAN M14 track 1 and `docs/notes/m14-multiserver-design-brief.md` ("After the canvas is saved"): a multi-slot credential store, additive list queries, a switch path that runs sign-out hygiene minus credential deletion, and `SessionGate` verifying *which* identity the client is on. Nothing on how pre-auth calls coexist with an active session, how A→B→A is told apart from A, or what happens to playback.
- **Done instead:**
  1. **Pre-auth goes through a second, token-less `ApiClient`** (`ApiClientProvider.authClient`). `useServer` re-points only it; the session client and its identity are untouched until a sign-in succeeds. Public users, branding, Quick Connect and password sign-in all use it.
  2. **`SessionIdentity` carries a `generation`**, minted per published session and part of equality. Rows still compare accounts with `isSameAccountAs`; identity checks before a server write (`UserDataRepositoryImpl.pushToServer`) compare the full identity, so a push begun under A is refused once the session is B — or a *new* A.
  3. **Playback stops through a `SignOutHook`**, so it runs on plain sign-out as well as on a switch and on a sign-in that replaces an active account. A sign-out now ends the music queue (it previously could keep playing under a dead session until the next server call failed).
  4. **A held token is checked before a switch** with `/Users/Me` on a throwaway client: a 401/403 or a different user id forgets the token and answers `NeedsSignIn`; offline, timeouts and 5xx proceed (transient). The throwaway client costs one OkHttp instance per switch.
  5. **Forgetting a server keeps its `servers` row while any of its downloads remain**, so the Downloads tab can still name them and "Waiting for <server>" has a name to show.
- **Reason:** (1) an "Add another server" or "Sign in as someone else" while signed in otherwise re-pointed the only client and broke the live session before anyone had typed a password. (2) The brief's identity check cannot tell A from A-after-B by (server, user) alone, and an in-flight write begun under the first A must not land as the second. (3) The brief's confirm-and-stop design needs the stop report to go out under the outgoing token; a hook is the one place every way of leaving runs, and stopping on sign-out is the same reasoning. (4) Switching onto a revoked token would publish a session whose first call signs the user out — the re-auth state belongs before the switch. (5) Rule: downloads are the device's, not the account's.
- **Tests:** none weakened. `AuthRepositoryTest`'s persisted-user expectation gains `lastUsedAt` (the row now records it); test constructors take the new `clock`/`sessionRepository` parameters.

## 2026-12-11 — Another server's download plays from disk and reports nothing
- **Scope:** `Routes.Player.serverId`, `JellyfinItem.ownerServerId`, `PlaybackResolveRequest.ownerServerId`, `PlaybackSourceResolver`, `LocalPlaybackResolver`, `LocalPlaybackMediaSource.foreign`/`title`/`ownerServerId`, `PlaybackReporter` (`isForeignDownload`), `PlayerViewModel`/`PlayerSessionStore`, `MusicStreamResolver`, `MusicQueueEntry`/`MusicReportTarget.foreign`, `DownloadedMediaProvider.get(itemId, ownerServerId)`, `JellyfinNavHost`, `MusicPlaybackViewModel.playDownloadedAudio`.
- **Plan said:** brief item 6 — "Tapping a foreign-server download opens the offline/downloaded detail rendering (local data), never a live query of the current server; server-dependent actions are absent there, exactly as when offline."
- **Done instead:** the Downloads tab has no detail page (its rows play directly, M10 precedent), so a foreign row plays directly too: the player route carries the owning server, the resolver answers from disk or fails `NotFound` (never streams, never negotiates, never casts), and the player titles it from its cached metadata without asking the signed-in server for segments, up-next or the item. **No position, played state or report is written for a foreign play** — not to the signed-in server, which does not hold the item, and not into `user_data`, which is keyed to the signed-in account. A foreign music track plays as a one-track queue (its album cannot be fetched from the signed-in server).
- **Reason:** writing the position locally would file it under the wrong account, and there is no identity to sync it to; the honest choice is to keep the watch state on the server it belongs to and pick up from it when that account is active again. A foreign detail page would need a second offline-detail surface that no canvas specifies.
- **Tests:** none weakened; new cases in `PlaybackSourceResolverTest`.

## 2026-12-11 — Downloads-tab provenance (surface 6) built without a canvas
- **Scope:** `data/downloads/.../DownloadProvenance.kt` (`DownloadServers`, `DownloadProvenanceRepository`), `DownloadItem.foreign`/`serverName`, `DownloadsViewModel`, `DownloadsUiState` (`isResumeTarget`/`isPauseTarget`), `DownloadRows.kt`, three strings in every `:feature:downloads` locale.
- **Plan said:** every strong UI change goes through Claude Design first (CLAUDE.md workflow); the brief's surface 6 is a written spec with no canvas.
- **Done instead:** built from the brief's written spec in the existing Downloads row language (`design/screens/downloads.html`), with no new component: the provenance is one more `·`-separated segment ("From <server>") on the Downloaded row's subtitle, shown only when downloads from more than one server exist; a queued or running foreign row's status line reads "Waiting for <server>" (the queue holds it until its account is active again, then it resumes on its own); paused and failed foreign rows keep their own status. Every row action still applies to a foreign row — pause, resume and reorder set the state the queue honours once that server is back — and Delete works everywhere.
- **Reason:** the change is a provenance text segment and a "Waiting for <server>" status line on an existing row — no control is added or removed — which the workflow's "minor tweaks are exempt" clause covers better than a canvas round-trip; the brief already fixes every row state. (Corrected 2026-12-12: this line first cited "a removed button", which was never removed.)
- **Tests:** none weakened; new cases in `DownloadsViewModelTest`, `DownloadSpeedTrackerTest`, `DownloadProgressRatchetTest`, `NotificationProgressTest`.

## 2026-12-12 — Multi-server surfaces 1–5: where the build departs from the canvases
- **Scope:** `:feature:auth` (`SavedServers.kt`, `SavedServersViewModel`, `SavedAccountsScreen`/`ViewModel`, `SignInAsViewModel`, `PendingServerStore.prefilledUserName`), `:feature:settings` (`AccountSwitcherSheet`, `AccountSwitcherViewModel`, `AccountRoutes.kt`, `AccountInfo`), `:core:ui` `AccountChip`, `:app` `AccountSwitchNoticeViewModel`, `SessionRepository.switched`, the new strings in every locale of those four modules.
- **Plan said:** M14 track 1 — build surfaces 1–5 from the saved canvases (`design/screens/server-setup-saved*`, `server-accounts*`, `account-switcher-sheet`, `settings-account`, `switch-edge-cases`; `design/components/account-chip`, `saved-server-card`); strings translated per the i18n flow.
- **Done instead:**
  1. The post-switch notice (`switch-edge-cases` frame 2) is the app's existing text snackbar, "Now watching as <user> · <server>", without the canvas's mini avatar: `JellyboostSnackbarHost` draws text only, and widening it for one message is a separate change.
  2. The Settings identity row shows the initial avatar only, never the server picture: the session state carries no image tag, and the row is read-only.
  3. New strings are translated for fr/de/es/it; every other locale carries the English text until the translation pass, so `validate_i18n` stays at parity and nothing falls back silently.
  4. The saved-server card's second line is "<address> · N accounts" while live or current, "<address> · Last used <day>" otherwise — one line where the canvas card shows two in some frames, so the card keeps a 60dp row at fontScale 1 and wraps rather than truncates at 2.0.
  5. Forgetting a saved server with "Also delete downloads" deletes that server's download rows first, then the server; a failed row delete is logged and the forget goes on (the rows stay as foreign downloads, still deletable from the Downloads tab), a failed forget keeps the card and shows an error banner.
- **Reason:** (1)/(2) are data the surfaces do not have without widening a shared component or the session model; (3) matches the parity the gate enforces; (4) is the fontScale-2.0 requirement; (5) classifies the two failures by what is recoverable.
- **Tests:** none weakened; new `SavedAccountsViewModelTest`, `SavedServersViewModelTest`, `SignInAsViewModelTest`, `AccountSwitcherViewModelTest`, `AccountSwitchNoticeViewModelTest`, `SavedServerTest`, cases in `SessionRepositoryTest`, `LoginViewModelTest`, `SettingsViewModelTest`; ATF `SavedAccountsA11yTest` (`:feature:auth`) and `AccountSwitcherA11yTest` (`:feature:settings`), each at fontScale 2.0 and compact plus wide; the Account page rows ride the existing `SettingsCategoryPagesA11yTest` sweep.

## 2026-12-12 — M14 track 1 review fixes: every way of leaving an account asks first and ends what it played
- **Scope:** `SessionRepository` (`runSignOutHooks`, `commitSwitch`, `leaveForSignIn`, `runSignOut`, `restoreSession`), `PlaybackStopSignOutHook`/`HandoverActivePlayback`, `CastSessionCoordinator.endDetachedForSessionLeave`, `MusicPlaybackController.endSession`, `PlaybackSessionController` (the VIDEO relinquish, `SessionOpenResult.NotCastable`), `PlaybackReporter` + `ReportSessionGuard`, `SavedAccountsViewModel`, `LoginViewModel`, `:core:ui` `StopAndSwitchDialog`, `AccountChip`, `AccountSwitcherViewModel`/`AccountRoutes`, `SavedServers.kt`, `JellyfinNavHost.navigateClearingBackStack`, `ApiClientProvider` (a client-factory seam for tests).
- **Plan said:** the design brief's confirm-and-stop dialog for "switching while video/music is playing"; DECISIONS 2026-12-11 (track 1 backend) item 3 — a switch runs the outgoing session's `SignOutHook`s under a 5 s budget; DECISIONS 2026-12-11 ("Another server's download…") — a foreign play "never casts".
- **Done instead:**
  1. Each `SignOutHook` now runs concurrently under its own 5 s budget instead of all of them sharing one, and the server goodbye (session end) has a separate budget after the hooks; the local half of each stop (player release, queue clear, handover release, state `Idle`) runs non-cancellable in a `finally`, so a hung report can never leave the outgoing account's player running. `PlaybackReporter` additionally records the session a report stream opened under and refuses every later report and local write once the current session differs.
  2. The cast left playing with no screen (`detached`) is ended by the playback-stop hook — before the client is re-pointed, so its stop report goes out under the outgoing account — and counts as playing for the confirm.
  3. The client's identity is invalidated (`clearSession`) before the outgoing account's local data is purged, on switch, sign-in-over and sign-out alike.
  4. `restoreSession` takes the transitions mutex and publishes only if no transition landed since it was asked.
  5. The saved-accounts screen and the sign-in screen (password and Quick Connect) ask the same "Playback will stop" question as the switcher, through one shared `StopAndSwitchDialog` moved to `:core:ui` (its four strings moved with it, renamed `stop_and_switch_*`). A Quick Connect sign-in names the *server* in the title, since the approving user is unknown until approval; a sign-in as the account already active does not ask.
  6. A switch drops every top-level tab's saved back stack, not just the visible one.
  7. Another server's download asked for while casting is refused up front with its own message ("Disconnect from the TV to play it on this device") rather than failing as a cast error; playing it locally around a live cast session was not attempted.
  8. The current account's chip in the switcher closes the sheet (labelled "Close"); a dismissed sheet forgets its refusal, failure and pending stop.
- **Reason:** (1)–(4) are the audit's leave-path findings: a shared budget let one slow hook cancel another's local teardown, and an un-invalidated identity let in-flight work write the outgoing account's cache back after the purge. (5) is the "fix the sibling too" rule — three entry points to the same switch. (7) routing a local file around a connected cast session would need a second player path the routing handle does not have; refusing honestly is the stock-safe minimum.
- **Tests:** none weakened. `tapping the current account does nothing` became `…switches nothing and closes the sheet` (same no-switch assertion, plus the close). New: `SessionRepositoryTest` (per-hook budget, invalidate-before-purge ×2, different user id refused), `SessionRepositorySwitchTest` (split out for size; restore-vs-switch), `CastSessionLeaveTest`, `PlaybackStopSignOutHookTest`, `MusicPlaybackControllerTest`, `PlaybackSessionControllerTest` (×2), `PlaybackReporterTest`/`PlaybackReporterMusicTest` (foreign + guard), `SavedAccountsViewModelTest`, `LoginViewModelTest`, `AccountSwitcherViewModelTest`, `SavedServersViewModelTest`, `UserDataRepositoryImplTest` (A → B → A), `ApiClientProviderTest` (pre-auth client), `AccountChipSpeechTest`; instrumented `SwitchClearsSavedTabsTest`, and sharper `SavedAccountsA11yTest`/`AccountSwitcherA11yTest` cases (the switching chip's own live region, the dialog window, the card's actions).

## 2026-12-12 — M14's remaining tracks postponed until after M15; M15 code lands before `m14` is tagged
- **Scope:** `docs/PLAN.md` M14 and M15 bullets, `STATUS.md`, `docs/notes/jellyboost-m15-plan.md` (Phase 0 step 4). M14 tracks 2 (Collections/BoxSets), 3 (chapter UI), 5 (player gestures) and track 6's three owed checks.
- **Plan said:** M15 — "**no M15 feature code lands until `m11`–`m14` are tagged** (the stock-compatibility gate and this entry are the only exceptions)."
- **Done instead:** `m11`–`m13` are tagged and M14 track 1 (multi-server and account switching) is merged and walked, but M14 tracks 2, 3, 5 and track 6's checks are deferred to after M15. M15 waves 0–6 proceed now; `m14` is tagged once the deferred tracks land after `m15`'s waves. M14 keeps its scope and DoD unchanged; only the order moves.
- **Reason:** owner direction (2026-12-12): catching up with the Jellyboost server and web forks has priority over the remaining M14 breadth items. The gate's purpose — the server+user scoping M15's per-user caches build on — is met by track 1, which is done; the deferred tracks share no code path with M15's seam.
- **Tests:** none affected.

## 2026-12-12 — M15 wave 0: the seam and the capability gate ship internal, dormant and self-contained, with six choices the plan left open
- **Scope:** `core/network` (new packages `jellyboost/` — the seam — and `capabilities/`; `ApiCalls.toAppError`; the kotlinx.serialization plugin), `core/common` (`AppError.Server`/`NotFound`/`Unauthorized` gain an optional `reason`). Feature doc `docs/features/jellyboost-seam.md`.
- **Plan said:** `docs/notes/jellyboost-m15-plan.md` wave 0 (`:core:network`, `:data`): raw calls on a shared OkHttp client with `JellyfinAuthInterceptor` (the player's), `ServerCapabilities` as a `StateFlow` on the session that features observe, 404 = stock / network and 5xx = unknown, the last known value persisted per server + user, a `StockServerFake` and a `JellyboostServerFake`.
- **Done instead:**
  1. **Everything is `internal` to `:core:network`**, the gate included; nothing lands in `:data`. No consumer exists yet, and `check_patterns.py`'s `public-toplevel-layered` ratchet makes every new public top-level declaration in `core/*` a baseline bump. The first consumer outside the module (wave 2's languages repository) makes `ServerCapabilitiesRepository` and the seam calls it needs public, with that bump explained in its commit.
  2. **The seam has its own auth interceptor** (`JellyboostAuthInterceptor`), a sibling of the player's rather than a reuse: it attaches the token only to a request tagged with the `SessionIdentity` it was made for, while that identity is still the one the client carries, and strips `Authorization` from every other request. Same same-origin rule (`isSameOrigin`), same network-interceptor placement. A request built for an address the client has since left (LAN ↔ remote, same identity) is refused before sending as a transient `AddressChangedException`, never sent without auth: that 401 would read as inconclusive and hide every surface for the session.
  3. **The probe is lazy.** `capabilities` is `stateIn(WhileSubscribed(5 s, replayExpiration = 0))`: no probe runs until something observes it, and the value drops to `NoSession` once nothing has for 5 s. With no consumer in wave 0 the app sends no fork request at all; a stock server sees nothing new.
  4. **Classification goes beyond 404 / network / 5xx:** 408 and 429 are transient like 5xx (backoff 2 s doubling to 5 min, while observed); 401/403, any other 4xx and a 200 whose body is not the fork's (HTML, or any JSON object lacking `understoodLanguages` and `libraryLanguages`, which the fork always sends and the probe DTO therefore requires) are *inconclusive* — the last known value stays, unconfirmed, not stored, not retried for that session. A confirmed or inconclusive verdict holds for its session (generation), later subscribers included, and is re-probed in the next; a transient failure's backoff starts over with each new subscriber. A transport failure's message (which names host:port) is dropped at the seam: callers see `JellyboostTransportException` with the original type only.
  5. **Persistence is a `SharedPreferences` file in `:core:network`** (`server_capabilities`, keyed `serverId/userId`), not Room and not `:core:datastore`: a disposable server-derived cache like `home_layout`, and a `:core:datastore` interface would be another public declaration.
  6. **The fakes are in-process OkHttp interceptors**, not MockWebServer, which is not a dependency; no library added. They live in `:core:network`'s test sources until a second module needs them.
- **Reason:** (1) ARCH-2's rule is that a core module exports nothing without a consumer. (2) The player's interceptor attaches whatever token the client holds; a seam call has to be bound to the session that made it, so its request goes out with that session's token or not at all and its answer is never attributed to a later session (A → B → A included). (3) "Features observe it, none probes on its own" — with no feature, nothing should be sent. (4) A 401 or a proxy's HTML page is neither "stock" nor worth retrying; caching it as stock would hide every surface for that account until a later probe. (5)(6) Smallest change that meets the requirement.
- **Tests:** none weakened. New: `LanguagesStockServerTest`, `JellyboostApiTest`, `JellyboostAuthInterceptorTest` (incl. no token to `image.tmdb.org`), `ServerCapabilitiesRepositoryTest`, `SharedPreferencesCapabilityStoreTest`, `ProductionClientTest` (the module's client against a loopback HTTP server). One test of this wave was corrected, not weakened: `JellyboostApiTest`'s "missing lists decode as empty" pinned the very leniency that let a proxy's `{}` pass as the fork; it now asserts that an object without both lists is refused, and the null-metadata-language / unknown-field case keeps its own test.

## 2026-12-12 — M15 wave 1, tracks: the menu logic lives in `:player`, untagged streams keep their own row, "Off" is sent as `-1`, downloads keep a sidecar per stream
- **Scope:** `player/.../tracks/` (new: `TrackMenu.kt`, `PlaybackTrackMenus.kt`), `PlaybackTrack` (stream facts the menus read), `PlaybackInfoResolver.toTrack`, `PlayerViewModel` (`asRequest`, `selectAudioEntry`/`selectSubtitleEntry`, `preferLocal`), `PlayerSheets`/`PlayerSheetChips`/`PlayerUiState`, `LanguageNamer`, three new `player` strings in every locale. Docs: `playback.md`, `offline-playback.md`, `chromecast.md`, `downloads.md`.
- **Plan said:** `docs/notes/jellyboost-m15-plan.md` wave 1: start from `DefaultAudioStreamIndex`/`DefaultSubtitleStreamIndex`, respect `IsForced`, audit the overrides; port `web/src/jellyboost/playback/trackMenu.ts` (one entry per language, forced hidden, "Off" plays the matching forced track, audio switch re-picks forced) to the online sheet, offline player, cast track handle and download track selection.
- **Done instead:**
  1. **The pure unit is `internal` to `:player`**, not shared from `:core:common`: a public top-level there is a `public-toplevel-layered` ratchet bump, and the download side does not need the menu (point 4).
  2. **A stream whose language is unknown keeps its own row**, named by its title; the web groups every untagged stream into one `''` row. On a stock server with untagged files that collapse would leave the second track unreachable. Every `trackMenu.test.ts` case still passes unchanged (`TrackMenuTest`); two cases are added for the difference.
  3. **Re-negotiations send subtitles off as `-1`.** Override found: `asRequest` sent `selectedSubtitleIndex` as is, so `null` ("Off") let the server re-pick its default on a quality change, a cast transfer either way, a resend, a decoder fallback, and every audio switch the stream could not make in place — subtitles came back on. Opens still name no track (server choice); the next episode and SyncPlay swaps still start on the new item's defaults. **Review fixes:** start and progress reports send Off as `-1` too, as jellyfin-web does — stock `RememberSubtitleSelections` stores whatever a progress report says, and a stored `null` brought the default subtitle back at the next open; and a server's `DefaultSubtitleStreamIndex = -1` (that remembered Off) resolves to `null`, Off, as the request's own `-1` does, instead of an index no stream has (which left the container's default subtitle on under an "Off" chip).
  4. **Download track selection is unchanged in mechanism:** the baked track was already the source's `DefaultAudioStreamIndex`, and every audio stream still gets a sidecar rather than one per menu row; forced text subtitles were already planned as sidecars (now pinned). The menu's download sibling is `preferLocal`: on a downloaded item a row's representative the file lacks is swapped for a stream of the same row the file holds, so choosing a language already on disk never streams; the same rule makes "Off" plain when the forced track has no sidecar. Not applied while casting.
  5. **Chips:** the audio and subtitle chips hide when their menu has one row (two streams of one language; a file whose only subtitle is forced).
  6. **Labels** come from ICU `LocaleDisplayNames` with dialect names (the web's `Intl.DisplayNames`), so a VFQ dub reads "Canadian French". The "[CC]" and " – " composition is ported literally, as the web has it.
- **Overrides audited, nothing else found:** no per-item track choice is stored anywhere (datastore, Room); ExoPlayer gets no preferred audio/text language; `PlaybackInfo` sends no `userId`, and 10.9+ falls back to the token's user, so the defaults are the user's; `LocalPlaybackResolver` already started on the cached source's defaults (baked track for a transcode); `CastPlayerHandle` needed nothing (a forced index is selected like any other side-loaded VTT).
- **Reason:** (1) ARCH-2 and the ratchet. (2) Stock-server compatibility. (3) "A user's explicit in-session pick still wins." (4) Smallest change that keeps the existing download pipeline and its tests intact. (5)(6) A one-row picker is no choice; the plain-language rule is the point of the port.
- **Tests:** none weakened. New: `TrackMenuTest` (every web case + 2), `PlayerTrackMenuTest` (server choice at open; Off kept across a quality change and a renegotiated audio switch; Off plays forced; audio switch re-picks/drops forced in place and in one negotiation; full subtitles untouched; `preferLocal`), `ServerChosenTracksTest` (both resolvers), `PlayerViewModelCastTest` "subtitles turned off here stay off on the television", `SheetChipSpecTest` (two chip cases), `DownloadFilePlannerTest` (forced sidecar), `PlayerTrackDialogsA11yTest` (instrumented: merged row, spoken sentence, selected state, ATF).

## 2026-12-12 — M15 wave 1 images: tags already on every URL; the image cache scoped per account; downloads and the item cache stay per server
- **Scope:** `:data` `ItemMapper` (album fallback), `:app` `AccountScopedImageCacheInterceptor` + `JellyboostApplication.newImageLoader`, `:data:downloads` `DownloadedArtworkRefresh` + `DownloadedMetadataRefresher`. Docs `server-scoping.md` (Images), `downloads.md`, `account-switching.md`.
- **Plan said:** PLAN.md M15 wave 1 / `docs/notes/jellyboost-m15-plan.md`: "Translated images: every image URL builder passes the DTO's tag (incl. series/parent tags). Siblings: cast metadata, download artwork, media notification." "Per-user cache keys: Room/offline rows and image cache keyed by server + user."
- **Done instead:**
  1. **The audit found every builder already tag-bearing** (`SdkImageUrlFactory` returns no URL without a tag; cast metadata, the notification, SyncPlay and download artwork all draw from `ItemMapper` URLs or plan from DTO tags). The one missing sibling was jellyfin-web's album step in the primary chain (own → **album** → series → parent), added. Tag-less on purpose: trickplay tiles (the DTO has no tag), and the post-switch notice / identity row, which build no avatar URL at all.
  2. **The image cache is keyed by server + user** through a Coil interceptor (memory-key extra, disk-key prefix `<serverId>/<userId>|`), not by changing URLs: the fetched URL stays the stock one. The generation is left out so one account's keys survive restarts; an explicit caller key (trickplay's token-stripped one) is scoped, not replaced. Entries written before the upgrade are orphaned once and age out of the LRU.
  3. **Downloads and the `items` cache stay keyed by server, not server + user.** Downloads are the device's per server by the M14 track 1 decision, and their item rows go with them; browse-cache rows are already purged on every switch. Per-user artwork on a Jellyboost server is instead kept current: the downloaded-metadata refresh already re-runs on each account change, and now `DownloadedArtworkRefresh` re-fetches a stored image whose tag (or address) differs from today's plan. On a shared server the stored poster therefore follows the account that last refreshed online. **Review fix:** only a download whose directory is on the volume in use is refreshed (`DownloadStorage.holdsItemDirectory`), and an image is replaced in place, never re-pointed: with the chosen card unmounted the active root falls back to another volume, where every file looks missing, and the refresh had been re-fetching the library's artwork there, out of reach of the delete and the orphan sweep. An absent volume is "skip for now". `SubtitleSidecarTopUp`, the sibling, gets the same rule.
  4. **The stored tag is recorded in the file row's existing `url`** (`…?tag=`), compared without the origin; no new column, no schema change.
- **Reason:** (1) nothing to fix where the tag was already passed; the album step is the stock web client's chain. (2) a URL is shared by every account while a Jellyboost server can answer it per user; a key extra keeps the request itself stock and the hit rate per account stable. (3) re-keying downloads per user would contradict the device-owned downloads decision and duplicate gigabytes per account for one poster; refreshing the small artwork gets the same visible result. (4) the URL is what was fetched, built by the planner from the tag, and holds the tag losslessly; a column would duplicate it.
- **Tests:** none weakened. New: `AccountScopedImageCacheInterceptorTest`, `TranslatedImagesStockServerTest` (the real `SdkImageUrlFactory` on a stock server), `DownloadedArtworkRefreshTest`; new cases in `ItemMapperTest` (album and parent-logo fallbacks, a changed tag is a changed URL for every inherited image) and `DownloadedMetadataRefresherTest` (the artwork refresh gets the downloads, not the parents; its failure costs neither the metadata write nor the sidecars).

## 2026-12-12 — M15 wave 1, seamless intro: one playlist, the film resolved before the first intro, intros reported as their own items to the server only, and skipped whenever the film is not opened fresh, alone, here
- **Scope:** `player/.../intro/IntroSource.kt` (new: `IntroSource`, `ServerIntroSource`, `QueuedIntro`), `PlayerApi.getIntros` (stock `GET /Items/{id}/Intros`), `PlaybackSessionController.open(withIntros)` + `SessionOpenResult.Opened.intros`, `PlayerHandle.prepareWithIntros`/`skipToFeature` (`ExoPlayerHandle`, `RoutingPlayerHandle`), `PlayerEvent.MediaItemChanged`, `PlaybackSnapshot.mediaId` + `isOf`, `PlaybackReporter` (identity guard, `reportIntroStart`/`reportIntroStop`/`closeIntrosDetached`), `PlayerViewModel` (the intro phase), `PlayerUiState.intro`, `PlayerScreen` (`SkipIntrosButton`), one new `player` string in every locale. Docs: `playback.md`.
- **Plan said:** `docs/notes/jellyboost-m15-plan.md` wave 1: "fetch `GET /Items/{id}/Intros`, queue intros ahead of the feature in the same Media3 playlist with the feature's PlaybackInfo resolved early; position reporting must verify the item identity so the intro never writes progress to the movie." The brief for this item adds: resolve the feature early *while the intros play*; decide whether intros report as their own items, following the stock web client; skip on resume, offline/downloaded, SyncPlay and casting; respect an existing intro or cinema-mode setting; never block the feature on an Intros failure.
- **Done instead:**
  1. **The film's `PlaybackInfo` is resolved before the first intro starts, not while it plays.** The intro list is fetched concurrently with it; the intros' own `PlaybackInfo` follow once the film's cap is known, and the whole playlist (intros, then the film) is prepared in one `setMediaSources`. Putting the film in the playlist at prepare time is what makes the hand-off gapless (ExoPlayer buffers the next entry while the last intro plays); appending it later would surface a failed film resolve in the middle of an intro and leave a playlist with no film. Cost: the first intro waits for the film's negotiation, which is the screen's normal wait anyway. Each half is bounded by a 5 s budget (`INTRO_BUDGET`), and at most 5 intros are queued.
  2. **Intros report as their own items, as jellyfin-web reports them** (the web fork's `playbackmanager.js` concatenates the intro items into the play queue and reports each through the normal path), but **to the server only, start and stop only**: `reportIntroStart` at 0, `reportIntroStop` at the intro's runtime when it played out, at its own position when it was skipped, positionless and `failed` when the reading cannot be vouched for. No progress ticks and no local `user_data` write: the local write-through exists for resume positions the user cares about, and the stop carries the one position the server needs. The film's start is reported when the playlist reaches it, so the server never shows the film playing under a trailer.
  3. **Identity is checked by item id, in two places.** `PlaybackSnapshot.mediaId` is the current playlist entry's id (the local player always sets it; a receiver or a test double leaves it `null`, which is not refused). `PlaybackReporter.reportProgress` refuses a reading of another item; `reportStop` closes the film positionless and `failed` on one, even an ended one (an intro ending is not the film ending). The ViewModel's `vetted` marks such a reading invalid, so no scrubber anchor, `lastValidReading`, saved-state position, segment or up-next decision is taken from it, and `vouchedReading` answers the film's own start while an intro plays. That start is where a re-negotiation, a cast transfer and the SyncPlay host snapshot put the film mid-intro.
  4. **Skip rules.** Intros are asked for only by the screen's first open, from position 0, outside a group, not casting, not for another server's download (`wantsIntros`). The controller re-checks that the resolved film is a streamed `RemotePlaybackMediaSource` at 0 on this device: a downloaded file (which also covers offline), a resume, or a cast session that started mid-resolve all play the film alone, and a cast flip during the intros' listing or negotiation re-opens the film without them — whether or not any intro survived (review fix #2). Re-negotiations, transfers, the group's next item and up-next episodes never ask. **SyncPlay: always skipped**, including a group joined while the open resolved or mid-intro (the film starts at once): "all members would agree" has no protocol behind it, and a member mid-trailer is somewhere the group cannot follow. **Casting: skipped.** The receiver loads one item (`CastPlayerHandle` keeps the interface default of `prepareWithIntros`, which prepares the film alone), and a transfer mid-intro sends the film from its own start.
  5. **No cinema-mode setting exists in this app, and none is added.** The web client's `enableCinemaMode` is a per-browser setting that defaults to on; here the server's intro provider is the switch. A stock server has none and answers an empty list.
  6. **Failures:** the Intros call failing (404, 5xx, transport, timeout) or an intro's `PlaybackInfo` failing drops that part and plays the film. Nothing is retried, because the film cannot wait. An intro that fails *while playing* re-negotiates the film alone from its start; only a failure of the film on its own reaches the decoder-fallback ladder.
  7. **Every exit of an intro phase closes what it opened.** Skip, a re-negotiation, leaving the screen, a cast transfer, a new item and a music claim (`PlaybackHandover`) each stop the intro on screen as itself and kill the encoders of the entries queued after it (later intros, and the film), since a playlist buffers its next entry early. The film gets no stop report while it has not started. Each next item's start (the next intro, or the film) is sent only after the previous intro's stop (`PlaybackReporter` orders both start reports behind every intro close): the stock server's stop clears the session's "now playing" whichever item it names. Once the film is reached the intros leave the playlist (`PlayerHandle.dropIntros`), so a media-session "previous" cannot replay one unreported. A track, quality or fallback change mid-intro re-negotiates the *film*, from its start, alone: the film's track indices are never offered to an intro's tracks.
  8. **UI:** the existing segment-skip pill, same style and place, labelled with its own string, "Skip to the film" (`player_skip_to_film`) — the segment skip's "Skip intro" reads "skip the opening credits" in several languages (fr, it, ja, pt-BR, zh); its state says "Intro 1 of 2 playing" through `stateDescription` on the button node itself (a new `GhostPillButton(stateDescription =)`), with a polite live region there. No new visual element, so no Claude Design pass. While an intro plays the seek bar reads the intro (seeking stays within it), trickplay is hidden, and no segment or up-next card is decided.
- **Reason:** (1) the plan's "same playlist" and "resolved early" are only both satisfiable by resolving first. (2) The brief's "follow the web client", minus the local writes the web does not have. (3) "State writes need a verified source": the item id is the one identity both the reporter and the ViewModel can check. (4)(5) The brief's skip rules and the web client's own (`getIntros` skips on `startPositionTicks`); there is no setting to respect. (6) "Classify failures": every intro failure is permanent for this open and costs only the intros. (7) "Await what you start."
- **Tests:** none weakened. New: `PlayerViewModelIntroTest` (queueing; stock no-intros; resume, group and group-joined-mid-intro skips; release mid-intro; seek bar vs segments; the film's segments after; the pending track waits for the film; intro → intro → film with one negotiation; skip without re-negotiating; a failing intro plays the film from 0; a track change mid-intro), `PlaybackSessionControllerIntroTest` (one prepare; stock empty list; not asked; resume; downloaded; receiver; a handle that cannot queue; a music claim mid-intro), `PlaybackReporterIntroTest` (the film never written from an intro reading; an ended intro is not an ended film; intro start and stop as itself without local writes; encoders killed), `IntroStockServerTest` (empty, 404, 5xx and transport, timeout, offline, filtering, a failing intro and the budget). `ControlsAutoHideTest` gains the new action in its exhaustive list.

## 2026-12-12 — M15 wave 1 adversarial review: 13 confirmed findings fixed, none disputed
- **Scope:** the wave's three items (tracks, images, intro). The three entries above are amended in place where a decision changed; this entry is the index.
- **Plan said:** CLAUDE.md: `/adversarial-review` at the end of every wave, confirmed findings fixed before merge, each fix with a test that fails without it.
- **Done:** intro — skip leaves the phase before seeking, so ExoPlayer's synchronous item transition no longer runs the exit twice (#1); a cast flip during the intros' listing re-opens the film for the right player even when no intro survives (#2); next starts wait for the previous intro's stop (#3); a music claim or sign-out mid-intro kills the later intros' encoders too (#4, #11); the intros leave the playlist once the film is reached, and the saved-state position ignores invalid readings (#5); the pill's state is on the focused button node (#9), its own string in every locale (#13), with an instrumented semantics test (#10) and unit tests for the other unpinned guarantees (#12: at most five intros, a cast flip mid-negotiation, the group snapshot mid-intro, a quality change and a new item mid-intro). Tracks — a server `-1` default is Off (#6), Off is reported as `-1` (#7). Images — the artwork refresh skips a download on a volume that is away and never re-points a row (#8).
- **Reason:** findings confirmed by the review's skeptics; every fix is the review's suggested one or its narrower sibling.
- **Tests:** none weakened. Two existing download fixtures (`DownloadedArtworkRefreshTest`, `SubtitleSidecarTopUpTest`) now lay the item directory out under a stubbed downloads root, as `FileDownloadStorage` does, because the refresh now asks whether that directory is on the volume in use. Every new test was seen failing with its fix reverted, except `SkipIntrosButtonA11yTest` (instrumented; compiled, not run — the tablet refuses instrumented APKs) and the five-intros cap (no code change).

## 2026-12-12 — M15 wave 2, per-user languages: the repository stays in `:core:network`; a save drops the browse cache and reloads browse screens; offline values held in memory only
- **Scope:** `core/network/.../languages/` (new: `LanguagesRepository`, `LanguagesModels.kt`, `LanguagesStockApi.kt`), `JellyboostApi.setUserLanguages`, `:data` `ConnectivityRefresher`, `:feature:settings` (Languages category, page, two pickers, the track-language question), `:app` routes. Docs: `languages.md`, `jellyboost-seam.md`, `settings.md`.
- **Plan said:** `docs/features/jellyboost-seam.md` and STATUS "Next": the first consumer is "wave 2's languages repository in `:data`", which "makes `ServerCapabilitiesRepository` and the calls it needs public" and "moves the fakes to a shared test-fixtures source set". The canvas ("Jellyboost M15 Wave 2 — Languages settings") and the brief: invalidate cached browse data after a save; offline both rows disabled.
- **Done instead:**
  1. **`LanguagesRepository` lives in `:core:network`** (package `languages`), beside the gate and the seam. `ServerCapabilitiesRepository`, `JellyboostApi` and the DTOs stay `internal`; the public surface is the repository and four models (`UserLanguageSettings`, `LanguagesState`, `LanguageCulture`, `TrackLanguagePreferences`). The fakes stay in `:core:network`'s test sources; no test-fixtures source set. This is the `public-toplevel-layered` baseline bump in `scripts/pattern-baseline.json` for the new public files.
  2. **Cache invalidation** deletes this server's `BROWSE_CACHE` rows (the account-switch precedent; the `items` table is per server, M15 wave 1) and emits `LanguagesRepository.browseDataChanged`, merged into `ConnectivityRefresher.connectivityChanged`, so every screen already reloading through `reloadOnChange` (Home, Library, Detail, Search, Music, …) refetches. It fires on any save that changed the metadata language or the understood list (the server uses the latter for default tracks), and never for an answer that arrives after an account switch.
  3. **Offline, the values read earlier in the session are held in memory per session identity, not persisted.** The hub keeps showing them; the rows are disabled with "Connect to change your languages". An account never read online shows the connect line on the hub too.
  4. **The track-language question is held in a singleton (`TrackLanguageOfferHolder`) tied to the saving session**, because the picker closes on save before the question can be drawn on the Languages page. It stays up on a failed answer, with the reason; a refused answer hides *Use*.
  5. **Naming:** languages are named from `java.util.Locale` in the device's language, the server's `DisplayName` only when the device has no name, and the code last; the hub uses the same rule (no culture fetch to draw the hub). "Library default" is hidden while the picker is filtered.
  6. **Two-pane:** a pane left open on Languages shows Playback while Languages is absent; the compact page and both pickers leave on their own (`LeaveWhenGone`) when the surface goes.
- **Reason:** (1) keeps the gate and the seam internal and lets the stock proof run end to end over the real gate, seam and `StockServerFake` without sharing test sources across modules; `:feature:settings` already depends on `:core:network` and not on `:data`. (2) the reload path every browse screen already has, rather than a new signal per screen; the brief's "titles, overviews and images refetch". (3) a value the user can change from another device is not worth a persisted copy; showing the last one read is enough for the hub. (4) the canvas draws the question on the Languages page after the picker returns. (5) JVM-testable and offline-safe. (6) "absent, not disabled".
- **Tests:** none weakened. `ConnectivityRefresherTest` constructs the refresher with the new repository argument (every case, unchanged assertions) and gains a case; `SettingsViewModelTest` constructs the ViewModel with the two new arguments; `SettingsSummariesTest`'s full-state fixture gains a languages value so "every category has a summary" covers the new one, plus a routing line for it.

## 2026-12-12 — M15 wave 2 review fixes: saves on the application's scope, a `Unknown` languages state, rows that stay put
- **Scope:** `LanguagesRepository` (`saveAsync` queue, `state` scoping), `LanguagesState.Unknown`, `:feature:settings` (`LanguageChoices`, `LanguagePickerViewModel`, `LeaveWhenGone`, the understood picker's sections, the filter's announcement, the downloads note in every locale). Docs: `languages.md`, STATUS. Index of the review's 14 confirmed findings; the wave 2 entry above stands except where this one amends it.
- **Plan said:** the wave 2 entry above and the canvas: "Choosing a row saves immediately (POST) and returns"; "each tick POSTs the full list, order preserved"; understood picker sections "Ticked" (in tick order) and "All languages".
- **Done instead:**
  1. **Saves run on the application's scope, one at a time, in the order asked** (`LanguagesRepository.saveAsync`, a channel drained by one coroutine). Recording the answer and the browse-cache refresh happen there, so a picker closed mid-save (Back right after a tick) loses neither the tick nor the bookkeeping. A queued save is not sent once another account is signed in. The metadata choice's track-language question is decided by `LanguageChoices`, a `:feature:settings` singleton on `@ApplicationScope`, rather than inside the repository: the offer rule and its holder are feature code, and the repository would otherwise have to make them public (findings 1, 5).
  2. **Retry re-applies the failed change to the current list** instead of resending the list captured at failure, so a tick saved after the failure is kept (findings 6, 10).
  3. **Refinement of the canvas:** the understood picker's sections are drawn from the ticks as they were when it opened. A tick changes its row's checkbox in place; the newly ticked languages move to *Ticked* the next time the picker opens. Rows moving under the finger made the next tap tick the neighbour and lost TalkBack focus (finding 8).
  4. **`LanguagesState.Unknown`** for "signed out, or the gate does not know yet"; `Absent` now means a confirmed stock server or a 404. `state` uses `replayExpirationMillis = 0`, so a new subscriber starts from `Unknown`, never from an earlier session's value, and only `Absent` makes an open page or picker leave (`LeaveWhenGone(gone)`), so a screen back from the background stays (finding 3). On a never-probed stock server the state reads `Unknown` then `Absent` rather than `Absent` throughout; both draw nothing.
  5. Choosing the row already selected compares base languages, so a regional value (`fr-CA`) is not overwritten by `fr` (finding 2). The downloads note now says what happens: downloaded titles switch language when they next refresh online (finding 4). The picker's spinner is named and announced and the filter's result count is a live region (finding 9).
- **Reason:** (1) "Await what you start" and the audit's lifetime lesson: the work outlives the screen that asked; the `signOut` precedent (`@ApplicationScope`). (2) the documented guarantee that the server ends with the last list drawn. (3) "Dynamic a11y ships with the surface"; the web fork also builds the ticked-first order once, at render. (4) "State writes need a verified source" and absent-not-disabled without false exits. (5) honest copy; base-language selection already drawn by the picker.
- **Tests:** none weakened. `LanguagesRepositoryStockServerTest` now expects `Unknown` before `Absent` on a never-probed stock server (item 4; it still asserts nothing is ever available and only the probe is sent). `LanguagePickerViewModelTest` moved from mocking `save` to `saveAsync` with the same assertions, and its old "quick ticks" case now also asserts each tick is sent at once. New repository cases (caller gone mid-request, order, other account, fresh subscriber, backoff cap, cultures per server, understood-only invalidation), view-model cases (picker closed mid-choice and mid-ticks, Retry after a later tick, the regional no-op, a second choice ignored, rows kept in place, `Unknown` is not gone), `SettingsViewModelTest` (leaving only on `Absent`), and instrumented `LanguagesA11yTest` (dialog swept in its own window, every surface at both scales, the live regions) and `LeaveWhenGoneTest`, compiled, not run.

## 2026-12-13 — M15 wave 3, Leaving soon / Keep it / Keep forever: the contract in `:core:common`, the row under the hero, and the canvas' departures from the web
- **Scope:** `core/common/.../prune/` (new: `PruneRepository`, `PruneModels.kt`, `PruneRules`), `core/network/.../prune/DefaultPruneRepository` (+ `JellyboostApi` prune calls and DTOs), `core/ui` (`Leaving.kt`, `prune/LeavingActions`, `prune/PruneMessageText`, `rememberActionSnackbar`, `SelectionAppBar`'s menu, 31 strings in every locale), `:feature:home` (`HomeLeaving`), `:feature:detail` (`DetailLeaving`, header), `:feature:library` (`LibraryKeepForever`). Docs: `pruning.md`, `jellyboost-seam.md`, STATUS.
- **Plan said:** PLAN.md M15 and the wave 2 precedent: the fork's repositories live in `:core:network` beside the gate; the web client's leaving row and detail panel (`web/src/apps/jellyboost/leaving/*`, `keepforever/*`); the brief: the row is the FIRST home row, an item long-press menu gets the keep-forever entries, offline "Keep it" and ∞ disabled with one shared string.
- **Done instead:**
  1. **The public contract lives in `:core:common`** (`PruneRepository` interface, models, `PruneRules`); the implementation stays `internal` in `:core:network` and is bound by Hilt (`PruneModule`), the `SyncPlaySession` pattern. Feature modules fed by `:data` may not have the SDK on their classpath (ARCH-1), so they cannot depend on `:core:network` the way `:feature:settings` did for languages. This is the `public-toplevel-layered` baseline bump in `scripts/pattern-baseline.json` for the three new `core/common/.../prune/` files (11 declarations, every one consumed by `core/ui` or a feature).
  2. **The row sits directly under the home hero, as the first row**, not above the hero: the hero is full-bleed under the chrome (`ChromeOverHeroEffect`), and a row above it would break both. With no hero (nothing to resume) it is the top of the page.
  3. **Canvas departures from the web, as the approved canvas draws them:** the detail panel sits directly under the action row (the web puts it at the foot of the page); a movie's panel line has "Keep it" but no ∞ (the toggle is right above it); a season 0 reads "Specials", never "Season 0"; on compact the ∞ toggle follows Watched in the Play/Download/Watched row (the heart stays in the overlay nav), on wide it follows Watched after the heart.
  4. **The read-only "Kept forever" / "Kept forever with its series" mark sits under the action row**, above the panel, not in the meta line: the meta line is part of the title lockup drawn over the artwork on compact, and the mark belongs with the other keep controls.
  5. **No item long-press menu is added:** none exists anywhere in the app (long-press starts batch selection). The keep-forever entries live in the batch selection bar's new "More actions" overflow menu (library grid only; the detail page's selection holds episodes, which cannot be kept forever). Offline, or on a stock server, the menu has neither entry.
  6. **Offline, "Keep it" and ∞ stay tappable but dimmed**, and a tap says why nothing happens, with two strings rather than one: "Connect to keep this title." and "Connect to keep titles forever." — one shared sentence would be wrong for one of the two buttons.
  7. **The countdown is computed on the device** from the notice's `pruneAt` with the server's rule (`max(0, ceil((pruneAt − now − 1 min) / day))`) and a one-minute wall clock, so it stays right offline; offline notices are held in memory for the session only, not persisted (the languages precedent).
  8. **Failure copy beyond the brief:** a 401/403 on any keep reads "You cannot keep titles on this server." with no Retry; an Undo after Keep that the server refuses with 409 reads "It is too late to undo: the title stays." (`prune_undo_too_late`), other Undo failures "Could not undo. Please try again." with Retry when transient. A keep-forever 409 (inherited or already changed) is the brief's failure copy without Retry.
  9. **The detail ∞ toggle is silent on success**, like the heart: its new state (spoken through `stateDescription`, polite live region) is the answer. Cards and panel lines announce "… will never be removed." with Undo.
  10. **`GET KeepForever/{itemId}` answering 404 hides the toggle for that title only**; it is not read as a stock server (the server answers 404 for a title the user cannot see or a type it does not support). Only the notices route's 404 means the surface is absent.
- **Reason:** (1) ARCH-1 and stock compatibility: the gate and the seam stay internal, features see only a capability-gated interface. (2)(3)(4) the approved canvas and the hero's layout constraints. (5) "absent, not disabled", and nothing to attach a menu entry to. (6) honest copy per button. (7) offline correctness without a second persisted copy of server state. (8) "classify failures": permanent answers never offer a Retry that cannot help. (9) consistency with the heart. (10) the server contract (`PruneController.cs`).
- **Tests:** none weakened. `HomeViewModelTest`, `ItemDetailViewModelFixture` and `LibraryViewModelTest` construct their ViewModels with the new `PruneRepository` argument (a relaxed mock reading `Unknown`; every assertion unchanged). `FakeServers.JellyboostServerFake` gains per-route answers (falls back to 404 as before). New: `PruneRulesTest`, `PruneRepositoryTest`, `PruneRepositoryStockServerTest`, `LeavingActionsTest`, `HomeLeavingTest`, `HomeLeavingStockServerTest`, `ItemDetailLeavingTest`, `ItemDetailLeavingStockServerTest`, `LibraryKeepForeverTest`, `LibraryKeepForeverStockServerTest`, and instrumented `LeavingA11yTest` (compiled, not run).

## 2026-12-13 — M15 wave 3 review fixes: server roots, client-side defences, and what changed against the wave's own entry
- **Scope:** `core/common/.../prune/` (`PruneRepository`, `PruneChange`), `core/network/.../prune/DefaultPruneRepository` and the prune DTOs, `core/ui/.../prune/LeavingActions` + `PruneMessageText`, `core/ui/.../component/Leaving.kt` + `JellyboostSnackbarHost.kt`, `HomeLeaving`/`HomeScreen`, `DetailLeaving`/`ItemDetailScreen`/`ItemDetailHeader`, `docs/features/pruning.md`; the adversarial review of the wave (20 confirmed findings).
- **Plan said:** the wave 3 entry above: on a successful keep "the notice leaves [leaving] and its replacements join"; one Undo per change; the toggle read once per title.
- **Server roots (jellyboost-server, read-only from here; recorded, not fixed):**
  1. `PruneController.Keep` and `SetKeepForever` return `replacements` mapped without the visibility filter `GET Notices` applies (`GetVisibleNoticesAsync` / `IsVisibleStandalone`): the candidates are picked server-wide for disk space, not per user (review #1, #5).
  2. `Keep` answers "already-kept" with the same 200 body as "kept", `SetKeepForever` answers "already" (inherited included) with 200 too, and `UndoKeepAsync` checks only the state and the 24 h window, not who kept: an Undo after an "already" answer reverts somebody else's keep (review #4).
  3. The same "notice gone" answers 409 for administrators and 404 for everybody else (the notice is not visible to them); the client already maps both to "no longer leaving" (review #2/#11).
  4. `ResolvedByName` is filled only for administrators, so for everyone else "this account kept it" cannot be checked by name.
- **Done instead (client, minimal and defensive):**
  1. **The answer's `replacements` are ignored entirely.** A successful keep removes the kept card at once and reads the filtered `GET Notices` again; a successful keep forever drops the notices it covers (the title, or a series' seasons) at once and reads again. The app does not try to filter the server's list itself. This reverses item "keep … its replacements join" of the wave entry; the test `keep removes the notice and adds the pending replacements` is replaced by `keep removes the notice at once, ignores the answer's replacements and reads the filtered notices`, which asserts the opposite on purpose (the old behaviour was the bug).
  2. **Undo only for a change that is this call's.** `keep` and `setKeepForever` return `PruneChange(value, byThisCall)`. `byThisCall` needs the server's own stamp (`resolvedAt` on the kept notice, `keptAt` on the state) at or after the tap was sent, with 30 s of slack for a device clock running ahead, and, when the server names who did it (`resolvedByName` / `keptByName`, administrators only), the signed-in user's name; an inherited keep forever is never this call's. No stamp means "already": "{title} will stay." without Undo. Limits: for a non-administrator the name cannot be checked, so a keep someone else made in the 30 s before the tap would still read as ours; a device clock more than 30 s ahead costs the Undo, never a wrong revert. Both DTO fields existed on the server; the client DTOs gained `resolvedAt`, `resolvedByName`, `keptAt`, `keptByName`.
  3. **A title is busy as a whole.** `LeavingBusy` blocks a title while either its keep or its keep forever is in flight (keyed on the notice id and the normalized item id), and both buttons of the card or panel line are disabled meanwhile.
  4. **An Undo lives for its window only.** `Kept`/`KeptForever` carry `undoUntilMillis` on a monotonic clock (10 s); the snackbar shows Undo only for what is left of it, and a message whose window has passed (a snackbar cut short by navigation) is consumed without being shown again (`rememberActionSnackbar(isStale = …)`).
  5. **Freshness.** `refreshNotices()` now cuts a retry wait short (`collectLatest` over the reload requests); Home and detail call `refreshNoticesIfStale()` on `ON_START` (5-minute threshold, as the web's staleTime). The detail toggle is read again on every return to the page, after a refresh, and on any keep-forever change of the title or its series (the repository now publishes `keepForeverChanges` app-wide instead of `LeavingActions` per screen), transient read failures are retried with backoff (2 s → 60 s), and a tap reads the state first: if it moved meanwhile the new state is shown and nothing is flipped. Home re-reads artwork that failed or came back as the offline placeholder on the next refresh.
  6. **Refusals.** An Undo refused with 401/403 says "You cannot keep titles on this server."; a batch stops at the first 401/403 and says the same; a batch whose states read is refused or says `canChange = false` sends nothing.
  7. **Accessibility.** The ∞ is measured before the weighted *Keep it* pill, so it keeps its 48dp at fontScale 2 and in long locales (the pill ellipsizes); offline controls expose "Connect to keep…" as their state description; every button names its target (`prune_keep_named`, `prune_keep_forever_named`, translated in every locale).
  8. **Docs aligned with code:** the refusal of a notices read is "not retried on its own, earlier notices stay" (not "empty for the session"); keep and undo re-read after any failure; every claim is pinned by a test (backoff cap, refresh cutting a wait, stale threshold, fresh observer after an account change, keep→404 and undo-failure re-reads, account switch leaving no old notice).
- **Disputed / not changed:** review #17's suggestion to map `SessionChangedException` to a non-retryable failure — an account switch clears every back stack (`navigateClearingBackStack`), so no Retry survives it, and the client really does not know the outcome; the repository's `record()` guard is kept as a second guard behind `JellyboostApi`'s own check (pinned in `JellyboostApiTest`), and the test now asserts that the new account's row holds nothing of the old one's.
- **Reason:** the review's confirmed findings, with the owner's direction to keep client fixes minimal and defensive and record the server roots here.
- **Ratchet:** `scripts/pattern-baseline.json` `PruneModels.kt` 9 → 10 (public-toplevel-layered) for `PruneChange`, which the feature modules read through `PruneRepository` and so must be public, as for the wave's other models.
- **Tests:** one test deliberately inverted (item 1 above, the old assertion encoded the bug); none weakened or deleted. New cases in `PruneRepositoryTest`, `LeavingActionsTest`, `HomeLeavingTest`, `ItemDetailLeavingTest`, `LibraryKeepForeverTest`, and `LeavingA11yTest` (compiled, not run).

## 2026-12-14 — Another server's download opens its own detail page and draws its stored artwork (supersedes "plays directly" of 2026-12-11)
- **Scope:** `Routes.ItemDetail.serverId`; `:feature:detail` (`ItemDetailViewModel` owner mode, `DetailDownloadsDelegate`, `ItemDetailUiState.ownerServerId`/`isForeign`, `PlayRequest.ownerServerId`, `ItemDetailScreen` `foreignActions`, nullable `DetailActionHandlers` actions); `:data` (`JellyfinRepository.LocalCopies`, `OfflineJellyfinRepository.ownedBy`/`OfflineLocalCopies`, `ItemEntityMapper.artworkOf`/`storedArtworkFile`/`Artwork`, `cache/StoredArtwork.kt`); `:data:downloads` (`DownloadRepository.observeStatesOf`/`observeBytesOnDiskOf`, `DownloadRepositoryImpl` memo reset per server, `DownloadedMediaProvider.artworkFile` references); `:core:database` `DownloadDao.filesOfTypes`; `:app` (`DownloadedArtworkInterceptor`, `JellyfinNavHost` `itemRoute`); `:feature:downloads` (`DownloadItem.opensDetails`, `onOpenDetails`, `downloads_action_open_details` in every locale).
- **Plan said:** the multi-server brief, item 6 — "Tapping a foreign-server download opens the offline/downloaded detail rendering (local data), never a live query of the current server; server-dependent actions are absent there, exactly as when offline." The 2026-12-11 entry *Another server's download plays from disk and reports nothing* diverged from it ("the Downloads tab has no detail page … so a foreign row plays directly"); the owner rejected that divergence, and the foreign rows had no artwork (their image URLs were built against the signed-in server, and the stored-file fallback answered for the active server only).
- **Done instead (brought back to the brief):**
  1. **A foreign film or episode row opens `Routes.ItemDetail(itemId, serverId = owner)`** (click label "Open details"). The page reads `JellyfinRepository.LocalCopies.of(owner)` — the owner's Room rows, the cached blob as the watch state, no account's `user_data` — and never the signed-in repository, online or offline. The 2026-12-11 entry's playback rules stand behind it: Play on that page goes to `Routes.Player(serverId = owner)` (from disk, no report, no negotiation, refused while casting) at the blob's resume position. The rest of that entry (no report, no write, one-track music queue) is not superseded.
  2. **Server-dependent actions are absent, not disabled:** favourite, watched, download/retry/cancel, batch selection, SyncPlay group actions, the leaving panel and keep forever, similar items; the connectivity reload and the user-data change feed are not subscribed. Only "Remove download" stays, for a finished download, deleting the owner's rows by key. The brief says "exactly as when offline", but the offline page has no such gate (offline it keeps the local-first watched/favourite toggles and the download button, all of which would write under the signed-in account here), so one explicit gate was added: `ItemDetailUiState.isForeign` and null `DetailActionHandlers` actions.
  3. **Links stay inside the owner's rows:** the series/season chips and every card on the page carry the owner (`itemRoute(item, owner)`); a music destination is unreachable from it.
  4. **Foreign music tracks keep playing directly** from the Downloads row: no track, own or foreign, has a detail page in this app. A foreign row whose cached item is gone also plays directly, having nothing to render a page from. Own-server rows keep their tap (play directly, M10 precedent).
  5. **Artwork at the data layer, not in the UI:** a row of a server other than the signed-in one never gets a URL of the signed-in server. `ItemEntityMapper.artworkOf(owner)` indexes the owner's finished stored image files and the mapper emits a `jellyboost-artwork://<server>/<item>/<kind>?tag=` reference only where a file exists (`null` elsewhere, so the existing fallback chain picks the stored still or series poster); `DownloadedArtworkInterceptor` resolves a reference to its file before loading, read again on each load. Thumbs, logos, season posters, series backdrops and headshots are not stored with a download and stay absent. Not a `file://` URL in the item: stored paths carry spaces and arbitrary title characters a URI string would have to escape.
  6. **No Claude Design round:** the page is the existing detail rendering with actions removed and no new component, which the "minor tweaks" exemption covers.
- **Reason:** the owner's report ("only shown in the downloaded page, with no media detail page, no artwork") and the brief. Reading the owner's rows and the owner's stored files is the only answer that never confuses two servers' identical item ids.
- **API surface:** `JellyfinRepository.LocalCopies` is a nested interface of the existing public repository and `ItemEntityMapper.Artwork` a nested class of the existing public mapper; no new top-level public declaration; `scripts/pattern-baseline.json` and `config/detekt` untouched.
- **Tests:** none weakened or deleted. `ItemDetailViewModelFixture` builds the ViewModel with the new `localCopies` argument and an optional owner (every existing assertion unchanged); `DownloadRepositoryImplTest` stubs `artworkOf` to `null` for every server by default (the mapping calls it asserts are unchanged); `DownloadedArtworkTest` passes a named mapper mock instead of an anonymous one. New: `StoredArtworkTest`, `OfflineOwnedByTest`, `ItemDetailForeignTest`, `DownloadedRowTapTest`, `ItemRouteTest`, cases in `DownloadedArtworkTest`, `DownloadedArtworkInterceptorTest`, `DownloadRepositoryImplTest`; instrumented `ForeignDetailActionsTest` (compiled, not run: the test tablet refuses test APKs).
- **Review fixes (same day):** a foreign page's episode cards carry no long-press at all (no "Select" action, no haptic), not a long-press the ViewModel ignores (`ItemDetailUiState.offersSelection`); a stored-artwork reference tries every copy of the image, the item's own first, and serves the first still on disk, as `DownloadedMediaProvider.artworkFile` does for the signed-in server. New cases in `StoredArtworkTest`, `ItemDetailForeignTest`, `ForeignDetailActionsTest` (compiled, not run).

## 2026-12-14 — `LeavingA11yTest` panel fixture: a line due in 12 hours reads "Leaves tomorrow"
- **Scope:** `core/ui/src/androidTest/.../LeavingA11yTest.kt` (`LINE` fixture only), `KeepItButton` / `GhostPillButton` (`:core:ui`).
- **Plan said:** CLAUDE.md governance rule 4 — "Never weaken or delete a test to make it pass — if a test is genuinely wrong, log via `/diverge` first." `docs/notes/jellyboost-m15-plan.md` wave 3 mirrors the web client's prune rules (`PruneRules`: "The rules the Jellyboost web client applies").
- **Done instead:** the panel test's line moves from `NOW + DAY / 2` to `NOW + 30 s`; its assertions (the line says "Season 2, Leaves today", announces politely, two actions named for the season) are unchanged. Separately, a real defect the same run found is fixed in code: `KeepItButton` set its "Keep <title>" label on a wrapper around the pill while the offline reason sat on the pill's clickable node, so TalkBack focused a button named only "Keep it" and the label node carried no reason. `GhostPillButton` now takes a `contentDescription` that lands on the clickable node beside its state.
- **Reason:** the fixture contradicted the rule it tests. `PruneRules.daysLeft` rounds up with a minute of slack, exactly as the web's `daysLeft` (`Math.ceil((end - now - 60_000) / DAY)`), so 12 hours left is 1 — "Leaves tomorrow" — on both clients; "today" is the last minute. The test failed on the first instrumented run (2026-12-14, test tablet), not because the panel was wrong.
- **Tests:** `offlineEveryControlSaysWhyItDoesNothing` (unchanged) now passes against the fixed button; no assertion removed or loosened.

## 2026-12-14 — Downloads-tab provenance (surface 6) now has a saved canvas; three additions
- **Scope:** `:feature:downloads` (`DownloadRows.kt`, `DownloadsScreen.kt`, `DownloadsUiState.kt`, `DownloadItem.groupKey` in `:data:downloads`), two strings in every `:feature:downloads` locale, `docs/features/account-switching.md`.
- **Plan said:** the 2026-12-11 entry built surface 6 from the written brief without a canvas; CLAUDE.md sends strong UI changes through Claude Design first.
- **Done instead:** surface 6 now has a saved canvas, mirrored at `design/screens/downloads-multiserver*.html`, and the build follows it with three additions: (1) a series or album group header's subtitle gains a `·`-joined "From <server>" segment where provenance applies, and a foreign row's group key carries its server so two servers' copies of one show or album stay two groups (the signed-in server's keys are unchanged); (2) the Downloaded tab's delete dialog adds one line for a foreign row about downloading it again only while signed in to its server; (3) a held queue row (queued or running, foreign) draws its progress bar in `onSurfaceVariant` and a leading clock icon before a status in `onSurface`, in both queue row layouts.
- **Reason:** the canvas settled what the written brief left open; the key change is the only way two servers can hand out the same heading id without merging.
- **Tests:** none weakened; new `DownloadProvenanceUiTest` and the instrumented `MultiServerDownloadsTest`. New strings follow the earlier provenance precedent: fr/de/es/es-AR/es-MX/it translated, every other locale carries the English text.

## 2026-12-14 — Another server's download keeps its watch state, for the account that downloaded it (supersedes "reports nothing and writes nothing" of 2026-12-11 and "favourite, watched … absent" of 2026-12-14)
- **Scope:** `:data` (`UserDataRepository.writeForDownloadOwner` + nested `UserDataRepository.Write`, `UserDataRepositoryImpl`, new `DownloadOwners`, `OfflineJellyfinRepository.ownedBy` reads, `JellyfinRepository.LocalCopies` KDoc); `:core:database` (`UserDataDao.getDownloadOwnersUserData`, `UserDataSql` holding that statement, the pending drain's and both synced-row deletes); `:player` (`PlaybackReporter` foreign path, `MusicReportTarget`/`MusicQueueEntry`/`MusicStream.ownerServerId` replacing their `foreign` flag); `:feature:detail` (`ItemDetailViewModel` foreign toggles, re-read on return, owner server name; `ItemDetailUiState.offersWatchState`/`ownerServerName`; `foreignActions`; `DeleteDownloadDialog`'s foreign line and its two strings in every locale).
- **Plan said:** the 2026-12-11 entry *Another server's download plays from disk and reports nothing* — "No position, played state or report is written for a foreign play … not into `user_data`, which is keyed to the signed-in account"; the 2026-12-14 entry *Another server's download opens its own detail page…*, item 2 — "favourite, watched … absent". The owner rejected both: a foreign play lost its position, played state and favourite.
- **Done instead:**
  1. **Whose account:** a foreign download's watch state belongs to `(DownloadEntity.serverId, DownloadEntity.userId)`, read from the download row by `(itemId, serverId)` inside the write's own transaction, never from the session. No row, no write (`AppError.NotFound`, logged by the reporter; "couldn't save" on the page). A first write starts from the cached item's `userData` (the owner server's last word), because a pending row is pushed whole and a default row would clear a favourite on that server.
  2. **Playback writes locally for that account, never to any server:** progress ticks, stop and played-at-end go through `UserDataRepository.writeForDownloadOwner` (the same transactional local write own plays use, steps 2–4 skipped): `toBeSynced = true`, nothing published on `changes` (the signed-in account's feed; item ids repeat across servers), nothing pushed, no worker scheduled. `PlaybackReporter` sends no start/progress/stop report and no encoder kill for a foreign source even inside a SyncPlay group (`serverTarget` answers `null`), and a foreign track (`MusicReportTarget.ownerServerId`) writes what an own downloaded track writes. A foreign source that names no owner writes nothing.
  3. **Sync needs no change:** `getPendingSync` is keyed by the active `(serverId, userId)`, so the owner's rows wait through every other account's drains and its 404-abandon (which only clears rows of the identity being drained), and `UserDataSyncTrigger` drains them on the switch to the owner while online, most-recent-wins as for any pending row.
  4. **Detail page:** a foreign page reads each item's owner row over the blob (`UserDataDao.getDownloadOwnersUserData`, joined through the download row), so resume, played and favourite — and Play's start position, and the episode cards of a foreign series or season — follow it. Watched and the heart come back where an own page puts them and write through `writeForDownloadOwner`, patching the page from the write's answer; the page re-reads itself when it comes back to the screen (the player's writes reach it no other way). **Absent on a foreign series or season page** (`offersWatchState`): a container has no download row to name the account. Still absent everywhere: Download (only Remove), keep forever / leaving, similar, SyncPlay, batch selection.
  5. **Delete confirmation:** the detail page's dialog adds "It belongs to <server>, so you can download it again only while signed in there." (unknown name: "another server"), the server name from `DownloadProvenanceRepository`. Translated for fr/de/es/it, English elsewhere, as every earlier multi-server string.
  6. **Edge cases:** *owner account removed but download kept* — writes still go to that identity and wait; account removal, forget-server and "delete downloads too" all delete synced `user_data` only (`DELETE_SYNCED`, `DELETE_SYNCED_OF_ITEMS`), so a pending row is never dropped silently and is pushed if that account signs in again. *Switch to the owner mid-play* — the confirm-and-stop hook stops the play before the session moves, so the stop's final position is written; a late tick is refused by `ReportSessionGuard`, which now opens for foreign plays too. Owner-scoped writes need no guard of their own: the owner is re-read from the download row on every write, so no session change can redirect one. *Download row deleted mid-play* — later writes are refused (no owner to name); a row already written is pending and survives the delete cascade.
  7. Casting a foreign download stays refused (unchanged).
- **Reason:** the owner's decision ("fix the limitation"). Filing the state under the account that downloaded the item is the one owner a download row can prove; holding it local and letting that account's own drain push it keeps the rule that a row only ever reaches the server it was written against.
- **No Claude Design round needed:** the settled canvas (`design/screens/detail-foreign*.html`, `downloads-multiserver-states.html`) already shows the restored circles and the dialog line.
- **Tests:** rewritten to the new behaviour (named because they asserted the old one): `PlaybackReporterTest` (*another server's download reports nothing and writes nothing* → *…writes for the account that downloaded it*), `PlaybackReporterMusicTest` (same), `ItemDetailForeignTest` (*watched, favourite, selection and group actions do nothing at all* → selection and group actions only, plus the new toggle cases), `OfflineOwnedByTest` (*no account's user data* / *no user data joined* / *blob next up* → the downloader's row over the blob, blob as fallback), instrumented `ForeignDetailActionsTest` (Watched present on a film, absent on a season; built through `foreignActions`). New: `DownloadOwnerWriteTest` (owner resolution, refusal, seed from the blob, the transaction, a B row surviving A's drains and 404-abandon then pushed after the switch), `DownloadOwnerUserDataSqlTest` (the join, the drain filter and both deletes on a real SQLite), cases in `MusicStreamResolverTest`. `UserDataRepositoryImplTest` and `StaleUserDataRegressionTest` only gain the constructor argument. No assertion loosened; `config/detekt` and `scripts/pattern-baseline.json` untouched.
- **Review fixes (same day, adversarial review of the merged wave):**
  1. **The drain pushes only what this device changed (schema v17, `user_data.dirtyFields`, auto-migration 16 → 17, `NOT NULL DEFAULT 0`).** The seed above is stale by construction (the owner's synced rows are dropped on every switch away), and `UserDataSyncer` pushed the whole row: a heart tapped after a web watch marked the film unplayed on the owner's server, a position did the same to played and favourite. Every local write now ORs the fields it changed (played; favourite; position — marking watched also counts the position it clears) into the row's mask, reset when the flag is cleared. The drain merges the row's changed fields over the server state it already fetches in `reconcile` (`mergedOver`), sends the dedicated played/favourite endpoints only for changed fields and the full state with the server's values for the rest, then writes those server values back to the row (`UserDataDao.adoptUnchangedFields`, guarded on `updatedAt`). **Own-identity pending rows use it too:** they have the same whole-row push, and the port's device walk saw it bite (a 25 s offline play of an own download was followed on reconnect by unplayed + unfavourite + full state, from a row whose only change was the position). **A pending row written before v17 (mask `0`) keeps the whole-row push**: what else it changed is unknown, and pushing it whole is what it was written to expect. The online immediate push is unchanged (it sends only the operation's own request); a position tick there still asserts the row's played/favourite in `updateItemUserData`, which a row seeded from defaults can get wrong — known, not addressed here.
  2. **The foreign page follows the owner's writes** (`UserDataRepository.downloadOwnerChanges(serverId)`, a second feed on `UserDataEventBus` keyed by server, `distinctUntilChanged` + `flowOn`), collected only on a foreign page. The re-read on return is dropped: the player's final stop write lands after the page is back on screen, so it missed it.
  3. **Now Playing's heart** for another server's track goes through `writeForDownloadOwner`, shows the owner's row (read through `LocalCopies.of(owner)`), and is filed under `owner/itemId`, so the signed-in account's change to an item of the same id never lands on it (both layouts read the same state).
  4. Nits: `offersWatchState` also requires a finished download on a foreign page (after Remove the page offered toggles that could only fail); the overlay-heart gate is a function (`overlaysFavorite(layout)`) pinned per layout; the late-tick reporter test now stops first and checks the stop's write — which showed a stop *forgot* the identity an item opened under, so a stray tick after it passed the guard under the next account: `ReportSessionGuard` now keeps it until the item is started again (own and foreign plays alike; `closed()` removed); the `UserDataRepository` KDoc no longer claims every write is published on `changes`; the detail dialog joins the foreign line with one newline, as the Downloads tab does.
  - **Tests:** new `UserDataSyncerTest` cases (position-only and favourite-only own rows, a legacy row still whole), `DownloadOwnerWriteTest` (heart after a web watch leaves it watched; position leaves played and favourite to the server; the owner feed), `UserDataRepositoryImplTest` (mask per write, accumulation, legacy row), `DownloadOwnerUserDataSqlTest` (clearing resets the mask, a newer write keeps it), `SchemaMigrationTest` (v16 → v17), `NowPlayingViewModelTest` (three foreign cases), `ItemDetailForeignTest` (owner feed, overlay gate, removed download). Rewritten: `ItemDetailForeignTest`'s *coming back re-reads* became *a write landing after the page loaded reaches it without a reload*; instrumented `ForeignDetailActionsTest`'s queued case now expects no Watched. The fixtures (`ItemDetailViewModelFixture`, `NowPlayingViewModelTest`) gain the new collaborators only. No assertion loosened; ratchet and detekt config untouched (one targeted `@Suppress("LongParameterList")` on `adoptUnchangedFields`).
- **Second review round (same day, focused re-review of the fixes):**
  1. **A play's identity is recorded where the session commits to it, not when its start report runs.** With `closed()` gone, an item's guard entry outlived its play, so a start that had not yet run left the *previous* play's identity in place: `enterFeature` launched `reportStart`, which waits behind an intro's close (`introCloses`) before it recorded anything, and a screen released in that window had its detached stop judged against the older play — refused, so no server stop, no encoder kill, no position. `PlaybackReporter.sessionOpened(itemId)` now records it synchronously at every commit point — `PlayerViewModel.publish` (the film, or the first intro), the next intro, `enterFeature`, and the music controller's `markSessionOpen` (the sibling: `onPlayer` suspends between it and the start) — before anything is launched or suspends. The start reports no longer record anything; they are refused like any other report once that session is no longer current (a start still waiting behind an intro's close when a switch lands is never sent). A stray tick after a stop is still refused under the next account: the entry still outlives the stop.
  2. `adoptUnchangedFields`'s statement moves to `UserDataSql.ADOPT_UNCHANGED_FIELDS`, so its `updatedAt` guard runs on the real-SQLite harness; the syncer announces the write-back only when a row was written.
  3. **An online push settles only what it sent.** A single-field push (heart, watched, position) used to clear the whole row, flag and mask, so fields an earlier offline session left owed (played, position) were dropped before the drain could push them. Now a push that leaves fields unsent narrows the row to them (`UserDataDao.keepPendingFields`, guarded on `updatedAt`), keeps it pending and schedules the drain; a row with nothing else owed is cleared as before. A row pending since before v17 (mask `0`) owes an unknown set and stays pending whole for the drain, where it used to be declared synced.
  - **Tests:** `PlaybackReporterIntroTest` (a film released while its start waits behind an intro's stop is still stopped, encoder killed and position written, after a switch; a waiting start is never sent after a switch), `PlayerViewModelIntroTest` (each playlist item opened before its start is handed over), `MusicPlaybackControllerTest` (a track opened before the player is handed anything), `DownloadOwnerUserDataSqlTest` (the write-back and the narrowing never touch a newer write), `UserDataSyncerTest` (the write-back is announced only when written), `UserDataRepositoryImplTest` and `DownloadOwnerWriteTest` (an online heart leaves an offline watch pending and the drain still sends it). The reporter tests that exercise the guard now open the play through `sessionOpened` as the callers do; no assertion loosened. The music test mocks stub `sessionOpened`.
- **Third review round (same day, focused re-review of the second):**
  1. **The played state and the position are weighed by when this device wrote them** (`UserDataEntity.playStateChangedAt`, schema v18), not by the row's `updatedAt`, which a heart moves too — see the amended *Most-recent-wins per field* entry below.
  2. **One push at a time** (`UserDataSyncLock`, a process-wide mutex in `:data`, shared through the graph). An online write's push and settle take it, its session check included; the drain takes it per row, reads the row again under it, then fetches, pushes and settles. Interleaved, the drain's full state — merged over a server state fetched before an online heart — landed after `markFavoriteItem` and reset it, and the heart's settle had already marked the favourite sent, so the next drain adopted `isFavorite = false` locally too. Local writes do not take the lock. And since `enqueue()` is `KEEP` (a no-op while the drain runs), the drain now loops: after a pass it looks again for pending rows it has not visited at their current `updatedAt`, up to three passes, and leaves anything still arriving to a retry.
  3. **A push settles each field it sent by value, not by `updatedAt`** (`UserDataDao.settlePushedFields` replaces `keepPendingFields`, and replaces `clearPendingSync` on every masked row, online push and drain alike): a sent field leaves the mask while the row still holds the value sent, so a heart landing during a watched push no longer keeps watched owed (the drain sent `markPlayedItem` a second time, a second play on the server), while a later write of a sent field keeps that field owed. Pre-v17 rows keep `clearPendingSync`.
  4. Docs: the most-recent-wins tables in `user-data.md` and `offline-playback.md` follow the per-field rule; `user-data.md` describes the online branch's settle instead of "untouched, byte for byte".
  - **Tests:** `DownloadOwnerUserDataSqlTest` (the settle on real SQLite: a field sent leaves the mask, a fully sent row clears, another field's later write does not keep a sent one owed, a sent field's later write keeps only it, a pre-v17 row is untouched — replacing the `keepPendingFields` case with the statement it tested), `DownloadOwnerWriteTest` (an online heart landing while the drain pushes the row: the drain's full state goes first and the heart after it, and the heart survives on both sides; watched and a heart pushed back to back send watched once), `UserDataSyncerTest` (a row the drain finds settled under the lock is left alone; a row that became pending during the drain is drained in the same run), `PlaybackReporterIntroTest` and `PlaybackReporterMusicTest` (an intro's and a track's start refused once another account is current, and sent while it is not). `UserDataRepositoryImplTest` and the masked `UserDataSyncerTest` cases verify the settle where they verified `clearPendingSync` (the "nothing settled" checks now cover both statements); the syncer test's fixture answers the drain's read-back with the listed rows; `StaleUserDataRegressionTest`'s DAO stub implements the settle. `UserDataSyncerTest` outgrew detekt's `LargeClass`: its per-field and pass cases moved unchanged to `UserDataSyncerFieldsTest`, both over a shared `UserDataSyncerFixture`. No assertion loosened; `config/detekt` and the pattern baseline untouched (one targeted `@Suppress("LongParameterList")` on `UserDataSyncer`'s constructor, as `UserDataRepositoryImpl`'s has).
- **Fourth review round (same day):** the third round's settle by value could not tell a field untouched since its push from one changed and changed back (a heart, an unheart, a heart again, the first push still out): the first push's settle saw the heart, cleared the row, the queued unheart reached the server, and a failed or cancelled third push left the server unfavourited, the row synced and the last tap lost at the next browse refresh. The same held for watched/unwatched/watched and for the drain's settle with online writes queued behind it. The *value* claim in `settlePushedFields`' KDoc and in `user-data.md` is corrected.
  1. **Settled by write stamp, not by value.** `user_data.playedChangedAt` and `favoriteChangedAt` join `playStateChangedAt`, each set only by writes of its field; the position is settled on `playStateChangedAt`, the stamp the drain already weighs. `settlePushedFields` takes the pushed snapshot's three stamps and clears a sent field's bit only while that field's stamp `IS` the snapshot's (two nulls match, a row from before the stamps), clearing the flag at mask 0. A later write of another field moves only that field's stamp, so a sent field is still settled (the round-3 property: watched is not sent twice). Played has its own stamp rather than sharing `playStateChangedAt` so a position tick during a watched push does not keep watched owed and send `markPlayedItem` twice.
  2. **Schema v19** (`AutoMigration(18 → 19)`, both columns nullable, no default), not folded into v18: v18 is merged (`c2ea3614`) and a debug build carrying it may already be installed on the test device, where a v18 whose schema changed under it fails Room's identity check on open.
  3. **A queued push sends the row's current value** (recommended by the review, taken): under the lock the online path reads the row again (`UserDataDao.getPendingRow`, the row only while it is still pending — a read of its own, outside the local write's transaction, so the transaction test's pin on every `getUserData` stays as it was), and when a field it is about to send has been written since its snapshot, it sends the row as it is and settles against that newer write. So the unheart in the scenario is never sent — the second push sends the heart — and the last tap reaches the server even when the third push fails. It costs one indexed read per online push, already under the lock. Without it the intermediate value goes out and convergence waits on the last push or the drain.
  4. The online settle reads the row after settling and schedules the drain whenever it is still pending (it used to decide from the snapshot's mask, which cannot see a field written again since), so a push cancelled while waiting on the lock leaves a pending row the drain picks up.
  - **Tests:** `DownloadOwnerUserDataSqlTest` (on real SQLite: heart/unheart/heart and watched/unwatched/watched keep the field owed though it is back to the value sent; another field's later write still settles a sent one; a row from before the stamps settles on its missing stamps; the round-3 cases rewritten to stamps), `DownloadOwnerWriteTest` (the three taps with the third push failing: the unheart is never sent and the heart ends on the server; the same taps with the later pushes cancelled while waiting on the lock: the row stays owed for the favourite, the drain is scheduled, and the drain sends the heart), `SchemaMigrationTest` (v18 → v19). The `UserDataRepositoryImplTest` and `UserDataSyncerFieldsTest` settle verifications now name the stamps instead of the values; `DownloadOwnerWriteTest`'s and `StaleUserDataRegressionTest`'s DAO fakes settle by stamp. No assertion loosened; `config/detekt` and the pattern baseline untouched.

## 2026-12-14 — Most-recent-wins per field: a favourite the row changed is always pushed, and the played state and position are weighed by when this device wrote them (amended the same day)
- **Scope:** `UserDataSyncer.reconcile` (`:data`); `UserDataEntity.playStateChangedAt` (`:core:database`, schema v18, auto-migration 17 → 18, nullable, no default); `UserDataRepositoryImpl.storeLocally` stamps it.
- **Plan said:** PLAN.md, data layer — "Sync conflict: **most-recent-wins** — worker fetches server userData, compares `lastPlayedDate` vs local `updatedAt`, pushes only if local is newer, otherwise adopts server value and clears flag": one decision for the whole row, on the row's `updatedAt`.
- **Done instead:** for a row that records what it changed (`dirtyFields`), each changed field is decided on its own. A favourite is pushed whatever the server's `lastPlayedDate` says. The played state and the position are pushed only when this device wrote them (`playStateChangedAt`, stamped by every played or position write — own, owner and online alike — and by nothing else) after the server's `lastPlayedDate`; at or before it (a tie goes to the server) they are adopted. Fields the row did not change are adopted. When nothing it changed wins, the server's state is adopted whole; otherwise the winning fields go through the merged push, the server's values for the rest are written back, and the row is settled on everything it owed. A masked row with no stamp (written under v17) falls back to its `updatedAt`; a row written before the mask existed (`dirtyFields = 0`) is decided whole on `updatedAt`, exactly as the plan says.
- **Amended (third review round):** the first version of this entry weighed the played state and the position against the row's `updatedAt`, which every write moves, a heart included: a heart tapped after a newer play on the web made this device's older position look newer, and the drain pushed it back over the web's (an offline 30 min, the web's 90 min, then a heart → the server back at 30). The local `lastPlayedDate` could not stand in for the stamp: marking unwatched leaves it alone, and a seed copies it from the server.
- **Reason:** `lastPlayedDate` stamps playing, never favouriting, so it says nothing about which favourite is more recent; and only the instant this device last wrote the play state says anything about which play state is. Decided whole on `updatedAt`, a heart tapped offline (or on another server's download, whose row waits until the owner signs in) was dropped whenever the item was played anywhere else first, and a heart tapped after such a play resurrected the older position.
- **Tests:** `UserDataSyncerTest` (a favourite-only row against a newer server: favourite pushed, played and position adopted; a row that also changed played: played and position adopted, favourite pushed; a position-only row against a newer server: adopted, nothing pushed; a heart after the server's newer play pushes the heart, never the older position; a play written at the server's very instant goes to the server, the heart still pushed; a play written after the server's is pushed though a heart moved the row since), `DownloadOwnerWriteTest` (a heart tapped for the owner survives the owner playing the item elsewhere; an online and an offline heart after a newer web play leave the web's position on the server), `UserDataRepositoryImplTest` (which writes stamp it), `SchemaMigrationTest` (v17 → v18). Existing whole-row cases (legacy rows: *a server change newer than the local one is adopted*, *a tie goes to the server*) are unchanged.

## 2026-12-14 — One sender for user data: a write stores and signals, `UserDataSyncer` is the only code that sends (supersedes the online-push parts of the review rounds above)
- **Scope:** `:data` (`UserDataRepositoryImpl` loses its push path; `UserDataSyncer` becomes the `@Singleton` sender with `requestSync`; `UserDataPush`; `UserDataMapper`'s `ServerUserData`); `:core:database` (`UserDataDao.settleSent` / `UserDataSql.SETTLE_SENT` replace `settlePushedFields`, `adoptUnchangedFields` and `getPendingRow`). No schema change: v19's stamps are kept.
- **Plan said:** PLAN.md, data layer — "`UserDataRepositoryImpl` — local-first always: upsert Room (`toBeSynced=true`) → emit on `UserDataEventBus` → if online push `itemsApi.updateItemUserData(...)`, clear flag on success; else/on failure enqueue `UserDataSyncWorker`": two senders, the write's own push and the worker's drain.
- **Done instead:**
  1. **A write never talks to a server.** It stores the row local-first in one transaction (values, `dirtyFields`, the field's write stamp, `toBeSynced`), publishes on the feed as before, then calls `UserDataSyncer.requestSync(writtenFor = owner)`. Removed: `pushToServer`, `pushAsOwner`, `latest()`, `settlePushed`, `UserDataSyncLock`, `UserDataDao.getPendingRow`, `settlePushedFields` + `SETTLE_PUSHED_FIELDS`, `adoptUnchangedFields` + `ADOPT_UNCHANGED_FIELDS`, `wroteSince`, the drain's passes (`MAX_PASSES`, the visited set); `pushPlayedState`/`pushFavoriteState`/`pushFullState` are private to `pushUserData`; the repository drops its `ApiClient`, `SessionGate`, scheduler and connectivity collaborators.
  2. **One sender.** `UserDataSyncer` holds one `Mutex` around `sync(identity)`. `requestSync` (online only) launches a run on the `@ApplicationScope` scope with the injected IO dispatcher, or flags the running one to go once more: a burst of writes is one run plus at most one more. `UserDataSyncWorker` keeps calling `sync`, so worker and in-app runs never send together. A run that ends `RETRY` or `IDENTITY_CHANGED` schedules the worker (`KEEP`, backoff); so does a write for an account the client is not carrying (session not restored yet, or another account), as the old push did, since the worker waits for its session.
  3. **Per row, under the mutex:** read the row as it is now, fetch the server's state (rule 4), decide per field — favourite pushed whenever dirty; played by `playedChangedAt` and position by `playStateChangedAt` (each falling back to the next stamp, then `updatedAt`) against the server's `lastPlayedDate`, a tie to the server; clean fields take the server's — push the current values merged over the server's, then settle in **one statement**, `SETTLE_SENT`: per field, if its stamp still `IS` the one read, its bit leaves the mask, and a field the server won (or the row never changed) gets the server's value, `lastPlayedDate` travelling with the play state; the flag clears at mask `0`. A field whose stamp moved keeps its newer value and stays owed for the next run. A row with nothing winning sends nothing and goes through the same settle (it used to be an unconditional upsert). Legacy rows (mask `0`, pre-v17) keep whole-row behaviour: adopt by upsert or push whole and `clearPendingSync`; `SETTLE_SENT` refuses them (`dirtyFields != 0`).
  4. **Request volume.** The server's state is fetched per row, except for a row that owes its **position alone** whose `playStateChangedAt` is after the last `lastPlayedDate` this sender saw on, or left on, the server for that item, this process (a 32-entry LRU keyed by full identity and item, touched under the mutex only). That row is pushed as it stands (`Success(null)`: nothing merged, nothing taken back). Justification: such a row cannot lose most-recent-wins to anything the sender has seen, and its other fields are the values the previous run settled from the server — so steady-state playback costs one request per five-second tick, as it always did, with the same blind spot the old immediate push had (another client's change since the last run) and no wider. The first tick of a play, any row owing more than its position, and a tick written no later than a play seen on the server fetch. Cost accepted: a heart or a watched toggle online is now fetch + endpoint + full state (was the endpoint alone).
  5. **Failures.** Any non-`404` failure — IO, timeout, `5xx`, anything else `runCatchingApi` maps — **stops the run** with the row untouched (it used to continue to the next row), and the worker retries with backoff. A `404` abandons the row, only for the identity the client is signed in as: the session is re-checked under the mutex before every request and before acting on its answer. `CancellationException` propagates (`runCatchingApi` rethrows it; the mutex is released). A Room failure during an in-app run (`SQLiteException`) leaves the rows to the worker, which already retries on any throwable. Only the active identity's rows are listed; a download owner's rows wait for that account.
  6. **(a), (b) and (c) close by construction.** (a) There is no write-back guarded on `updatedAt` any more: the settle writes a server-won field by that field's own stamp, in the same statement that clears its bit, so another field's write cannot skip the write-back while the bit clears. (b) There is no second request to swap a newer row into: the request is built from the row read under the mutex, and the settle compares against that read, so a tick landing while `markPlayedItem` is out moves `playStateChangedAt`, keeps the position owed and is sent by the next run. (c) There is no queued snapshot: a run reads the current pending rows when it gets the mutex, so a signal for a row a drain has since settled sends nothing.
- **Supersedes:** in the *Another server's download keeps its watch state* entry above, the online-push parts of the review rounds — second round item 3 (`keepPendingFields`, the online push settling only what it sent), third round item 2 (`UserDataSyncLock`, the drain's passes) and the online half of item 3, fourth round items 3 (`getPendingRow`, a queued push re-reading its row) and 4 (the online settle's reschedule). The drain's per-field rule, the mask, the stamps (v18, v19) and settling by stamp stand; in the *Most-recent-wins per field* entry, the played state is now weighed by its own stamp (`playedChangedAt`) rather than the shared `playStateChangedAt`.
- **Reason:** the user's decision after round five confirmed three more races, all from two concurrent senders (the online push and the drain) each settling what the other might have changed. One sender reading the current row and settling per field by stamp in one statement removes the interleavings instead of guarding each one.
- **Tests:** new `UserDataSenderScenarioTest` over a stateful fake server (`UserDataSenderHarness`, shared with `DownloadOwnerWriteTest`): the 30/90-min heart online and offline, the tie, drain/tap interleaving, watched-then-heart sends `markPlayedItem` once, A→B→A for favourite and for played with the last push failing and with it cancelled, (a), (b), (c), ten ticks cost one fetch and ten pushes, ticks older than a seen play are checked and never pushed blind, a tick on a row also owing a heart fetches; `UserDataSyncerTest` (an unreachable server and a `503` each stop the run before the next row's request); `UserDataSyncerFieldsTest` (an in-app run the store fails leaves the rows to the worker); `DownloadOwnerUserDataSqlTest` on real SQLite for `SETTLE_SENT` (clears unwritten owed fields, a field written during the round trip stays owed with its value, a field first written then stays owed, A→B→A for favourite and played, server values land only on unwritten fields with `lastPlayedDate` following the position's stamp, a pushed field keeps its value, missing stamps match, a pre-mask row untouched). Rewritten, named because they asserted the two-sender behaviour: `UserDataRepositoryImplTest` keeps the write half against a stub sender (*writes Room with the pending flag before it touches the server* → *…, then publishes, then signals the sender*; *a failed local write … publishes nothing* checks no signal instead of no `markPlayedItem`), and its push tests move to `UserDataSenderTest` with the same names and assertions except: *clears the pending flag…* and *a write while online still pushes* assert the settled row instead of a `settlePushedFields` call; *keeps the pending flag…* asserts the row still owes played and position instead of no `settlePushedFields`; *an online heart on a row still owing an offline watch settles the heart alone* → *…sends the watch with it, once each*; *an online write on a row pending since before the mask leaves it pending whole for the drain* → *…is sent whole*; the mark-watched race's push assertion moves to *…not reverted by it, here or on the server*; *marking unwatched*, *unfavouriting* and *recording a position* seed a server state matching their row, which the sender now fetches; the two session-switch tests switch inside the endpoint instead of `returnsMany`; *a cancelled pending-flag clear propagates…* → `UserDataSyncerFieldsTest` *a cancelled settle propagates…*. From `DownloadOwnerWriteTest`: *an online heart landing while the drain pushes…* now also sees the heart's own full state after the heart (`["full state, favourite=false", "heart", "full state, favourite=true"]`); *watched and a heart pushed back to back…* → *…tapped while it is out…*; the three-tap cases fail or cancel the second push, the last one a burst makes, and cancel the sender's scope rather than the tapping screen's job, since a write no longer pushes. `UserDataSyncerFieldsTest` verifies exact `settleSent` arguments plus the stored row where it verified `adoptUnchangedFields`/`settlePushedFields`/`upsert`; *a row that became pending while the drain ran is drained in the same run* → *…is sent by the run its write asked for*. `UserDataSyncerTest`'s *one unreachable row does not hold back the others* is renamed *a row sent before an unreachable one stays sent* (assertions unchanged). `StaleUserDataRegressionTest` builds its repository with a real sender over the same store (assertions unchanged, plus the favourite row ends settled). No assertion loosened.
- **Review fixes (after the single-sender review):** this entry's rule 4 ("no wider" blind spot), rule 5 (every failure stops the run) and its closing "No assertion loosened" were wrong; corrected here.
  1. **Classify failures.** Transport failures (`AppError.Network`: IO, timeout, refused connection; `ServerResolution`; `Storage`) and a `401` (the session itself refused) stop the run, every row kept, and the worker retries with backoff. An error the server answers about one item — a `5xx`, a `400` for its DTO, a `403` for an item the account may not see, anything `Unknown` — counts against that row and the run goes on to the rows behind it, ending `RETRY`. Schema **v20** (auto-migration) adds `user_data.syncFailures` (`NOT NULL DEFAULT 0`) and `syncRetryAfter`; `UserDataSql.RECORD_SYNC_FAILURE` increments the count, guarded on the `updatedAt` read (a row written since is not blamed), and sets `syncRetryAfter = now + 6 h` when the count reaches **3**. Runs leave a row whose retry time is ahead (logged as a warning, never dropped: it stays pending and on screen); any local write and any settle (`SETTLE_SENT`, `CLEAR_PENDING`) reset both columns. **Cadence:** three attempts at the worker's backoff, then every six hours or at once when the user writes the item again. Reason: three runs separates a transient server hiccup from a refusal the server will keep giving; six hours keeps a poison row from costing a request on every five-second tick of playback while still retrying a server-side fix the same day; a new write is the user asking again, so it earns an immediate try. A resting row is retried by the first run after its time, which any write, connectivity edge or app start triggers.
  2. **Fetch-skip rule, replaced.** The 32-entry LRU of seen plays is gone (it reflected the pre-outage state, so a position written offline could be pushed blind over a later play elsewhere). A row skips the fetch only when its mask is non-zero, `syncFailures == 0`, and every owed field's stamp is strictly after the start of the sender's current uninterrupted online stretch (`OnlineStretch`): the stretch starts at the first `ONLINE` a process sees and on every `OFFLINE → ONLINE` edge, starts again when a run is for another identity than the stretch's last run, and on any transport failure; offline there is none. An unfetched row sends only what it owes, through its own endpoints (`pushUserData(..., fullState = false)`): a heart is `markFavoriteItem` alone, a watched tap `markPlayedItem` alone, a position the full state built from the row. So steady ticks cost one request each, a heart or watched tap online one request, a 40-item batch 40; a fetched row still sends the merged full state.
  3. **Synced signal.** A run publishes one `UserDataEventBus.Synced(serverId, userId, playedItemIds, positionItemIds)` on `UserDataEventBus.synced` when it settled (pushed or adopted) rows owing a played state or a position. `HomeViewModel` patches on `changes` as before but queues its debounced membership refresh on `synced` with non-empty `playedItemIds` instead of on a local played change: the rows are fetched once the server holds the change. Home is the only surface with that debounce (grepped).
  4. **MaxResumePct.** An own online play whose stop report the server accepted stores its position through the new `UserDataRepository.setReportedPosition`: the value and `playStateChangedAt` move, the feed publishes, the POSITION bit leaves the owed mask (a legacy whole-row pending row stays as it is), and no sender run is requested; the next fetch adopts the server's state, played-and-cleared past the threshold. A failed stop report, an offline or local play, and a download owner's play keep `setPosition` / `writeForDownloadOwner`. Applied to `reportStop` and its sibling `reportMusicStop`; `runReport` now returns whether the report went through. Chosen over mirroring the server's rule because the threshold is a server setting the client cannot read reliably. Not changed: an ended play still records `Played(true)` after its stop report.
  5. **Tests.** Restored: *an online heart leaves an offline watch pending, and the drain still sends the watch* (deleted from `DownloadOwnerWriteTest` in this entry's change without being named) as its single-sender equivalent in `UserDataSenderScenarioTest`, *an online heart leaves an offline watch pending when its run fails, and the drain still sends the watch*. Rewritten, named: `UserDataSyncerTest` *a server error stops the pass like a transport failure, the row kept* is deleted because the review reverses its rule; `UserDataSyncerFailureTest` *a server error on one row goes on to the rows behind it, and the run is retried* replaces it, with *a row the server always refuses never stops the rows behind it, and is left alone after three runs*, *…tried again once its retry time has passed*, the `403` / `401` / transport / refused-push cases. `UserDataSenderScenarioTest` *ticks older than a play the sender saw on the server are checked against it, never pushed blind* is deleted with the LRU it tested, replaced by *a tick written offline is checked against the server, and a later play elsewhere keeps its position* (the 30/90-min variant) and *a tick written before the server went unreachable is checked…*; the drain/tap interleaving now expects `["full state, favourite=false", "heart"]` (the unfetched heart no longer sends a full state). New: *an online heart or watched tap is sent through its own endpoint alone, with no fetch*, the 40-item batch announcement, the synced-position and offline-silence cases, the MaxResumePct pair; `HomeViewModelTest`'s refresh tests emit the synced signal after the local change (their assertions unchanged) and gain *a watched toggle the server does not hold yet refetches nothing*, *a batch marked watched refreshes the rows once, after the server holds it*, *a position the server holds refetches nothing*; the reporter tests that verified `setPosition` after an accepted stop verify `setReportedPosition` (and no `setPosition`), and the failed-report tests also verify no `setReportedPosition`; `UserDataRepositoryImplTest` covers `setReportedPosition` and the write's reset; `DownloadOwnerUserDataSqlTest` covers `RECORD_SYNC_FAILURE` and the resets on real SQLite; `SchemaMigrationTest` pins v19→v20.
  6. **Round 7.** Corrects items 1–3 above where the second review found them wrong.
     - **An unfetched row never sends a field it does not owe.** Item 2's unfetched position still went out as `pushFullState`, built from the row's unchecked played/favourite (listing snapshots, download seeds, defaults), so a first tick could undo a heart or watched mark made elsewhere. It now goes out as `UpdateUserItemDataDto(playbackPositionTicks, lastPlayedDate)` alone (`pushPosition`); a fetched row keeps the merged full state. Checked against stock server source: `Emby.Server.Implementations/Library/UserDataManager.cs`, `SaveUserData(User, BaseItem, UpdateUserItemDataDto, UserDataSaveReason)`, applies each field only under `HasValue` — lines 96–134 at tag `v10.11.11-jb.7` (10.11, this branch's target) and lines 112–156 at `v12.4-jb.5` (12.4, the port's target); blame puts those lines in upstream commits from 2023 (`07db2025a1`, `2a25c5a2e3`, `c4013d2e10`, `2f306358c0`), not the fork. `Jellyfin.Api/Controllers/ItemsController.cs` `UpdateItemUserData` passes the body straight to it (12.4 line 1155; 10.11 line 1050), and `MediaBrowser.Model/Dto/UpdateUserItemDataDto.cs` declares every field nullable. SDK 1.8.12's `ApiSerializer` builds its `Json` with `explicitNulls = false`, so unset fields are left out of the body, pinned by `UserDataPushBodyTest`. Stock-compatible on both lines; no fork route involved. Test: *a first tick never sends the favourite or played state it did not change*.
     - **Classification table.** Stop the run, count nothing: transport (`Network`, `ServerResolution`, `Storage`), `401`, `502`/`503`/`504` (the statuses `DelegatingJellyfinRepository.isTransportFailure` already reads as the server not being there: a proxy in front of a restarting server), and `408`/`429` by this sender's own choice (a timed-out or throttled request says nothing about its item; corrected in round 8: this line first said `isTransportFailure` lists them). Per row: any other status and `Unknown`. `404`: abandon. **`403`:** counted against its row only once another row of the same run went through. Two `403`s before any success stop the run with nothing counted, and refused rows go to the back of this process's later runs (an in-memory set under the mutex), so the next run can tell. Reason: a `403` is either a parental/policy refusal of one item (must not block the queue, round 6's finding) or a session no longer allowed anything (must not park every row). A run that gets past a row tells the two apart, and two `403`s in a row cap the cost at two requests per run. **Rest rule:** three counted runs in a row whose first is at least **30 minutes** old (v21 auto-migration adds `syncFailingSince`; `RECORD_SYNC_FAILURE` takes `now` and `spanStartedBy`), then six hours or the next write. A write, `SETTLE_SENT` or `CLEAR_PENDING` clears all three columns, so tick-driven runs cannot burn the budget in seconds. Tests: *a gateway or overload status stops the run…* (5 statuses), *refusals crowded into a few seconds never rest the row*, *…rests after half an hour*, *two 403s before any row goes through…*, *a minute of 502s during playback parks nothing, and the heart goes out once the server is back*, plus the SQL cases.
     - **The stretch is per active session.** `OnlineStretch` now records the identity it began for and starts again on every online edge and on every change of `SessionRepository.sessionState`'s identity (generation included), observed by the sender, not only when a run happens. `covers(identity, stamps)` is false for any identity but the stretch's own. A download owner's write for B while A is active is therefore stamped before B's stretch and is fetched after the switch. Test: *a row written for the owner while another account was active is checked against its server after a switch*; `OnlineStretchTest` rewritten for the new API (`restartUnlessFor`/claiming removed).
     - **Home.** Restores the old `previous == null` branch: a synced position or played state of an item no row shows queues the debounced refresh, once per item until the next full load (so a film that stays out of *Continue watching* does not turn into a poll). Tests: *the first position the server holds for an item no row shows brings it into the rows, once*, *positions of an item the refreshed rows still leave out do not turn into a poll*. *a position the server holds refetches nothing* is renamed *…on an item a row shows refetches nothing* and now seeds that item in *Continue watching*: its old setup showed no rows, which the restored rule refreshes for.
     - **Test changes, named:** `UserDataSyncerFailureTest` *a server error on one row goes on…* now uses `500` (its `503` stops the run now); *…left alone after three runs* is renamed *…rests after half an hour*, its runs 20 minutes apart; *a 403 for an item the account may not see counts against that row alone* is renamed *a 403 counts against its row once another row of the run goes through* (assertions unchanged); the `DownloadOwnerUserDataSqlTest` failure cases pass a time and the window, and assert `syncFailingSince`.
  7. **Round 8.**
     - **A write starts the streak afresh, all three columns.** `storeLocally` reset `syncFailures` and `syncRetryAfter` but not `syncFailingSince`, and so did the `setReportedPosition` path (it goes through the same copy). `RECORD_SYNC_FAILURE`'s `COALESCE(syncFailingSince, :now)` then kept an older streak's start, and a fresh write could rest after about 90 s of `500`s. Every local write now clears all three. The harness's fake `upsert` stores what the real write path computes, so the scenario tests exercise the real reset: *a write starts a refused row's streak afresh, so an old streak never rests it in seconds* (an old streak, a write, three quick refusals, no rest) and *a position a stop report carried starts the streak afresh too*. `UserDataRepositoryImplTest` *a write starts the row's failure count afresh* also asserts `syncFailingSince`.
     - **A lone `403` is proven, not left uncounted forever.** A run that ends with `403`s no accepted row vouched for asks `GET /Users/Me` once (`apiClient.userApi.getCurrentUser()`). That covers a lone `403` row, or the two in a row that end a run. Chosen because it is the stock, token-scoped call this repo already uses to validate a session (`SessionRepository` via `JellyfinApiFacade.getCurrentUserWith`, `LanguagesStockApi`), it is cheap, and it answers `401` for a revoked token. It goes through the sender's own `requestAs`, so an identity switch voids it. Accepted: the refusals count and follow the window/rest rule. `401`/transport/gateway: nothing counts, and the stretch restarts. Any other refusal (a `403` on `/Users/Me` itself, a `500`): nothing counts. The run ends `RETRY` either way. Tests: *a lone 403 row is counted once the session proves allowed, and rests after the window*, *a lone 403 whose session check is refused counts nothing and stops the run*, *two 403s before any row goes through, the session still allowed, count against their rows*, *a 403 vouched for by an accepted row needs no session check*. *two 403s before any row goes through end the run with nothing counted, and go last next time* is renamed *…, the session itself refused, count nothing and go last next time*: its session check is stubbed to answer `403`, since with the session proven the two rows now count.
     - **KEEP no longer swallows a reconnect's drain.** The worker's unique work used `ExistingWorkPolicy.KEEP` for every enqueue. A worker parked in exponential backoff (30 s doubling, up to WorkManager's 5 h cap) after an outage made the trigger's app-start, back-online and account-switch enqueues no-ops, and rows written offline waited out the backoff. Rows resting would have ended that only for the refused rows, not for a backoff built by transport failures, so the rest rule does not cover it. `UserDataSyncTrigger` now calls `UserDataSyncScheduler.enqueueReplacingParked()`. It reads the unique work's state (`getWorkInfosForUniqueWorkFlow(...).first()`) and uses `REPLACE` unless a drain is `RUNNING`, which is kept (replacing it would cancel it mid-request). The first version of this line said a running drain "lists the pending rows itself"; that is false after a switch (the running drain is the old account's) and after a reconnect (its failing attempt predates it). Round 9 corrects it with the hand-over below. The sender's own after-failure enqueue keeps `KEEP`, so a burst of failed writes still does not push the one scheduled run further out. A read failure falls back to `REPLACE`; replacing a run that started in between only cancels it, leaving its rows owed. Tests: `UserDataSyncSchedulerPolicyTest` (parked or blocked → `REPLACE`, running → `KEEP`, none or finished → `REPLACE`). `UserDataSyncTriggerTest` verifies `enqueueReplacingParked()` where it verified `enqueue()` (15 assertions, counts unchanged), and *coming back online with pending rows schedules a drain* also asserts the KEEP path is never used. No WorkManager-level test: `work-testing` is not a dependency here.
     - **Test layout.** `UserDataSenderScenarioTest` outgrew detekt's `LargeClass`, so its last three sections (*what an unfetched push may carry*, *the server not there for a while*, *a stop the server already applied*) moved unchanged into `UserDataSenderLimitsScenarioTest` on the same harness.
     - **Home** checks only the resume rows (video and audio) for "not shown yet", as documented: an item shown in *Latest* or *Next up* alone now joins *Continue watching* after its first synced position. The once-per-item bound is kept. Test: *the first position the server holds for an item only Latest shows brings it into Continue watching* (three synced positions, one refresh).
  8. **Round 9.**
     - **A switch or reconnect during a running drain inherits no backoff.** I chose the hand-over over draining the new identity inside the same worker run: one rule covers both the switch and the reconnect, and the worker stays a short mapping. `UserDataSyncWorker` maps its outcome through `workDecision(followUpRequested)`. `IDENTITY_CHANGED` now returns `Result.success()` and appends a fresh drain (`UserDataSyncScheduler.enqueueAfterCurrent()`, `APPEND_OR_REPLACE`, which starts once the caller has succeeded; `REPLACE` would cancel the caller). It never returns `Result.retry()`, so the account now signed in starts with no backoff. For reconnect-while-running, `enqueueReplacingParked()` keeps a `RUNNING` drain but sets an in-process `DrainFollowUp` flag. The worker takes the flag when its drain ends: on `RETRY` it hands over (success plus a fresh drain) instead of retrying with its backoff, and on `DRAINED` it still appends a fresh drain, in case the reconnect made rows sendable after its listing. Bounded: one flag, taken once, buys one fresh drain per trigger event; a fresh drain that fails again backs off from 30 s. The flag is in-process memory; a process death drops it, and the app-start trigger then drains anyway. `UserDataSyncWorkResultTest` *a drain stopped by a session switch parks like a missing session, never reporting success* asserted the old `Result.retry()`. It is rewritten as *a drain stopped by a session switch hands over to a fresh drain, inheriting no backoff*, because the review showed that retry is the bug. The test file now also has the follow-up cases (*a failed drain a reconnect asked again for hands over to a fresh drain instead of backing off*, *a drain asked for again while it ran still gets the fresh one after it*). `UserDataSyncSchedulerPolicyTest` asserts that a running drain is kept and flagged, and that parked or finished drains leave no flag. There is still no WorkManager-level test (`work-testing` is not a dependency).
     - **The session check's guarantees are tested** (`UserDataSessionCheckTest`). A `401`, `502` or transport failure on `GET /Users/Me` restarts the online stretch: a heart written inside the old stretch is fetched on the next run. The control is a `200`, after which the same heart goes out unfetched. A switch during the check voids it: a `200` answered while another account became current counts nothing. A refused check stops the run before a third, healthy row, which stays owed.
  9. **Round 10.** Supersedes the scheduling mechanics of Round 8 (*KEEP no longer swallows a reconnect's drain*) and Round 9 (*a switch or reconnect during a running drain inherits no backoff*). Reading the worker's state and flagging a follow-up kept leaving gaps. A trigger landing between the flag being taken and WorkManager committing the end state set a flag nobody read, and the no-session and exception paths never took it. The race class is removed by construction instead.
     - **Two unique works, one worker.** `UserDataSyncTrigger` (app start, back online, account switch while online) enqueues `Drain.TRIGGERED` under its own name, `user-data-sync-trigger`, with `REPLACE` and the network constraint. A failed run enqueues `Drain.BACKOFF` under `user-data-sync` with `KEEP` and the exponential backoff, as before Round 8. Both run `UserDataSyncWorker`, told apart by input data (work enqueued before this change has none and is the backoff drain). A triggered drain never retries, so it is never parked: on a failed run (`RETRY`, no session yet, an unexpected throwable) it enqueues the backoff drain and returns success (superseded in round 11: that hand-over was itself swallowed by a parked backoff drain's `KEEP`, so a triggered drain now retries itself). Different names mean a parked backoff drain cannot hold up the trigger's own first run, and `sync()`'s mutex makes the two running at once safe. `REPLACE` lets a still-running triggered drain for the moment before (the previous account, the attempt an outage failed) give way. Its cancellation leaves the rows owed, as any cancellation does. **`IDENTITY_CHANGED` is a success in both drains**, with no hand-over: the switch's own trigger drains the account now signed in.
     - **Removed:** `DrainFollowUp`, `policyReplacingParked`, `enqueueReplacingParked`, the `getWorkInfosForUniqueWorkFlow` state read, `enqueueAfterCurrent` (`APPEND_OR_REPLACE`), `WorkDecision.freshDrain` and `workDecision(followUpRequested)`. They are replaced by `Drain`, `Drain.decide(needsRetry)`, `SyncOutcome.needsRetry` and `UserDataSyncScheduler.enqueueTriggered()`. Tests removed: `UserDataSyncSchedulerPolicyTest` (all three cases, whose subject is gone). `UserDataSyncWorkResultTest` is rewritten for the new decision. *a drained or empty queue is a success* becomes *…for either drain*. *a failed row asks for a retry* becomes *a failed backoff drain retries with its backoff*. *a drain stopped by a session switch hands over to a fresh drain, inheriting no backoff*, *a failed drain a reconnect asked again for…* and *a drain asked for again while it ran…* are replaced by *a session switch is no failure, since the switch's own trigger drains the account now signed in* and *a failed triggered drain schedules the backoff drain and never retries itself*. `UserDataSyncTriggerTest`'s 15 checks verify `enqueueTriggered()` instead of `enqueueReplacingParked()`, with the same counts. New `WorkManagerUserDataSyncSchedulerTest` checks two things against a mocked `WorkManager`. A trigger enqueues under `user-data-sync-trigger` with `REPLACE` and reads nothing else (`confirmVerified`), so a parked backoff drain cannot hold it up. A failed run's drain goes under `user-data-sync` with `KEEP`.
     - **A switch during the session check ends `IDENTITY_CHANGED`**, like a row whose answer lands after a switch (it ended `RETRY`). `UserDataSessionCheckTest` *a switch during the session check voids it, so another account's answer never counts this one's rows* pinned `RETRY` and is renamed *…voids it and ends the run as a switch, counting nothing*.
     - **Correction to Round 9's test claim.** "A refused check stops the run before a third, healthy row" was not what the test showed: its third row was stubbed `403`, and what stops a run is the second `403` before any accepted row (`SESSION_REFUSALS`), whatever the check answers; the check runs only when the run ends. *a refused session check stops the run before the rows behind the refusals, which stay owed* is replaced by *two 403s in a row stop the run before a healthy row behind them, whatever the check, and it goes first next*. It is parametrised over a `200` and a `401` check, its third row really is healthy (no `403` stub), and the next run settles it first.
  10. **Round 11.**
     - **A triggered drain retries itself.** Round 10 handed a failed triggered drain over to the backoff drain through `scheduler.enqueue()` (`KEEP`). Its claim that a parked backoff drain "can never swallow a trigger" held only for the trigger's first run. When a backoff drain was parked from an earlier outage, `KEEP` made the hand-over a no-op, so a reconnect whose first run hit a transient `503` waited out the old backoff. When the backoff drain was running, the hand-over could land before its success committed and leave nothing scheduled. Now both drains are the same two-way mapping: success, or `Result.retry()` with that drain's own exponential backoff from 30 s under its own unique name. A triggered drain parked in its backoff is harmless, because the next trigger `REPLACE`s it with a fresh one. Removed: the hand-over, `Drain.decide`, `WorkDecision`, `Drain.retriesWithBackoff`, the worker's `UserDataSyncScheduler` dependency, and `KEY_DRAIN` with its input data. The worker no longer behaves differently by drain, so nothing reads it, and work enqueued before this change runs the same way. The backoff drain stays `KEEP` for in-app failures; `IDENTITY_CHANGED` stays a success in both.
     - **No session yet is a retry, in both drains.** `SessionGate.activeIdentity()` already tries `restoreSession()` itself, so `null` means the restore failed: perhaps for a moment (it races a switch, or cannot validate the token right now), or because there is no stored session at all. The trigger fires once per (online, identity) change and does not fire again for the same session. Succeeding would strand those rows until the next reconnect or switch; retrying costs a 30 s wait. With nothing stored, the retry only waits in its own backoff until the next trigger replaces it.
     - **The worker's wiring is tested** (`UserDataSyncWorkerTest`, `doWork` with mocked constructor dependencies): drained/empty → success; `IDENTITY_CHANGED` → success; `RETRY` → retry with nothing handed over (the worker has no scheduler to hand to); no session → retry without calling `sync`; an unexpected exception → retry; a `CancellationException` propagates. There are no `KEY_DRAIN`/no-input-data cases, because the key no longer exists. `WorkManagerUserDataSyncSchedulerTest` now checks that each drain is enqueued with exponential backoff from 30 s, in place of its input-data assertions. Tests removed: `UserDataSyncWorkResultTest` (its four cases tested `Drain.decide`, which is gone), replaced by the worker tests above. Its *a failed triggered drain schedules the backoff drain and never retries itself* asserted the behaviour this round reverses.

## 2026-12-13 — Jellyfin 12.x: SDK 1.9.4, 12.x servers only
- **Scope:** `gradle/libs.versions.toml` (`jellyfinSdk`), the SDK calls of `core/network`, `data`, `data/downloads` and `player` (SyncPlay included), `ItemEntityMapper` (stored blobs), server discovery (`ApiClientProvider` / `RecommendedServerSelection.kt`), the stock-server fakes (`TestSession`, `TestFixtures.SERVER_VERSION`).
- **Plan said:** "jellyfin-sdk-kotlin **1.8.12** (pinned; 1.9.x = Jellyfin 12 renames, migrate later)"; M11: "Full feature via SDK 1.8.12 (`syncPlayApi` + `timeSyncApi` + `SocketApi` websocket, no version bump)".
- **Done instead:** the migration "later" is now: the app moves to jellyfin-sdk-kotlin **1.9.4** (OpenAPI 12.4.0, minimum API 12.0.0) and targets **Jellyfin 12.x servers only**, stock and Jellyboost alike. The SDK's renamed APIs replace the 1.8 ones with the same calls (`libraryApi`, `userDataApi`, `authenticationApi`, `sessionApi` for playback reports, `systemApi.getUtcTime` for SyncPlay, singular names elsewhere). `hlsSegmentApi.stopEncodingProcess` is gone from 12.x's OpenAPI while the route stays: the player sends `DELETE /Videos/ActiveEncodings` itself. `MediaStream.isOriginal` is a new required field: stored items written with 1.8 lack it, so `ItemEntityMapper` retries a failed decode once with `IsOriginal: false` (the server's default), or every download would read as not cached offline. The SDK's own minimum (12.0.0) decides discovery: a 12.x server is accepted, a 10.11 server is listed under the existing "Unsupported version or product" copy. URLs needed no change: the app already authenticates with the `Authorization` header or `ApiKey` (`ApiClient.QUERY_ACCESS_TOKEN`), never `api_key`.
- **Reason:** the Jellyboost server moves to Jellyfin 12.4 (`port/12.4` across the server, web, nas and grab repositories), and stock Jellyfin's current releases are 12.x (the public demo server reports 12.4.0). Jellyfin 12.0 turns legacy authorization off on new and upgraded servers (`DisableLegacyAuthorization` migration): the `api_key` query parameter is no longer read, only `ApiKey` or the `Authorization` header, which the app never used, so its URLs keep working. The owner chose 12.x-only over keeping 10.11 support.
- **Sequencing:** this branch merges into `main` only after the Jellyboost dev server runs the 12.4 image; until then a 12.x-only app has no Jellyboost server to walk against. M15 waves 4–6 wait for this merge (their new repositories sit next to the rewritten SDK calls).
- **Measured on 10.11.11:** the notes in this file and `STATUS.md` that record server behaviour measured on 10.11.11 (codec profiles, SyncPlay socket, `/Audio` stream index) stand until re-measured against a 12.x server; each is re-checked on the next device walk.

## 2026-12-14 — Jellyfin 12.x gate beyond discovery: the reachability probe and SignInAs check the live version; restore and switch do not gate on the stored one
- **Scope:** `core/network` `connectivity/` (`ServerProbeApi` → `probe(): ProbeAnswer?` with id and version; `ServerReachabilityProbe.probeServer(): ServerProbeResult`; new `ServerProbeResult` Reachable / Unreachable / Incompatible; `ConnectionStateProvider.incompatibleServer`), `ConnectionState.OFFLINE_SERVER_INCOMPATIBLE`, `ServerVersionSupport.kt` (`isSupportedServerVersion` on the SDK's `Jellyfin.minimumVersion`), `ServerDao.updateVersion` (SQL-guarded), `:app` (`ConnectionStatus.SERVER_INCOMPATIBLE`, `ConnectionStatusCopy`, `ConnectionViewModel`, `AppActions`, `AppScaffold`, `offline_server_incompatible` in every locale), `:feature:auth` `SignInAsViewModel`/`SignInAsContent`. Docs: `offline-read.md`, `account-switching.md`.
- **Plan said:** per the 2026-12-13 entry, 12.x servers only, with the SDK's minimum (12.0.0) deciding discovery (`resolveServerAddress` → recommended-server scoring).
- **Done instead:** the gate also sits on the two other paths that point the client at a server. (1) The reachability probe reads the version from `/System/Info/Public` along with the id: an address reporting the session's id but a version below 12.0.0 is skipped like a stranger (debug log, host only); a missing or unparseable version counts as supported. When only such addresses answered, the verdict is `Incompatible` — `ConnectionState.OFFLINE_SERVER_INCOMPATIBLE`, offline exactly as unreachable (downloads browsable and playable, re-probed every 15 s, *Retry*), but the status icon (`Upgrade`) says "<server> runs Jellyfin <version>. This app needs 12.0 or later — showing downloaded media". An accepted answer refreshes the stored `ServerEntity.version` (non-fatal, logged). (2) SignInAs resolves the saved address through `ServerDiscoveryRepository` before Login/Quick Connect: a 10.11 server gets the existing "Unsupported version or product" copy with *Retry* / *Use a different server*; an address now answering as another server id is refused (`CannotConnect`); a 12.x server goes to Login with the version it reports now. Session restore and account switch are **not** gated on the stored version.
- **Reason:** review finding — SDK 1.9 requires `MediaStream.IsOriginal`, which 10.11 never sends, so against a 10.11 server every response with media streams fails to decode and the app shows itself as offline with "No network" copy. Measured deployment: a production server and its staging copy share one server id, both addresses were stored, and the probe re-pointed the client at the 10.11 copy. Restore/switch stay ungated because `ServerEntity.version` is written at sign-in only and goes stale after an upgrade (gating on it would lock out every user whose server was upgraded since they signed in) and because restore must work with no network; their safety comes from the probe, which the first failing request triggers. Pinned by `ServerReachabilityProbeTest`, `ConnectionStateProviderTest`, `ConnectionStatusTest`, `ServerProbeApiTest`, `ServerVersionSqlTest`, `SignInAsViewModelTest`, `SessionRepositoryTest.restoresDespiteAnOutdatedStoredVersion`, `SessionRepositorySwitchTest.outdatedStoredVersionStillSwitches`; instrumented `SignInAsA11yTest`, `ConnectionStatusSemanticsTest`. Also pinned, by the same review: `SdkPlayerApiTest` (the hand-built `DELETE /Videos/ActiveEncodings` with `deviceId` and `playSessionId`).

## 2026-12-14 — Two distribution flavors, `oss` and `play`; acquisition features in `oss` only (supersedes M12 decision 2's "no product flavors")
- **Scope:** owner decision of 2026-12-14. Build: the `jellyboost.android.distribution` convention plugin (`build-logic/convention/src/main/kotlin/AndroidDistributionConventionPlugin.kt`, `buildlogic/Distribution.kt`), applied to `:app`, `:player` and `:baselineprofile`; every other module stays unflavored. `:player`: every Google Cast / Play services type moved from `src/main/` to `src/play/` (`CastPlayerHandle`, `CastMediaItemConverter`, `CastMediaIntentReceiver`, `JellyboostCastOptionsProvider`, `CastNotificationActivity`, `GmsCastAvailability` (was the concrete `CastAvailability`), `GmsCastSessionMonitor`, `MediaRouteButtonHost`, the Cast manifest entries, `res/values/themes.xml`), with no-op twins in `src/oss/`; `media3-cast`, `play-services-cast-framework`, `mediarouter` and `:player`'s `appcompat` became `playImplementation`. `:core:common`: `DistributionFeatures`. `:app`: `FlavorDistributionFeatures` per flavor. Gates: `:app:checkDistributionClasspaths`, flavor-aware `check_patterns.py` / `check_redaction.py` / `check_stock_compat.py`, detekt over the flavor source sets, `/verify`, CI, CLAUDE.md.
- **Plan said:** M12 bullet — "first GMS dependency taken directly (no flavors), confined to the `cast/` package behind a `GoogleApiAvailability` guard". DECISIONS 2026-07-31, M12 decision 2 — "*First GMS dependency, taken directly — no product flavors* (user decision). The reference app's libre/proprietary split doubles build variants forever; Jellyboost is not distributed via F-Droid."
- **Done instead:** a `distribution` flavor dimension with two flavors and the same `applicationId` (`dev.jellyboost.app`, `.debug` suffix on debug as before) — nothing forces a split, and one id keeps one install, one data directory and one set of server sign-ins whichever flavor is installed (the cost: the two cannot be installed side by side).
  1. **`oss` (open-source build):** no Google Play Services anywhere in its runtime classpath, so Chromecast is absent (no cast button, no casting bar, no Cast options provider in the merged manifest, no `com.google.android.gms` classes in the APK). It is the ONLY flavor that will carry the Jellyboost acquisition features.
  2. **`play` (Play Store build):** keeps Chromecast exactly as today. It must NEVER contain the acquisition features: the Discover tab and its home/search rows, the Request button on missing seasons/episodes, and the Better version panel's Find it / Stop. The Play build may keep the read-only part of Better version and the greyed missing rows, without the buttons.
  3. **The cast seam.** `src/main/` names no GMS, media3-cast or MediaRouter type. `CastAvailability` is now an abstract class (`state`, `initialize`); `CastSessionMonitor` and the `@CastPlayback PlayerHandle` were already interfaces. Each is bound per flavor in `player/src/{play,oss}/.../di/CastFlavorModule.kt`. `oss` binds `NoCastAvailability` (state `Unavailable` for good), `NoCastSessionMonitor` (never reports a session) and `NoCastPlayerHandle` (unreachable; refuses a load as a player error). Everything that only *reacts* to a cast session — `CastSessionCoordinator`, `RoutingPlayerHandle`, `PlayerCastBridge`, `PlaybackSessionController`, `PlaybackInfoResolver`'s cast target, `CastingBarViewModel`, `CastRouteButton`, `MiniPlayer` / `AppChrome` / `GlassTopNav` / `AppActions` / `AppScaffold`, `CastNotificationRoute`, `JellyboostApplication` — stays in `src/main/` unchanged: it names no GMS type, and with no session ever starting in `oss` it draws and routes nothing. `MainActivity` keeps `FragmentActivity` and `:app` keeps AppCompat in both flavors (neither is GMS; the `play` chooser dialog needs them, and splitting the activity per flavor buys nothing).
  4. **The acquisition gate, empty for now** (M15 waves 4–5 are not started): `DistributionFeatures { val acquisition: Boolean }` in `:core:common`, bound in `:app` per flavor — `true` in `oss`, `false` in `play` — and pinned by `DistributionFeaturesOssTest` / `DistributionFeaturesPlayTest`. Its KDoc sets the rule for waves 4–5: preferably a module reachable only through `ossImplementation`, so its code is absent from the Play APK; otherwise read the flag. `:app:checkPlay{Debug,Release}DistributionClasspath` fail if a `play` runtime classpath reaches `:feature:discover` (the list lives in the convention plugin; each new acquisition module is added there).
  5. **The GMS-absence gate:** `:app:checkOss{Debug,Release}DistributionClasspath` resolve the `oss` runtime classpaths and fail on any `com.google.android.gms` or `com.google.firebase` artifact. `:app:checkDistributionClasspaths` aggregates all four, and `check` depends on it. Wired into `/verify`, CI and CLAUDE.md in the same change; the pre-commit hook runs no Gradle task, so it inherits the gate through `/verify`'s marker.
  6. **Task names.** Flavored modules get a `testDebugUnitTest` alias over both flavors' debug unit tests (the `:core:common` precedent): the gate's unqualified `testDebugUnitTest` would otherwise skip `:app` and `:player` without a word. The gate is now `ktlintCheck detekt testDebugUnitTest :app:lintPlayDebug :app:lintOssDebug assemblePlayDebug assembleOssDebug :app:checkDistributionClasspaths`: the full quality set on `play` (the flavor device walks use; it has Cast), and compile, unit tests, lint and the classpath gate on `oss`. Installs are `installPlayDebug` (device walks) or `installOssDebug`; the instrumented suite is `connectedPlayDebugAndroidTest`; the baseline profile is still `:app:generateBaselineProfile` — with `mergeIntoMain` the plugin creates no per-variant task, so it profiles both flavors' release variants into the shared `src/main/generated/` (one profile serves both).
  7. **Production source sets in the guardrail scripts** are now `main`, `oss` and `play` (tests: `test`, `testOss`, `testPlay`), so moving a file into a flavor does not take it out of the pattern ratchet, the redaction check or the stock-compatibility gate; detekt's source now includes the flavor directories too, and `config/detekt/detekt.yml` repeats the default test-source `excludes` of the nine active rules that have one, adding `testOss`/`testPlay` (an override replaces the default list; nothing newly exempt for `src/test/`). The moved Cast files' plain `runCatching` calls became `runCatchingUnlessCancelled` (same behaviour off a coroutine) rather than new baseline entries. The one baseline addition is `DistributionFeatures.kt`'s public top-level interface in `:core:common`, which `:app` must see.
  8. **Tests moved, none weakened:** `player/src/test/kotlin/dev/jellyboost/player/cast/CastDeviceStateTest.kt` → `player/src/testPlay/…` (it reads GMS `CastState` constants; its last case now constructs `GmsCastAvailability`, the renamed class), `CastMediaIntentReceiverTest.kt` → `player/src/testPlay/…` (its subject lives in the `play` receiver file). Every other cast test runs over fakes and stays in `src/test/`, so it now runs against both flavors. To keep `CastSpecMapperTest` (which pins the load's autoplay and HLS-snap journey) in `src/test/`, the GMS-free load helpers it calls (`openForCast`, `loadOnReceiver`, `castSpec`, `CastMediaSpec.toMediaItem`) moved out of the `play` converter file into `player/src/main/…/cast/CastLoad.kt`, unchanged. New: `player/src/testOss/…/NoCastTest.kt`.
  9. **Unchanged in both flavors:** the licence / source-offer / third-party screen (2026-08-26). The aboutlibraries list is generated per variant, so the `oss` list simply has no Play services entries.
- **Reason:** the owner will distribute an open-source build, and the acquisition features are to be offered only outside the Play Store. A product flavor is the one mechanism that removes both the GMS bytes and the acquisition code from the APK that must not carry them, rather than hiding them at runtime.

## 2026-12-14 — M15 wave 4: Better version as an "Audio and subtitles" section, missing seasons/episodes in the existing rows, Out of sync as a player chip
- **Scope:** `:core:common` (`tracks/LanguageCodes`, `releases/ReleasesRepository` + models, `missing/MissingRepository` + models, `JellyfinItem.audioLanguages`/`subtitleLanguages`); `:core:network` (seam calls and DTOs for `Releases/{id}`, `…/Search`, `…/OutOfSync`, `Discover/Missing/{id}[/Request]`; `releases/DefaultReleasesRepository`, `missing/DefaultMissingRepository`); `:data` (`ItemMapper.withTrackLanguages`, the season episode list asks for `MediaStreams`); `:feature:detail` (the ladder port, the section, the missing cards and rows); `:player` (`TrackMenu` language codes from `:core:common`, the Out of sync chip, dialog and messages). Contract and rules: `docs/notes/jellyboost-m15-wave4-spec.md`.
- **Plan said:** `docs/notes/jellyboost-m15-plan.md`, wave 4 — "**Better version** panel on movie/episode/season/series (`/Jellyboost/Releases/{id}`, `…/Search` POST/DELETE): copy languages, "For you" line, Find it / Stop, 3 s polling only while a search is active and the screen is resumed. **Out of sync** in the player menu (`…/OutOfSync?kind=`). Siblings: local, cast; hidden for offline playback. **Missing seasons/episodes** greyed cards/rows with Request (`/Jellyboost/Discover/Missing/{id}[/Request]`), 15 s refresh while something is moving." And the distribution rule: Find it / Stop and Request in `oss` only.
- **Done instead:**
  1. **Better version is not a panel** (owner's choice on the canvas, 2026-12-14): an "Audio and subtitles" section under the overview (after the leaving panel) with one tag per language the file has, dashed "+ French" tags for what a better version would add for this person, and the action as a tonal pill in the section heading ("Find French", "Find French and Spanish", "Find the original", "Find a better version"); while a search runs the pill is replaced by a status with a progress ring ("Getting ready", "Searching", "42%", "Almost ready") and Stop; "✓ Updated" when found, after which the item is read again so the plain tags show the new file. No "For you" line: the dashed tags are filtered to the person's languages, which is what that line said.
  2. **The section's plain tags are stock data**: built from the item's own first media source (forced subtitles left out, "None" when there are none), shown on any server, in both flavors, and offline from the cached item. A season page shows its episodes' languages together; for that the season's episode list now asks for `MediaStreams` (`OnlineJellyfinRepository.SEASON_EPISODE_FIELDS`; `OnlineJellyfinRepositoryTest` "getEpisodes … asks for overviews and tracks" updated to assert the new exact field list — a deliberate behaviour change, not a weakened test). A series page has no tracks of its own: its section is the offer alone.
  3. **Classification of the search's failures:** 409 (`already-best`, `no-files`) says "No better version for now. Your copy is unchanged." (the honest copy for both); 401/403/404 refresh and let the offer go; no answer and 5xx (503: grab down) show "That did not work. Your copy is unchanged; try again later." with the pill back. A search that ended with nothing better shows that note and no pill (the canvas' "Nothing found" state).
  4. **Missing seasons/episodes reuse the app's own rows:** placeholder season cards in the existing Seasons row (dashed poster, badge, "Tap to request" or the episode count) and greyed episode rows in the shape of `EpisodeRow` with a dashed thumbnail, slotted by number (`placeAmong`, ported); a bar "{n} episodes missing" + "Request all {n}" (or "Request the missing episodes" when the episodes are not known). Specials are never shown as missing.
  5. **Play build:** no Releases request at all, no dashed tags, no pill; missing placeholders and badges kept, no Request / Request all / "Tap to request", taps on placeholders do nothing, and requested/downloading read "Missing" (no progress) — nothing was asked for from this build. The repositories themselves refuse the search and request routes without sending when `DistributionFeatures.acquisition` is false, so the calls are unreachable from `play`, not only undrawn.
  6. **Out of sync ships in both flavors**: it acquires nothing, it only takes back what Jellyboost added. It is a chip after the existing ones in the player's bottom bar (the app has no settings sheet), shown for a movie or episode streamed from a Jellyboost server, hidden for local-file playback, while casting, during an intro, and in a SyncPlay group — the last both because the file it reverts is the one every member is watching and because it keeps the bar's measured worst case at six chips (`MAX_SHEET_CHIPS`, `LABELLED_BUTTONS_MIN_WIDTH`). It sends no `kind`: the server decides what to put back, as the web's menu entry does.
  7. **Language codes in one place:** the web's normalisation (`tracks.ts`) moves from `:player`'s `TrackMenu` to `:core:common`'s `LanguageCodes`, which `TrackMenu`, the item mapper and the section share.
  8. **Smaller calls made along the way:** the generic offer (person's languages unknown) lists the best tier's own languages under "Find a better version"; "✓ Updated" fills in only the gains this page offered before the search (a search already finished when the page opened is not news and triggers no re-read); an unknown missing `state` reads as available (nothing drawn rather than a wrong badge); the season page's missing bar is drawn only with its button (`oss`, `canRequest`, more than one requestable episode, or the season request when episodes are unknown); a refused request is not retried automatically — transient or not, the button comes back and the states are read again. The ATF helper is copied into `:feature:detail` and `:player` androidTest (`DetailAccessibilityChecks`, `PlayerAccessibilityChecks`), as `:feature:settings` did: no module can depend on another's instrumented test code.
- **Reason:** (1)(4) the approved canvas; (2) the facts need no fork and the canvas notes say so; (3) "classify failures"; (5)(6) the owner's distribution rule; (7) one rule, three readers; (8) honest copy over guessed state.
- **Ratchet:** `scripts/pattern-baseline.json` `public-toplevel-layered` +9: `LanguageCodes.kt` 1, `ReleasesRepository.kt` 4 (`ReleasesRepository`, `ReleasesItem`, `ReleasesSearch`, `OutOfSyncOutcome`), `MissingRepository.kt` 4 (`MissingRepository`, `MissingInfo`, `MissingState`, `MissingRequestOutcome`) — the repository contracts `:feature:detail` and `:player` read, public in `:core:common` like wave 3's prune models.

## 2026-12-14 — M15 wave 4 review fixes
- **Scope:** the adversarial review of wave 4 (six confirmed findings). `:core:network` `DefaultReleasesRepository`, `DefaultMissingRepository`; `:feature:detail` `DetailTracks`, `DetailMissing`, `MissingViews`, `AudioSubtitlesSection`; `:player` `PlayerViewModel`.
- **Plan said:** the wave 4 brief — "401/403/404/503 ⇒ silently no offer" for the Releases read, and "401/404/502/503 ⇒ show nothing" for the Missing read.
- **Done instead:**
  1. **502/503 and no answer are transient on both reads.** They come back as failures, which the page ignores, so a running search keeps its status and its 3 s poll, and the missing placeholders keep their 15 s refresh; only 401/403/404 clear what is shown. On a page that has shown nothing yet the result is the same as before (no offer, no placeholder). `ReleasesRepositoryTest` and `MissingRepositoryTest` were split accordingly: the "absent" cases keep 401/403/404, and new cases pin 502/503 as failures — the earlier expectation encoded the bug.
  2. **The application-scope claim is pinned:** a search, a stop, an Out of sync report and a missing request whose caller is cancelled mid-call still reach the server (`…whose page went away still reach(es) the server`).
  3. **Out of sync acts only on the item playing.** A new item cancels the previous metadata load, only the answer for the item last asked about is written (title, cast metadata, the Out of sync offer), and the report is refused unless the offered id is the session's current source.
- **Reason:** "classify failures" — a grab service restarting must not take a running search off the page for good; "every doc claim needs a test"; "state writes need a verified source".
