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
  Choosing the row already selected (a regional language such as `fr-CA` selects "French") closes the
  picker without a request, so the region is kept.
- **Languages I understand** opens a checklist: the filter, a one-line explanation, then *Ticked* (in
  tick order) and *All languages*. Every tick or untick saves the whole list at once, order kept. The
  two sections are drawn from the ticks as they were when the picker opened: a tick only changes its
  row's checkbox, so no row moves from under the finger or the screen reader's focus; the next opening
  lists the new ticks first.
- While filtering, how many languages match is announced ("12 languages", or "No language matches").
- Under the panel: "Downloaded titles switch to the new language the next time they refresh online."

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
error and no loading state. The repository reads `LanguagesState.Unknown` until the capability gate
answers (and whenever nothing is known: signed out, or a fresh subscriber, which never sees an earlier
session's answer), then `LanguagesState.Absent` on the gate's `STOCK` verdict; neither draws anything,
and the only request ever sent is the gate's own probe. A 404 from the languages route mid-session (the
fork removed) reads `Absent` too. Only `Absent` makes an open Languages page or picker leave; `Unknown`
does not, so a screen coming back from the background stays. A tablet left on the Languages pane shows
Playback while there is nothing to draw.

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
| `LanguageChoices` | `…/languages/LanguageChoices.kt` | A metadata-language choice and its question, on the application's scope. |

The repository lives in `:core:network`, not `:data` (DECISIONS.md 2026-12-12, *M15 wave 2*).

## Behaviour details

- **Reads.** One `GET` when the gate confirms a Jellyboost server, and again on `refresh()` (after a
  refused save). Network errors and 5xx/408/429 retry with backoff (2 s doubling to 5 min) while
  observed; another 4xx stops and the rows read "Could not load your languages". A blank metadata
  language is the library default.
- **Offline.** Values read earlier in the session are kept in memory and shown on the hub; both rows
  are disabled and read "Connect to change your languages". Nothing is persisted on the device.
- **Saves** POST the whole object (`MetadataLanguage` null for Library default, the ordered list).
  `LanguagesRepository.saveAsync` queues them on the application's scope and runs them one at a time
  in the order asked, recording each answer and refreshing the browse screens whoever asked is gone: a
  picker closed mid-save (Back right after a tick) loses nothing, and the track-language question is
  still asked. Ticks are drawn at once and each is queued at once, so the server ends with the last
  list drawn.
  - No answer, 5xx, 408, 429: the server's value is drawn again; snackbar "Could not save. Try
    again." with *Retry*, which re-applies the change that failed (a tick or untick, or the choice) to
    the list as it is then, so a tick saved since is kept.
  - Another 4xx (the server refuses the language, 403): snackbar with honest copy, no retry, and the
    server's value is read again.
  - 404: no message; the surface goes.
- **Session scoping.** A queued save is not sent once another account is signed in, and every answer
  is recorded only while the session that asked is still current; an answer that arrives after an
  account switch neither writes state nor drops the cache. The question is tied to the session that
  saved the language.
- **Accessibility.** Rows are single buttons with polite live regions on their summaries; picker rows
  are one radio or one checkbox target each ("n of m" on radios); the picker's loading spinner is
  named, and it, the failed-list line, the match count and the question's saving and failure line are
  live regions.

## Server endpoints used

- `GET /Jellyboost/Languages/Users/{userId}` (fork only): `{metadataLanguage, understoodLanguages,
  libraryLanguages}`.
- `POST /Jellyboost/Languages/Users/{userId}` (fork only): body `{"MetadataLanguage": …,
  "UnderstoodLanguages": […]}`; answers the saved object; 400 for an unknown language, 403 for
  somebody else's account, 404 for no such user.
- `GET /Localization/Cultures` (stock): the language list, cached per server.
- `GET /Users/Me` and `POST /Users/Configuration?userId=` (stock): the audio/subtitle preferences.

## Offline behavior

See *Offline* above. A downloaded title shows the text and artwork it was last refreshed with: the
downloaded-metadata refresh (each online stretch) and opening its page online both bring the new
language, as the note under the panel says.

## Test coverage

- `core/network/src/test/.../languages/LanguagesRepositoryTest.kt` — reads, retry and the 5-minute
  backoff cap, refusals, 404, offline, POST shape, invalidation (metadata or understood list), a late
  answer after a switch, a save whose caller is gone, saves in order, no save sent for another
  account, a fresh subscriber starting from `Unknown`, cultures per server, fill-only-empty.
- `…/languages/LanguagesRepositoryStockServerTest.kt` — stock server: `Unknown` then `Absent`, only the
  probe sent.
- `feature/settings/src/test/.../languages/LanguagesSettingsStockServerTest.kt` — no row, no pane.
- `…/languages/LanguagePickerViewModelTest.kt` (including a picker closed mid-save, Retry after a later
  tick, the regional no-op, rows kept in place, `Unknown` not leaving), `LanguageNamesTest.kt`,
  `TrackLanguageOfferTest.kt`, `LanguagesSummariesTest.kt`; `SettingsViewModelTest` (state, leaving only
  on `Absent`, the question, accept, decline).
- `data/src/test/.../ConnectivityRefresherTest.kt` — a save reloads browse screens.
- `feature/settings/src/androidTest/.../LanguagesA11yTest.kt` — ATF on the page, both pickers and the
  question (swept in its own window through a click), each at font scale 1 and 2; the live regions
  above; a tick keeping its row. `LeaveWhenGoneTest` — leaving once, only on a confirmed absence.
  Compiled, not run: `connectedDebugAndroidTest` uninstalls the app under test, signing every account
  out, so it needs a session where losing the sign-ins is fine.

**Gaps:** not walked on a device yet.
