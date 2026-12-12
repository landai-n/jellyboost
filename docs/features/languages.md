# Per-user languages (M15 wave 2)

## What it does

On a Jellyboost server each account chooses its own **metadata language** (titles, overviews, posters
and sort order, on every device of that account) and the **languages it understands**, which the server
uses when a title has more than one audio or subtitle version. Both live on the server, per user.

Settings gains a **Languages** category between Playback and Downloads, in the compact hub and in the
tablet's two-pane rail. Its hub summary is the metadata language: "French", or "Library default
(English)" when the account follows the library.

- **Language** opens a picker: a "Find a language" filter, then one radio group, "Library default"
  first (its supporting line names the library's languages; hidden while filtering), then every
  language the server knows. Choosing a row saves it at once and returns to the Languages page.
- **Languages I understand** opens a checklist: the filter, a one-line explanation, then *Ticked* (in
  tick order) and *All languages*. Every tick or untick saves the whole list at once, order kept.
- Under the panel: "Downloaded titles keep the text and artwork they were saved with."

**After a new metadata language is saved** — a real language, not Library default, whose three-letter
code the server knows — the app asks "Use {language} for audio and subtitles too?" when the account's
stock audio or subtitle language preference is empty (the audio-only and subtitles-only variants ask
for the one that is). *Use* fills only the empty preference(s) through stock
`POST /Users/Configuration`, read-modify-write of the current `UserConfiguration`; a preference already
set is never touched. *Not now* writes nothing.

**After any save that changed something**, cached browse data is dropped and every screen that reloads
on connectivity changes reloads, so titles, overviews and images come back in the new language.

### Stock servers

On an unmodified Jellyfin server the category does not exist: no hub row, no rail entry, no page, no
error and no loading state. The repository reads `LanguagesState.Absent` from the capability gate's
`STOCK` verdict (and before any verdict), and the only request ever sent is the gate's own probe. A
404 from the languages route mid-session (the fork removed) makes the surface disappear the same way:
an open Languages page or picker leaves, and a tablet left on the Languages pane shows Playback.

## Key classes

| Class | Path | Role |
|---|---|---|
| `LanguagesRepository` | `core/network/src/main/kotlin/dev/jellyboost/core/network/languages/LanguagesRepository.kt` | The capability-gated repository: `state`, `save`, `refresh`, `cultures`, `trackLanguagePreferences`, `fillEmptyTrackLanguages`, `browseDataChanged`. |
| `LanguagesState`, `UserLanguageSettings`, `LanguageCulture`, `TrackLanguagePreferences` | `…/languages/LanguagesModels.kt` | Public models; the seam DTOs stay internal. |
| `LanguagesStockApi`, `SdkLanguagesStockApi` | `…/languages/LanguagesStockApi.kt` | The stock calls: cultures, the current user's configuration, its update. |
| `ConnectivityRefresher` | `data/src/main/kotlin/dev/jellyboost/data/ConnectivityRefresher.kt` | Merges `browseDataChanged` into the reload signal. |
| `LanguagesPage`, `TrackOfferDialog`, `LanguagesNavigation` | `feature/settings/.../languages/LanguagesPage.kt`, `LanguagesNavigation.kt` | The category page and the question. |
| `LanguagePickerViewModel`, `SettingsLanguagePickerScreen`, `SettingsUnderstoodLanguagesScreen` | `…/languages/LanguagePickerViewModel.kt`, `LanguagePickerScreens.kt` | Both pickers (one ViewModel, two routes). |
| `languageOptions`, `languageName` | `…/languages/LanguageOption.kt` | One option per two-letter code, named in the device's language (server name as fallback), sorted with the device's `Collator`. |
| `trackLanguageOffer`, `TrackLanguageOfferHolder` | `…/languages/TrackLanguageOffer.kt` | The web fork's offer rule; the pending question, held across the picker closing. |

The repository lives in `:core:network`, not `:data` (DECISIONS.md 2026-12-12, *M15 wave 2*).

## Behaviour details

- **Reads.** One `GET` when the gate confirms a Jellyboost server, and again on `refresh()` (after a
  refused save). Network errors and 5xx/408/429 retry with backoff (2 s doubling to 5 min) while
  observed; another 4xx stops and the rows read "Could not load your languages". A blank metadata
  language is the library default.
- **Offline.** Values read earlier in the session are kept in memory and shown on the hub; both rows
  are disabled and read "Connect to change your languages". Nothing is persisted on the device.
- **Saves** POST the whole object (`MetadataLanguage` null for Library default, the ordered list).
  Ticks are drawn at once and sent one at a time, so the server ends with the last list drawn.
  - No answer, 5xx, 408, 429: the server's value is drawn again; snackbar "Could not save. Try
    again." with *Retry*, which sends the same change.
  - Another 4xx (the server refuses the language, 403): snackbar with honest copy, no retry, and the
    server's value is read again.
  - 404: no message; the surface goes.
- **Session scoping.** Every answer is recorded only while the session that asked is still current;
  an answer that arrives after an account switch neither writes state nor drops the cache. The
  question is tied to the session that saved the language.
- **Accessibility.** Rows are single buttons with polite live regions on their summaries; picker rows
  are one radio or one checkbox target each ("n of m" on radios); the question's saving and failure
  line is a live region.

## Server endpoints used

- `GET /Jellyboost/Languages/Users/{userId}` (fork only): `{metadataLanguage, understoodLanguages,
  libraryLanguages}`.
- `POST /Jellyboost/Languages/Users/{userId}` (fork only): body `{"MetadataLanguage": …,
  "UnderstoodLanguages": […]}`; answers the saved object; 400 for an unknown language, 403 for
  somebody else's account, 404 for no such user.
- `GET /Localization/Cultures` (stock): the language list, cached per server.
- `GET /Users/Me` and `POST /Users/Configuration?userId=` (stock): the audio/subtitle preferences.

## Offline behavior

See *Offline* above. Downloads keep the text and artwork they were saved with; the downloaded-metadata
refresh brings them up to date on its next online run.

## Test coverage

- `core/network/src/test/.../languages/LanguagesRepositoryTest.kt` — reads, retry, refusals, 404,
  offline, POST shape, invalidation, a late answer after a switch, cultures, fill-only-empty.
- `…/languages/LanguagesRepositoryStockServerTest.kt` — stock server: `Absent`, only the probe sent.
- `feature/settings/src/test/.../languages/LanguagesSettingsStockServerTest.kt` — no row, no pane.
- `…/languages/LanguagePickerViewModelTest.kt`, `LanguageNamesTest.kt`, `TrackLanguageOfferTest.kt`,
  `LanguagesSummariesTest.kt`; `SettingsViewModelTest` (state, the question, accept, decline).
- `data/src/test/.../ConnectivityRefresherTest.kt` — a save reloads browse screens.
- `feature/settings/src/androidTest/.../LanguagesA11yTest.kt` — ATF on the page, both pickers and the
  question, at font scale 1 and 2; compiled, not run (the test tablet refuses instrumented APKs).

**Gaps:** not walked on a device yet.
