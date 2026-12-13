# Jellyboost seam and capability gate (M15 wave 0)

## What it does

The app talks to two kinds of server: an unmodified Jellyfin server, and a Jellyboost server (the
owner's fork, which adds routes under `/Jellyboost/`). This is the plumbing every Jellyboost-only
feature goes through. Its first user-visible consumer is the Languages settings
([`languages.md`](languages.md)).

- **The seam** (`core/network/.../jellyboost/`) is the only package allowed to name a `/Jellyboost/`
  route (`scripts/check_stock_compat.py`, governance rule 7). It makes raw authenticated calls on its
  own OkHttp client and decodes kotlinx.serialization DTOs.
- **The capability gate** (`core/network/.../capabilities/`) asks once per session whether the server
  is a Jellyboost one, and exposes the answer as a `StateFlow` scoped to the session. Features are to
  observe it rather than probe on their own.

The seam and the gate stay `internal` to `:core:network`. Their first consumer, the languages
repository ([`languages.md`](languages.md)), lives in the same module (`core/network/.../languages/`)
and is the public surface: `LanguagesRepository` and its models. `feature/*` and `player` never import
the seam package; they see capability-gated repositories only.

The second consumer, leaving soon / keep forever ([`pruning.md`](pruning.md), wave 3), is reached by
`:data`-fed feature modules that may not see `:core:network`: its contract (`PruneRepository`, models,
`PruneRules`) is public in `:core:common`, and its implementation (`core/network/.../prune/`) stays
`internal`, bound by Hilt.

## Key classes

| Class | Path | Role |
|---|---|---|
| `JellyboostApi` | `core/network/src/main/kotlin/dev/jellyboost/core/network/jellyboost/JellyboostApi.kt` | Builds each call from the session client's base URL (`ApiClient.createUrl`), sends `Accept: application/json; profile="CamelCase"`, runs it through `runCatchingApi`. Binds every call to a `SessionIdentity`. |
| `JellyboostAuthInterceptor` | `…/jellyboost/JellyboostAuthInterceptor.kt` | Network interceptor: adds the `Authorization` header only to a request tagged with the session it belongs to, on the server's own origin. Strips it from everything else. |
| `JellyboostHttpClient` / `JellyboostModule` | `…/jellyboost/di/JellyboostModule.kt` | The qualified OkHttp client every seam call shares. |
| `JellyboostHttpException`, `SessionChangedException`, `parseJellyboostError` | `…/jellyboost/JellyboostErrors.kt` | A non-2xx answer with the fork's `{reason, message}` body; a call whose session changed under it. |
| `JellyboostUserLanguagesDto`, `JellyboostJson` | `…/jellyboost/JellyboostDtos.kt` | DTOs; unknown keys ignored. `understoodLanguages` and `libraryLanguages` are required: the fork always sends both. |
| `JellyboostUserLanguagesUpdateDto`, `JellyboostRequestJson` | `…/jellyboost/JellyboostDtos.kt` | The languages POST body, in the fork's PascalCase, with `MetadataLanguage: null` written out (Library default). |
| `toAppError` | `core/network/.../ApiCalls.kt` | Maps a `JellyboostHttpException` like an SDK status (401/403 → `Unauthorized`, 404 → `NotFound`, else `Server`), carrying the fork's `reason` on the `AppError`. |
| `ServerCapabilities`, `ServerKind` | `core/network/.../capabilities/ServerCapabilities.kt` | `UNKNOWN` / `STOCK` / `JELLYBOOST`, the identity it is for, and whether this session confirmed it. |
| `ServerCapabilitiesRepository` | `…/capabilities/ServerCapabilitiesRepository.kt` | The gate: probe, classification, retry, session scoping. |
| `CapabilityStore`, `SharedPreferencesCapabilityStore` | `…/capabilities/CapabilityStore.kt` | Last confirmed kind per server + user, in its own preferences file (`server_capabilities`). |

### Session binding

A seam call carries the `SessionIdentity` (server, user, generation) it was made for, as an OkHttp
request tag:

1. Before sending, it is refused if `ApiClientProvider.sessionIdentity` is already another session.
2. The interceptor attaches the token only while that identity is still the carried one, read on both
   sides of the token read (`useSession` clears the identity before swapping the token).
3. When the answer arrives, it is dropped as `SessionChangedException` if the session changed in
   between. A response therefore never lands on the account that replaced the one that asked, including
   a new session of the same account (A → B → A).

`SessionChangedException` maps to `AppError.Network`; a caller re-checks its identity before writing
anything anyway.

### Auth and third-party hosts

The token goes in the `Authorization` header, never in a query parameter. A request to another origin
(another host such as `image.tmdb.org`, the same host on another port, `http` against an `https` server)
leaves with no `Authorization` header, even one the caller set; the interceptor runs per redirect hop.

Each request is tagged with the origin its URL was built from (`SeamCall`). If the client moved to another
address of the same server (LAN ↔ remote) after that, the request is refused before sending with
`AddressChangedException` — a network error, so the probe retries at the new address — rather than sent
without auth, whose 401 would read as an inconclusive answer for the whole session.

### Classification

One probe per session: `GET /Jellyboost/Languages/Users/{self}`.

| Answer | Result | Retried | Stored |
|---|---|---|---|
| 200 with the fork's body (both language lists present) | `JELLYBOOST`, confirmed | no | yes |
| 404 | `STOCK`, confirmed | no | yes |
| no answer (incl. an address change mid-call), 5xx, 408, 429 | last known value, unconfirmed | yes: 2 s doubling to 5 min, while observed; a later subscriber starts the backoff over | no |
| 401/403, another 4xx, a 200 without the fork's body (HTML, `{}`, any other JSON object) | last known value, unconfirmed | no, for this session, later subscribers included | no |

"Last known value" is the one stored for the same server **and** user, or `UNKNOWN`. Only a definite
answer is ever stored, so a network error or a 5xx can never make a server look stock.

### Session scoping

`capabilities` follows `SessionStateHolder.state`: a switch, a sign-out or a new session of the same
account cancels the probe in flight and starts from that account's own stored value; a sign-out reads
`NoSession`. A confirmed or inconclusive verdict is reused for the rest of its session (same generation),
by later subscribers too, and re-probed in the next. The probe runs only while `capabilities` has a subscriber; five seconds after the last one
leaves, the value drops back to `NoSession`, so a late subscriber never sees an earlier session's answer.

### Extension point: per-feature flags

`ServerCapabilities` carries only the server kind today. Per-feature flags (404 absent, 503 grab not
configured, pruning disabled) are to join it as fields, each learned from that feature's own first
call and reset with the session like `kind`. No feature has one yet.

## Server endpoints used

- `GET /Jellyboost/Languages/Users/{userId}` (fork only), the capability probe. Response
  `{metadataLanguage, understoodLanguages, libraryLanguages}`; 403 somebody else's, 404 no such user
  (on a stock server: no such route).
- `POST /Jellyboost/Languages/Users/{userId}` (fork only), `JellyboostApi.setUserLanguages`: body
  `{"MetadataLanguage", "UnderstoodLanguages"}`, answers the saved object; 400 for a language the server
  does not know. Only `LanguagesRepository` calls it.

- `/Jellyboost/Prune/*` (fork only): notices, keep and undo, keep-forever states. Only
  `DefaultPruneRepository` calls them; see [`pruning.md`](pruning.md#server-endpoints-used).

No jellyfin-sdk-kotlin API call is added; the SDK's `ApiClient` is used only for its base URL, token and
`createUrl`.

## Offline behavior

Offline, the probe fails as a network error: the gate reports the kind last confirmed for this server
and user (unconfirmed) and retries with backoff while observed. An account never probed online reads
`UNKNOWN`, under which every fork-only surface stays hidden.

## Test coverage

`core/network/src/test/kotlin/dev/jellyboost/core/network/`:

- `jellyboost/FakeServers.kt`: `StockServerFake` (every fork route → 404 with ASP.NET's ProblemDetails
  body) and `JellyboostServerFake` (default answers per route, plus queued statuses and network drops;
  a languages POST is recorded in `postedBodies` and answered with the saved object).
  Both are in-process OkHttp interceptors; no socket is opened, no library was added.
- `jellyboost/TestSession.kt`: the real `ApiClientProvider` and `SessionStateHolder` over a stubbed
  SDK client, and a seam client whose calls complete on the calling thread.
- `jellyboost/LanguagesStockServerTest.kt`: the `Languages` area's stock proof: `NotFound` with no
  reason, one request, `STOCK` confirmed and stored, nothing more after six hours.
- `jellyboost/JellyboostApiTest.kt`: request shape (URL, `Accept`, token in a header, no query), DTO
  decoding, a JSON object without both language lists refused, `{reason, message}` mapping in both
  casings and from non-fork bodies, a response after a switch dropped, a call for a stale or signed-out
  session never sent, failure text free of the token and the server address — including transport
  failures whose OkHttp message names them (`ConnectException`, `UnknownHostException`).
- `jellyboost/ProductionClientTest.kt`: the client as `JellyboostModule` provides it (network
  interceptor, OkHttp's dispatcher) against `LoopbackHttpServer`, a plain HTTP server on the loopback
  interface: the asynchronous probe, every on-server redirect hop authenticated and an off-server hop
  not, cancelling the caller cancels the call.
- `jellyboost/JellyboostAuthInterceptorTest.kt`: no token to `image.tmdb.org` (a caller-set header is
  stripped), another port or scheme, an unbound request; a stale binding or a left address refused
  before sending; a switch between the two identity reads refused; `SeamCall.toString()` does not name
  the server.
- `capabilities/ServerCapabilitiesRepositoryTest.kt`: classification of 200, 404, `{}` and other
  non-fork JSON, 401/400/403/405, network/408/429/5xx; the backoff schedule up to its 5-minute cap; the
  offline seed; switch reset (Turbine); A → B → A re-probe; per server + user storage; an address change
  mid-probe retried to a confirmed answer; an answer arriving after a switch attributed to nobody; the
  lazy start, the reset after the last subscriber leaves, and a returning subscriber reusing the
  session's confirmed or inconclusive verdict without a request.
- `capabilities/SharedPreferencesCapabilityStoreTest.kt`: keys per server + user, `UNKNOWN` never
  written, an undecodable stored name reads as absent.

`SeamCall` carries the server origin and redacts it from `toString()` (pinned); no type carries the token.
`JellyboostHttpException`'s message carries only the status and the reason; a transport failure reaches
callers as `JellyboostTransportException`, which keeps only the original exception's type.

**Gaps:** the fakes live in `:core:network`'s test sources, which is enough while every seam consumer
lives in that module; a consumer elsewhere would need them shared (a test-fixtures source set).
