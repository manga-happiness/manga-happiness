# Manga Happiness — project instructions

@C:\Users\ynixt\.codex\RTK.md

## Scope

Build manual manga discovery, reading and downloads. The initial ports are ToonLivre and MangaFlix, distributed through independent
source repositories and installed by explicit user choice. Support multiple peer
repositories without an official/default origin or implicit installations. The
full-screen reader opens platform-produced outputs (final folder or CBZ verified by
its manifest) or reads online through the runner; it never opens external files.
The explicit chapter import (curator or above, `/import/chapters`) is the only entry
for external CBZ, ZIP or image folders: it validates them by real header and copies
them into new platform outputs registered as downloaded chapters of origin
`IMPORTED`, never as jobs, and only those outputs are ever read; output manifests
carry the downloaded chapter id and the chapter identity. A downloaded chapter is the
only record linking a chapter to its files (at most one per canonical chapter number of a
work, whatever the source or version; per chapter key, or source identity without a key, for a
chapter without a number); download jobs are only queue and history and can
be deleted without touching files, reading, progress, the reading API or webhooks.
Readers may open and read works registered in the server library, including online
reading when a chapter has no valid local download. Source discovery, access to
works outside the server library, downloads, server library changes,
interventions and source management stay curator or above. Each user keeps the
interface language and default reader preferences on the "Preferências" screen and
per-work customizations from the reader; "Configurações do servidor" stays admin; it holds every runtime setting,
including the "Runner" page (idle period, memory recycling, workers, solver slots
and idle period, the ordered list of challenge solvers, image overflow, quota, stalled
client time and runner update policy). Environment variables are limited to
`MANGA_SECRETS_KEY`, the JVM options, the development-only
`MANGA_RUNNER_COMMAND` and `MANGA_VIPS_COMMAND`, which never appear in the API or
the UI, `MANGA_BASE_PATH`, the deployment prefix needed before the first request (never
configurable in the UI, the API or the database, never read from request headers), and
`MANGA_PUID`, `MANGA_PGID` and `MANGA_UMASK`, read only by the image entrypoint before the
JVM starts (see "Data and runtime rules").
With a prefix, every route is mounted under it and anything outside answers 404;
the prefix is compared only through `applicationPath()`, the session cookie uses
`Path=<prefix>/`, generated links use the public origin plus the prefix, and
Angular addresses the server relative to `<base href>` (never `'/api/...'`).
Every role keeps its own reading progress
(state and position per chapter identity) and its own optional tracker connections
(MyAnimeList, AniList, Kitsu) with manual work links; reading progress and
tracker synchronization never change the library or manage sources. Each tracker
connection may also synchronize every linked work of its owner's personal library both ways
every 12 or 24 hours (off by default, the higher counter wins, never lowering one or creating
links), in its own thread, one work at a time, recorded when a run starts. Every read counter a
tracker exchange changes, locally or remotely, is logged with the username, the work, the
chapters and the reason, and each periodic run logs its start and end. Tracker
synchronization never admits downloads. Reading progress can admit downloads only
through the server's **Baixar enquanto lê** automation, when a curator or
administrator triggers its atomic batch admission.
Library works keep a
durable chapter list with a release date per chapter (the source's, else the day it was
first listed, fixed when it enters the list) and a predicted release date per work (the
latest release plus the median gap between its 5 latest chapters, at least one day, no
maximum), recomputed in the transaction of every list replacement. Administrators configure
**Atualizações automáticas** on a cron (every 12 hours by default, at most once a
minute), which check only due works their categories and skip options admit,
automatic downloads of discovered chapters and automatic removal
of read downloads and **Baixar enquanto lê**. In "Configurações do servidor", automatic
updates are configured in "Atualizações de capítulos", automatic downloads,
removal and **Baixar enquanto lê** in "Downloads e importação", and the refresh of every
repository index, which also updates the installed sources, in "Catálogo e repositórios".
Opening "Instalar nova fonte" runs the refresh too, without updating any source; curators
and administrators manage categories on their own page, assign works to them and
start a manual check; every role keeps its own webhooks. Administrators choose
default server categories in "Biblioteca" and every account chooses default
personal categories in "Preferências"; they are applied only when a work enters the
server library or a personal link is created (never to existing works, migrations or
restores), and afterwards they are ordinary categories.
Every role keeps its own reading API keys on the "Chaves de API" tab of
"Preferências"; the versioned reading API (`/api/reading/v1`, contract in
`backend/server/src/main/resources/reading-api/v1/openapi.json`, served with Swagger UI at
`/api/reading/v1/docs`) authenticates only with `X-API-Key`, serves only
local verified downloads and never reads online, admits downloads or records
progress, and keys never reach session routes. The OPDS 1.2 catalog with OPDS-PSE
(`/api/opds/v1.2`) reads the key owner's personal library with HTTP Basic, whose
user is always `opds` and whose password is a key with the `opds` scope (never granted
implicitly); it also serves only local verified downloads, answers 404 without a
challenge while the administrator's "Permitir OPDS" is off, and its options (progress,
marking on download, title state, CBZ media type, automations) belong to each key. Do not
add APK execution or Suwayomi.

- The scheduled refresh of the repository indexes (every 24 hours by default) is the only routine
  that updates sources by itself; never add a schedule of their own. Unless an administrator
  turns that off, leaving only manual updates, each scheduled run then starts, through the
  ordinary update operation, the newest compatible version that the registered repository of each
  installed source offers. It never installs a source, changes its origin or uses a repository
  whose latest query failed. A source with unfinished downloads waits without an open operation,
  since that would block its new downloads, and a version whose latest attempt failed or was
  cancelled is only tried again by a person. A manual refresh never updates a source.
- Roles are fixed (reader < curator < admin), without custom roles or permission
  flags. The application is single-instance.
- Curators and administrators own the server library; every role organizes its own
  personal library and categories. The reading API resolves works through the key
  owner's personal library.
- Scheduled chapter checks are the only periodic source query. Never trigger bulk or
  backfill source traffic, such as recapturing covers.
- Import suggestions never assign without the user's acceptance, and the import
  never adds titles of works outside the library.
- Reading API v1 only grows by additions; incompatible changes go to a new base
  path. Its IDs are opaque and never contain paths or job IDs, its links are
  relative (the server never guesses its public address) and every response is
  `no-store`. A download belongs to a work through the library link of its
  downloaded chapter, never by title, and the server never loads or runs API clients.

## Ownership

- TypeScript owns manga and image HTTP, image acquisition, User-Agent, CookieJar,
  session generations/revisions, rate limits, challenge classification,
  the challenge solver client, Chromium/Playwright, and human recovery. Standalone tools and the
  runner compose the same implementation. Standalone tools keep local package
  preparation and remote distribution in `packages/source-distribution`, which the
  runner never declares. The runner imports installed revisions read-only from
  `<packages root>/<hash>/` of the backend's immutable store and manages execution
  leases with the package lifecycle in `packages/source-packages`; package bytes
  never travel over the private channel.
- The runner is a Node child process of the backend, in the application container,
  talking only over stdin (commands), stdout (length-prefixed frames: one JSON
  header line, then raw bytes for image `chunk` frames) and stderr (logs, see
  below). It opens no port, takes no token and keeps
  no state between starts. Every start is a generation numbered by Kotlin: the end
  of the process or of the channel ends it, interactive operations of it fail
  retryably, background work returns to the durable queue within its retry
  budget and open interventions are lost; there is no reconciliation, snapshot,
  event cursor or `instanceId`. The handshake is `hello` (runner version, contract
  levels, supported `manifestVersion`s) then `welcome` (agreed level, generation,
  settings); the runner then uses only messages and fields of that level. Before
  importing any source the runner moves `console.*` and `process.stdout` to stderr
  and writes the protocol to the descriptor captured at start; any text outside
  the frame format ends the generation.
- The stderr of the runner, solver, workers and `verify-package` carries one
  `ProcessLogLine` JSON object per record (`v`, `t`, `l`, `m`, `ctx`, `tags`,
  defined in `schemas.ts` outside the `messages` table and independent of the
  agreed level). Kotlin validates each line, rate-limits it per process and logs
  it under a logger per role; any other line, invalid or cut JSON included,
  becomes sanitized `INFO` text and never ends the generation or counts as a
  contract violation. Origin and process label come only from Kotlin, never from
  the line. `ctx` comes only from the runtime (worker records travel to the main
  thread by RPC; raw worker output is never parsed), sources only set free tags,
  bounded in count and format, and the runner drops source records below `info`
  and budgets them per source.
- Kotlin supervises the runner (`STOPPED`, `STARTING`, `READY`, `DRAINING`,
  `BACKOFF`): the backend refuses to start unless one runner start completes its
  handshake at boot (retrying so a failing release can roll back first), then it
  starts it on demand (prewarming when search or online reading
  opens), stops it after the idle period unless an operation, intervention, live
  `readingId`, running download or chapter check holds a lease or the next
  scheduled need falls inside that period, kills it when the heartbeat stops while
  it has operations, recycles it by RSS only while idle and restarts it from the
  UI. In production the runner and solver run under their own fixed UID `10002`
  (with the package-reader group `10003`) through the setuid launcher of the image,
  never configurable, with an environment built only from the
  supervisor's explicit list (never `MANGA_SECRETS_KEY`) and no access to business
  SQLite, secrets, downloads or the backend's `/proc`; a container with
  `no-new-privileges` fails at start with a clear error. Beyond that, trusting
  installed sources is the user's responsibility: there are no per-source
  permissions or URL allowlists, and adding a repository warns about it.
- The runner main thread does the protocol, heartbeat, HTTP with CookieJar,
  sessions and per-source `RequestGate`, image streaming, acquisition references
  and the browser bridge; it never runs source code. Source code runs in one fixed
  pool of worker threads shared by all sources (default 2, minimum 1, maximum the
  JVM's `availableProcessors()`, never `os.cpus().length`); with 2 or more workers
  one takes only `interactive` work, and `interactive` work goes to the least busy
  worker, reserved or not, so it never waits for the reserved one while another is
  free. A worker's `HttpTransport` proxies the main
  thread, a stream the source returns unchanged is relayed by the main thread
  without passing through the worker, a deadline exceeded in synchronous code
  terminates and replaces the worker, and resizing drains surplus workers.
  Source slots (the SDK `RequestGate` of each origin) serve `interactive` requests
  first, but `background` keeps one request in flight (alternating on a single
  slot) and gets a start turn after at most three `interactive` ones; the class of
  each request comes from its operation, never from the source.
- Playwright, Chromium, Xvfb, x11vnc, the challenge solver client and human recovery
  run only in the separate `solver` process, started on demand per granted slot
  and stopped after its idle period; `extractor-runner` never imports Playwright.
  A source's `BrowserRequest.collect` and `validate` stay in the runner, driving a
  `BrowserPage` proxy that Kotlin relays to the solver. Cookies and pages obtained by the
  solver reach the runner only through one-use delivery files in the runtime
  volume; the runner is the only CookieJar writer and neither cookie values nor pages pass
  through the JVM. x11vnc listens on a unix socket restricted to the application
  group, started only during an intervention, and Kotlin bridges the noVNC
  WebSocket to it directly with the intervention, session and generation checks.
- Kotlin buffers every image operation in a bounded memory window and never waits
  for an HTTP client while reading the runner. With overflow enabled the excess
  goes to a temporary file in the backend's own directory (cleared at start,
  deleted when the response ends, never served to another request) within the
  overflow quota; with overflow disabled or the quota exhausted Kotlin sends
  `pause`/`resume` for that operation. A client that stops reading for longer than
  the configured time cancels the operation. Downloads write chunks straight to
  staging. Interactive chunks go first in the runner output.
- Kotlin owns the durable queue, admission, retries, cancellation, SQLite,
  staging/reconciliation, image processing, final folders/CBZ, and application API.
  For source execution it holds opaque references and public status only.
  Kotlin also owns repository URL normalization, distribution HTTP, declarative
  index/manifest parsing, private distribution headers, package acquisition,
  static archive validation, immutable package storage and installed revisions.
  Kotlin owns reading progress and tracker integrations: OAuth state, token
  exchange and renewal, tracker HTTP, private tracker credentials, work links and
  progress reconciliation, behind an application port with one adapter per
  provider. Tracker traffic never goes through the runner or Angular.
  Kotlin owns chapter check scheduling, the chapter list diff, the canonical
  chapter number, library automation and webhooks: templates, private header
  values and webhook HTTP delivery. Webhook traffic never goes through the runner
  or Angular.
  Kotlin resolves outbound HTTP proxy policy per category and installed source.
  `configure-network` is the runner's sole source of outbound routing. It must
  reject source operations until it has that source's route. The process
  channels, the solver process's calls to challenge solvers and the VNC socket use direct
  internal connections. Kotlin constructs those outbound clients in
  `infrastructure/http/OutboundClient.kt`. Its only additional HTTP caller is
  `HttpOutboundProxyProbe.kt`, which uses the same client builder for a HEAD
  request to the runner release origin.
  Never add a second CookieJar, manga or image HTTP client, source page parser,
  challenge solver, or browser controller in Kotlin. The only Kotlin HTTP clients
  are repository distribution, runner releases, trackers and webhooks.
- Never add a durable download queue, admission or retry policy in Node, nor a
  parallel scraping implementation in scripts, tests or the backend. Keep exactly
  one download coordinator and one separate processing worker in Kotlin.
- A source parser never owns Playwright or CDP, and rejecting a browser collector
  never navigates again by itself. Sources parse HTML with the SDK helpers, never
  bundled parsers; SDK, runtime and testkit contract archives are versioned
  together. Kotlin keeps the one challenge solver queue: each slot is a solver
  process, granted to a runner `need-solver` request (standalone tools keep a
  private in-process queue with one slot). Every automatic recovery attempt, one per
  challenge solver tried, every page a solver delivers and every browser of a solver for a check of a site takes a slot, every runner command declares its wait as `interactive` or `background`,
  interactive waits go first and consume their operation deadline, background
  waits have no queue deadline, a running resolution is never interrupted, a limit
  change applies without restart, and Kotlin cancels the runner operation when it
  stops waiting. Once an intervention reaches its human phase, the operations
  waiting on it follow the intervention's own deadline, never their own.
- The SDK uses the same Cloudflare interstitial markers for HTML, JSON and images.
  A Cloudflare-branded error page or an ordinary HTTP failure never starts recovery.
  The interstitial title and a Turnstile placeholder alone do not identify a challenge.
  Challenge recovery offers the manual browser only after it finds a challenge on
  the page. If replay exposes an unrelated error, that operation ends with its own
  failure. A source's explicit reader verification keeps its own browser criterion, which a person meets in the
  verification browser, or its automatic way in the browser of a solver (see below).
  The runner checks its host's ability to provide a remote display before admitting
  a manual intervention. Without one, automatic recovery can still run, but it never
  publishes a verification; operations that require a person fail with `BROWSER_UNAVAILABLE`.
  If the source challenges the automatic replay and there is no manual display,
  the operation reports `CHALLENGE_REPLAY_BLOCKED`.
- Challenge solvers are one ordered list of up to 8 (`challenge_solvers`) that only Kotlin owns. The `service` of each
  says what its address speaks: `TRAWL` (the FlareSolverr `/v1` protocol and trawl's own browser sessions) or
  `FLARESOLVERR` (any service of that protocol alone). Its `scopes` say what the administrator uses it for:
  `CHALLENGES`, `PAGES` (needs `CHALLENGES`) and `SITE_CHECKS` (only `TRAWL`); at least one, and a solver is never used
  outside them. A migration or a restore never turns `SITE_CHECKS` on by itself. `need-solver` names the ones the verification already tried
  (`exclude`), Kotlin picks the first enabled one left with the scope when the slot is granted and names it in the answer, never
  its address. `StandaloneRecovery` goes on to the next when one fails and when the site still challenges the real
  operation with its solution, whether or not it met a challenge; each is tried once per verification, always in
  the administrator's order. An interactive wait gives each attempt an equal share of the time left among the
  solvers still to try. The refused `cf_clearance` is never sent to a solver. Each attempt is logged with the
  solver's name, its use and its outcome, never with an address, cookie or page. A verification no solver was used for
  is logged with the reason (only a person can do it, no solver for the checks of a site, a `fixed` User-Agent).
- A check the site itself asks for one action, such as the Turnstile of a reader, passes without a person only through
  the `automatic` way its source offers beside `collect` (`BrowserRequest.automatic`, SDK 1.3.0) and a solver with
  `SITE_CHECKS`, since level 1.5. One browser of that solver does it from the first page to the site's last answer:
  never take a token out of it, or send what the site expects of its own page from outside. The browser opens with the
  cookies and route of the source's session (Cloudflare's only when the session already has its User-Agent), so the site
  sees the same visitor; never start another session to get around a limit of a site. What is specific to a site stays
  in its source package; the host only offers `goto`, `evaluate` and `pass`. On success its cookies and User-Agent
  become the session's together, as a solution's do, before the source gets the result, and the worker learns the new
  generation before that answer. A solver that fails before `pass` leads to the next one; after `pass`, only to a
  person, because sites count the checks left unfinished. Whatever ends it closes the browser session.
- Operations that name the same private reference of a source run its code one at a time, in any worker, each from what
  the previous one left, also when it failed (`ReferenceTurns`); the images themselves still go out together. A site may
  give the address of one page at a time, good for one request, and then only opening the chapter again, with another
  check, gets back from an address used twice. A download opens a chapter again at most twice for pages it can no longer
  fetch, spending the attempts of the chapter and not of each page.
- `SOURCE_LIMITED` is a wait the site imposes on its visitors, with `pausedUntil` when the site says until when (at
  most 24 hours ahead). It never opens a verification and is never retried before that time by itself: the download
  returns to the queue until then, spending one of its attempts, across restarts, and fails without a time; the later
  chapters of that source wait behind it. The API answers 429, a chapter check skips the rest of the source, and only a
  person's **Try now** goes before the time. The source keeps the time in memory and answers without a request.
- The shared User-Agent is always the challenge browser's, the Chromium of the image, sent in `RunnerSettings`,
  without which the runner refuses source operations; no solver is asked for its own. The User-Agent of a solution
  belongs to the session it solved, persisted with its cookies until the network route changes, and never reaches
  another source or a browser: before one opens for a person or a source's criterion, and after every solver was
  refused, the session returns to the shared one, dropping only Cloudflare's cookies; an automatic task opens with
  the shared one and without those cookies, leaving the session as it is. Work of the source goes on through the
  generation a solution starts or ends: only `configuredGeneration` ends an operation, and a request that left with
  the replaced identity is repeated. An administrator may give a source a
  User-Agent of its own (`fixed`), which its requests and challenge browser use and which skips the solvers. No
  `MangaHappiness` User-Agent exists.
- Pages a solver delivers are the only source traffic outside `ChromeWire`, for the sources an administrator allows
  (`source_page_delivery`, off by default), after every solver was refused and before a person. It belongs to the
  automatic phase. `PageDeliveryTransport` always sends the request itself first and asks the first solver that
  opened the site and has the `PAGES` scope only when the site challenges it, for 20 minutes of the same generation and origin. Only a `GET`
  or a form `POST` without headers the solver would drop is delivered, never an image; the session is never declared
  ready, Cloudflare's cookies never move in either direction, and a page that fails, is the challenge itself or
  exceeds 8 MiB is a failure, never an empty result. The verification ends `RESOLVED` with `PAGES_DELIVERED`.
- The runtime owns the language of a source everywhere it reaches a site: `ChromeWire` replaces the
  source's `Accept-Language`, and verification browsers and automatic tasks open in the same languages
  (`browser-languages.ts` of `source-runtime`, sent to the solver as `language` since level 1.3), with the
  value a Chrome in that language sends. Sites compare them, and some send other languages to another
  address. A source of no single language keeps the `Accept-Language` it sets, or asks for English.
  A challenge solver has one language for every site (trawl's is its container's `BROWSER_LOCALE`), never settable per
  request.
- Challenge cookies only work from the address that obtained them, and a solver or the
  challenge browser may leave by another IP family than the runner. While a site still
  challenges the replay, `StandaloneRecovery` repeats it from each IP family of the host
  (`AddressFamilyTrial`) before it blames the site or asks for a person. The family that gets
  through stays in the session, persisted with its cookies until the network route changes,
  and `ChromeWire` prefers it for every direct request, falling back to the system's choice
  when no connection opens. Never force one family for every source, and never try families
  through a proxy.
- Source traffic (pages, APIs, images and recovery validations), in the runner and
  standalone tools, leaves through the `ChromeWire` of `source-runtime`: the native
  impit client, pinned exactly, with the TLS and HTTP/2 handshake of the browser the
  session User-Agent claims (the newest impit profile at or below its version, none for
  a User-Agent of no known browser). `DefaultHttpTransport` keeps cookies, limits,
  redirects, generations, proxy and challenge detection behind the SDK's `HttpWire`
  port; the SDK alone keeps Node's `fetch`. The runtime owns the client hints:
  `sec-ch-ua*` derive from the session User-Agent and replace a source's, and every
  header an impit profile would add by itself is sent empty, which drops it. The runner
  loads impit before `hello` and in the manual `search` and `pages`; when it cannot, it
  logs the expected version, platform, architecture, libc and load error and exits with
  70, never using another client. The image provides impit and the binary package of
  its architecture in `/opt/manga/node_modules`, outside the runner bundle, as it does
  Playwright (`MANGA_IMPIT_ENTRY` for a release); `runner-engines.json` records its
  version and releases declare `engines.impit` for the installed minor.
- A source declares what a request is for with `HttpRequest.destination` (`document`,
  `empty`, `image`) and its page with `initiator`; the SDK transport then owns the
  fetch metadata (`Sec-Fetch-*`, `Upgrade-Insecure-Requests`, the browser `Accept`,
  `same-site` by the public suffix list through `tldts`) and sends the `Referer` under
  `strict-origin-when-cross-origin`. It never guesses a destination: a request without
  one keeps the source's headers. `fetchImage` and the default `getCover` declare
  `image`.
- Never run install scripts, dependency installation or compilation of source
  packages on the server. Sources may bundle pure-JS npm dependencies at publish
  time (with their notices) but get the SDK from the host, and native addons
  (`.node`) are refused by the static validation of the SDK and Kotlin. The runner
  loads only paths inside the read-only packages root, refuses URLs, checks
  compatibility, exports and manifest before use, and a revision is verified by a
  disposable `runner verify-package` process before activation. Every TypeScript consumer uses
  the SDK's `parseSourcePackageDeclaration`, `sameSourceManifest` and
  `selectPackageSource`, and Kotlin mirrors those static checks. Commit a source
  update only after the verification process confirms it; revocation closes the
  revision's resources in a running runner before removal completes and needs no
  runner when it is stopped. A failed repository query keeps the last
  valid catalog. The installed source list comes from durable installations, never
  from a runner call per request.
- Increment `manifestVersion` on any incompatible manifest or SDK API change. Code
  SemVer, index format, archive format and runner protocol version independently.
  A source may declare `minimumSdk`, a SemVer version without a pre-release
  suffix. Repository offers, archive declarations and source exports must agree.
  The backend blocks an installation or update when the active runner's SDK cannot
  satisfy that minimum and keeps the installed revision. The runner advertises its
  SDK version in `hello` when requested by the supervisor. Older runners that
  cannot exchange the new manifest field continue to serve sources without it.
- Upstream (Tachiyomi/Mihon) identities are converted only by the source's
  optional `upstreamIdentity` function (`toLocal`/`toUpstream`), declared by the
  `upstreamIdentity` capability as `offline` or `online`; Kotlin never interprets
  source URLs. The runner executes it through the `upstream-identity` operation of
  the private contract: `offline` runs on a fresh instance whose context has no
  HTTP transport, browser or session (any access fails with
  `UNSUPPORTED_CAPABILITY`) and takes batches of up to 500 works; `online` uses the
  bound source with its session, limits, cancellation and interventions. Results
  are candidates the backend confirms through details and chapter lists, and
  `toUpstream` answers `null` instead of an approximate URL.
- `ChapterNumber` is the only chapter-number interpreter; the server sends
  `readingOrder` and the frontend never orders chapters.
- Angular owns management screens and calls only the Kotlin application API,
  including its authorized intervention entry point. It never calls the runner.
- `packages/runtime-protocol/src/schemas.ts` is the only definition of the private
  process contract (runner and solver). Kotlin validates every JSON frame header it
  exchanges with them, by message type and agreed level, against the generated
  copy in `backend/infrastructure/src/main/resources/runner-contract/v1/`. Never
  edit that copy by hand: change `schemas.ts`, run
  `rtk proxy npm run runner-contract:sync` and commit both.
  `rtk proxy npm run runner-contract:check` must pass. Declare every message type
  either side writes in `schemas.ts`; the backend coverage test fails for a type
  the contract lacks, and a level only grows by additions. The current
  supported levels are `1.0`, `1.1`, `1.2`, `1.3`, `1.4` and `1.5`. A receiver validates a `welcome` by the level it names. A field or browser action a level adds to an
  existing message gets a level-suffixed schema (`Chapter12`) that only that level's catalogue
  names, so earlier schemas keep their bytes except for the levels a `welcome` may name; whoever
  writes at an earlier level drops those fields (stored chapter references included) and never
  asks for methods or actions it lacks. Validate outgoing
  messages before writing and incoming ones before use; image bytes travel only
  in `chunk` frames bounded by the contract, outside schema validation but with a
  validated header. A violation is the non-retryable `RUNNER_CONTRACT_VIOLATION`;
  log only direction, message type and pointer/keyword pairs, never payload
  values or validator messages, rate-limit repeats and never fetch remote schemas.
- Channel failures and a runner that cannot start become a sanitized, retryable
  `RUNTIME_UNAVAILABLE`, never the exception, frame or cause. Repository validation
  failures answer 422 and runner unavailability 503; Angular never shows upstream
  bodies or server diagnostic prose. A stopped runner is `STOPPED`, never
  unavailable or incompatible.
- Runner releases come only from the project's release origin, following
  redirects only to its asset host and sending no credentials. A release is used
  only with a valid SHA-256 and an Ed25519 signature checked against the public
  key in the image, is stored immutably by hash, and is eligible only inside the
  backend's semver range, for the image's Node and Chromium, for its impit when the
  release declares one, and for every installed `manifestVersion`; the highest eligible one activates on the next
  runner start, three failures before the handshake or crashes in a short period
  roll back and reject it, and the runner bundled in the image is never removed.
  The origin is a build constant (`manga.runner-releases.*`, no environment
  variable) and a development `MANGA_RUNNER_COMMAND` disables releases. The update
  policy (`OFF`, `NOTIFY` by default, `AUTOMATIC`) checks every 12 hours with
  jitter; `OFF` never contacts the origin automatically, `NOTIFY` downloads
  nothing before the administrator's choice and `AUTOMATIC` installs only a release
  newer than every one stored, so a manual return to an older version stays.

## Allowed dependency matrix

| Module                         | Allowed project dependencies                                                      |
| ------------------------------ | --------------------------------------------------------------------------------- |
| `packages/extractor-sdk`       | None                                                                              |
| `extensions/pt/*`              | `extractor-sdk`; explicitly published source helpers only                         |
| `packages/source-runtime`      | `extractor-sdk`; sessions, recovery and standalone contexts only                  |
| `packages/source-packages`     | `extractor-sdk`; package lifecycle shared by the runner and standalone tools      |
| `packages/source-distribution` | `extractor-sdk`, `source-packages`; standalone-only preparation and distribution  |
| `packages/runtime-protocol`    | None; versioned wire schemas only                                                 |
| `packages/extractor-runner`    | SDK, runtime, packages, protocol; no concrete sources, distribution or extraction |
|                                | (`runner` never imports Playwright; only the `solver` entrypoint does)            |
| `packages/extractor-testkit`   | SDK, runtime; caller-supplied factories                                           |
| `frontend`                     | Its application API client; no runtime or extension imports                       |
| `backend/domain`               | No framework or other project modules                                             |
| `backend/application`          | Domain; defines ports                                                             |
| `backend/infrastructure`       | Application and domain; implements ports including repository distribution        |
| `backend/server`               | Application, infrastructure, domain; composes Ktor                                |

External dependencies do not grant permission to bypass these boundaries.
Extractors must not depend on the backend, Angular, SQLite, the production runner,
business storage, or application globals. The SDK must remain usable without the
production runtime. Controllers call application use cases, never SQL or source
logic. Domain/application must not depend on persistence libraries, web
frameworks, storage tables, JDBC, or runner wire models.
Record structural decisions, once they are permanent rules, in this file; do not write
architecture decision records. Enforce boundaries in build checks, and record any
exception to this matrix here and in the checks.

## TypeScript package layers

Every package under `packages/` except `runtime-protocol` mirrors the backend
folders, one role per folder, with tests next to their module and nothing else in
`src/` but `index.ts`:

- `domain/models/<concept>/`: types, errors, entities and stateful domain objects;
  no free functions.
- `domain/services/`: pure business rules.
- `application/models/`, `application/ports/` (non-persistence ports),
  `application/stores/` and `application/repositories/`: interfaces and types only.
- `application/services/`: use cases only, called by inbound adapters.
- `infrastructure/<area>/`: outbound adapters; any class implementing a port, store
  or repository goes here, even an in-memory one.
- `composition/`: inbound adapters (HTTP, WebSocket, CLI), facades and wiring, the
  package counterpart of the backend `server` module.

Place a module by its role, not by what its imports would allow, and split files
that mix roles. As in the backend, each exported type has its own file named with
the kebab-case of the type (`ImageTransferService` in `image-transfer-service.ts`),
and that file exports nothing else; related functions or constants share a file
named by their concept. Dependencies point inward. Domain imports only itself and the SDK,
plus `node:crypto` in domain services. Application uses values from the SDK,
`runtime-protocol` and `source-packages`, other allowed workspaces and Node
built-ins only as types, and as Node values only `node:crypto`, `node:events`,
`node:timers/promises` and `node:util` in services. Each `index.ts` lists its
public exports by name, never `export *`. After a reviewed change of a public
surface, run `rtk proxy npm run public-api:sync` and commit
`packages/<name>/public-api.json`. `rtk proxy npm run architecture:check` runs the
layer and role rules and `public-api:check`. Runner sources never import
`node:zlib`, the runner and `source-packages` never use the SDK repository-index
API, and `runtime-protocol` never uses `export *` either.

## Data and runtime rules

In `backend/application`, put stateful persistence and cache ports in
`app.mangahappiness.application.stores`, aggregate repositories in
`app.mangahappiness.application.repositories`, and use-case services in
`app.mangahappiness.application.services`. Use one class or interface per file
in those packages. Put each Kotlin domain or application model type in its own file
named after the type, under `domain.models.<concept>` or `application.models`, and
domain rules in `domain.services` as `*BusinessService`.

Use textual stable IDs in domain and API contracts, including upstream 64-bit IDs.
Use a single `Int` primary key per table and preserve JSON-serializable
opaque chapter/page references. Stream image bytes with cancellation and
backpressure. Do not serialize images as base64 or treat challenge HTML as images.
Keep cookies and Chromium profiles in the runtime volume, never business SQLite,
public events, frontend responses, logs, or Git. Session readiness requires real
operation validation. Persist queue admissions before execution; use short DB
transactions and atomic staging promotion. Preserve originals on processing failure.
User sessions are application authentication, distinct from source CookieJars:
they live in business SQLite (`users`, `user_sessions`) as SHA-256 token hashes,
and the token travels only in the HttpOnly `manga_session` cookie, never in
responses, logs, events or URLs. Every new API route or WebSocket path declares its
minimum role in `RoutePolicy` (backend/server); the coverage test fails otherwise.
Authorization, the deployment prefix and every path comparison use the segments Ktor
routing compares (`routingSegments`: empty segments dropped, each segment decoded on its
own), never the raw path, so `//api/users` or `/%61pi/users` need exactly what
`/api/users` needs; an `/api` request no rule declares answers `404` (`405` for a declared
path and another method) before routing, and the coverage test checks every route under
those spellings.
Reversible secrets (distribution headers, tracker clients, tracker tokens, API
keys, webhook header values, proxy credentials and second-factor TOTP secrets) live only in business SQLite, encrypted with AES-256-GCM under the
`MANGA_SECRETS_KEY` environment variable and bound to their row; never in loose
files, logs, events or ordinary responses. A missing or wrong key stops startup.
Only the explicit repository editing endpoint returns header values, only the
owner's webhook editing endpoint returns webhook header values and only the
administrator tracker client endpoint returns client ids, all with
`Cache-Control: no-store`; tracker client secrets and tokens are never returned.
The automatic backup password (`backup:password`) is a reversible secret too and is
never returned; a manual backup's password is used for that file only and never
stored. The only
other exit of reversible secrets is an administrator backup that includes the
"Segredos internos" group: its `secrets.json` holds them decrypted with their AAD
labels, protected only by the backup file's optional password, and a restore encrypts
them again under the destination key.
Reading progress, tracker data and webhooks are deleted with their user.

Backups and restore:

- A backup is a `.mhbackup` file: magic bytes, the format version and an open JSON
  header (application and Flyway schema versions, date, origin, groups, encryption
  and KDF parameters), then a ZIP body with `business.sqlite`, `sources.json` and,
  with the secrets group, `secrets.json`. Without a password the header carries
  the body SHA-256; with one the body is AES-256-GCM in 64 KiB STREAM segments
  (random nonce prefix, counter and last-segment flag, header as AAD) under an
  Argon2id key whose parameters are in the header and whose derivation shares
  the password hasher's concurrency limit. A format version never changes: version 1 holds only
  business data and version 2, written only for a backup with the covers group, also `covers/<library
id>.<extension>` entries.
- Backups contain only business SQLite data and, with the "Capas" group, the stored covers: never
  downloads, chapter thumbnails, source packages, runner releases (their table is excluded), user sessions, CookieJars,
  Chromium profiles or the runtime volume; runner settings belong to the
  "Configurações do servidor" group.
  Every table belongs to a backup group or is always excluded, and a test fails for
  a table without one. "Capas" needs the server library, is never selected by default (a schedule
  included) and does not count for a file "with every group"; a cover missing from the disk leaves the
  backup with its row, and a restore refuses a file whose covers are not exactly what their rows say. "Usuários" is optional; the groups kept per account require
  it. Sources are kept as references (source, repository, version, hash), never as
  packages.
- A restore applies every group the file contains, and only those. The restored
  database starts from the safety copy of the live one; each group of the file
  replaces its tables by the stable key the table plan declares: rows absent from
  the backup are deleted (`ON DELETE CASCADE` takes their dependents, in kept groups
  too), matching rows are updated in place keeping their numeric id, new rows are
  inserted with numeric references mapped through stable keys, and a table without
  a key is replaced as a whole. A test fails for a table referenced by id or from
  another group without a unique stable key. A file with every group also clears
  the live execution state. The download of a work the restore removes is always
  deleted. Only the sessions of accounts removed, disabled or with another password
  hash end; the restorer may keep their own account (and the account groups they
  choose) when the file lacks it and has no account with its username. Without
  "Segredos internos" the restorer chooses to keep or delete the current secrets of
  the restored rows (default delete), and in the sources step to keep or uninstall
  the installations the backup does not list. A result without an enabled
  administrator is refused before anything stops.
- A restore runs as a durable session in its work folder (never in the database it
  replaces) and changes nothing before the confirmation, except source
  installations the administrator confirmed. Applying it stops the queue and
  schedulers, keeps one local safety copy (with links to the stored covers), writes the restored
  database with a completion marker and stops the process; at the next start, before Flyway, the
  backend swaps the files (with `-wal`/`-shm`) and the covers folder when the file has them, recreates `secret_key_check` and
  deletes the excluded outputs. Without a complete marker nothing is swapped.
- Direct JDBC and native SQL (`VACUUM INTO`, opening the snapshot, deleting excluded
  rows, reading and writing secrets in the copy) are allowed only in
  `backend/infrastructure/.../infrastructure/backup/sqlite`, the single exception to
  the persistence rules below; `architectureCheck` enforces it.
  Package transfers carry verified file bytes, a bounded relative-path inventory
  and declarative identity, hashes, sizes and revision. Origin
  URLs, distribution headers, and filesystem paths stay out of the runner transfer.

Transactions and the queue:

- Never run network, runner, browser, file-processing or file-deletion work inside
  a business transaction. Commit a state change together with its durable queue
  event, and check revisions, operation owners and page leases in that same
  transaction. Start every write transaction by updating the singleton writer row,
  and read queue data with its event cursor in one transaction.
- Attempts complete conditionally and have bounded retry budgets; a late result is
  accepted only when it matches the user's intent and the operation identity.
  Settings limits apply to new admissions only, and output options are immutable
  job snapshots.
- Keep opaque source references on the server; Angular receives only stable text
  IDs and public summaries. Every SSE (re)connection gets an authoritative snapshot
  or invalidation, and events are filtered by minimum role.
- Keep acquisition grants and handles as private context state, never in public
  page JSON; never store image bytes or a persistent download queue in the
  reference store, and treat a lost reference as an explicit re-resolution outcome.

Files and outputs:

- The image entrypoint starts as root and refuses, before the JVM starts, a start without
  root (`user:`), non-numeric ids, `MANGA_PUID` of `0` or `10002`, `MANGA_PGID` of `0`, `10002`
  or `10003`, and a `MANGA_UMASK` that is not octal or removes any owner access or the group's
  read and traversal. It then runs the JVM as `MANGA_PUID:MANGA_PGID` (`10001` by default) with
  the extra group `manga` (`10001`), which reaches the runner launcher and the VNC sockets.
  `10002` (runner) and `10003` (package readers) are reserved and never configurable.
- The business volume root is `0710` owner:`10003`: `data/` (`0700`) holds everything only
  the backend reads (database, backups, covers, restore, staging, overflow, conversions), and
  `source-packages/` and `runner/` (`2750` owner:`10003`) what the runner reads. The package
  store and the runner releases give every revision `0750` folders and `0640` files whatever
  the umask. In the downloads volume the backend writes only inside `library/` and
  `staging/` (outputs being built or rewritten live in `staging/.processing/`), which the entrypoint gives to `MANGA_PUID:MANGA_PGID` without access for other
  users and never recursively; it never changes the mounted folder itself.
- Reject symbolic links, junctions/reparse points and path traversal, and limit
  cleanup to owned work directories and known partial outputs. Installed packages
  contain no links. Publish package files atomically under their content hash, store
  content once per hash and keep it while any installation, candidate or transfer
  references it.
- Never store image bytes in SQLite. Read image sizes from headers without decoding.
- Only libvips transforms images (cropping, format conversion); the JVM never
  decodes pixels and has no ImageIO fallback. libvips is mandatory: the backend runs
  `vips`, `vipsheader` and `manga-vips-split` (prefixed by the development-only `MANGA_VIPS_COMMAND`, which runs
  them in the `vips` container of `docker-compose-dev.yml`) and refuses to start when it
  cannot read JPEG, PNG, GIF, WebP and AVIF, write JPEG, WebP and PNG or verify a split.
- An output's files are checked against every SHA-256 of its manifest only when the platform
  promotes or adopts it (a download, an import, a rewrite, the choice among candidate copies)
  and by the explicit **Checar SHA-256** of a downloaded chapter (curator or above). Chapter lists
  of the reader, the reading API and OPDS come from the downloaded chapter records and never open an
  output; reading a chapter's pages checks only its structure (the manifest names the downloaded
  chapter, the files have its names, order and sizes, nothing is a link) and never hashes a page,
  and a chapter whose output no longer matches it is listed with no pages to read. A failed
  check is reported with the mismatching pages and offers to download the chapter again; it
  never hides or deletes the chapter.
- Each work has one folder under `library/`, `<work name> [<library id>]`, recorded in
  `work_folders` when the work first needs it. Its name never changes afterwards, whoever renames the
  work and whatever its source becomes: the id in it names the work. A work outside the library has a
  provisional folder, and its chapters join the work's folder once when it enters the library. The
  `Series` of every `ComicInfo.xml` in a folder is the work name the folder was created with, also
  for later chapters. Nothing looks for chapters out of place: the ones that need a place wait in
  `work_folder_moves`, filled once for every chapter by the migration from the previous `manga-…`
  layout and later only by the transaction (admission, source migration, choice of a copy, restore) that
  leaves a chapter in another folder. `WorkFolderService` moves each one once, without copying or
  overwriting anything, removes only empty folders and does nothing while the list is empty. Never add
  a loop or a periodic check for it. The tables describe this server's disk: they stay out of backups,
  a restore keeps `work_folders`, and `OutputLayoutBusinessService` is the only definition of the layout.
- A new download or import of a number replaces the previous one. Copies that already share a
  number wait in `download_candidates` until `DownloadCandidateReconciliationService` compares their
  files: the most recent intact copy stays (the most recent one when none is intact), the others are
  deleted and logged, and nothing is decided while the storage cannot be read.
- Delete outputs only of downloaded chapters, at their relative path under
  `library/`, without links and when the manifest names the downloaded chapter
  (`downloadId`); delete the file before the record,
  keep the jobs as they are and never add a "files removed" status. An output that
  loses its record by a replacement, a duplicate or a work removal is recorded in
  `output_removals` in the same transaction and deleted outside it, never while a
  downloaded chapter with its id exists. Automatic removal deletes only final files.
- Call libvips with concurrency 1; on failure remove incomplete crops and keep the
  original, and kill and wait for the subprocess before cleaning up. A tall page is
  inspected and decoded once by one `manga-vips-split` subprocess in each processing
  pass, including any recoverable JPEG fallback for its parts.
- The format each image is written in is decided only by `ImageEncodingBusinessService`
  (`writeAs`, `partEncoding`, `jpegFallback`) and written only by `ImageEncodingWriter`
  and the split of `ImageTransformer`, for the maintenance, downloads, imports and the
  real-time conversion. A target converts only images whose real format is in its
  source filter and differs from the target; a page outside the filter behaves as
  "do not convert", split parts included (JPEG 100). Downloads and imports convert
  before promotion following the job's immutable `OutputOptions` (encoding and
  filter, NULL meaning all formats), and the manifest records no encoding. A failed
  whole-image conversion saves the chapter unconverted with a warning; a split part
  that cannot use the target sends that page's parts to JPEG.
- The chapter import reads archives in place without extracting them, enforces its
  entry, size and ratio limits, rejects unsafe paths, streams uploads to disk and
  parses XML without DTDs or external entities. `ChapterAdoptionService` is the only
  path from an import item to a downloaded chapter: promote before registering, and
  a replacement registers the new output before the old one is removed. A restore
  registers downloaded chapters only in the restored copy, through the backup
  adapter (outputs it assigns by hand are promoted by `ChapterOutputAdoption`), and
  never creates or rewrites jobs. The manifest `chapter` holds no paths, URLs or
  credentials, and manifest `version: 1` stays additive, names its downloaded chapter
  only in `downloadId` (never the job) and must match its downloaded chapter in that id and in the
  source, work and chapter ids; the number and the key it records are those of when it was made.
- A chapter import is a private draft of its owner (several at once) until it is confirmed; then
  it waits in one server queue that every curator and administrator sees and controls (move, pause,
  resume, cancel), applied one import at a time in queue order by a single dispatcher, with the
  analysis on its own thread. Pause and cancel take effect between chapters, a cancellation keeps
  what it imported, the running import stays first, and only idle drafts expire. Finished imports
  stay in the history until removed, which never touches downloaded chapters. The uploaded files of
  every pending import, drafts included, share one space limit set in "Configurações do servidor".
- `ChapterArchiveWriter` is the only CBZ writer, shared by download promotion and
  output rewrites. A container conversion (folder to CBZ or back) changes only the
  downloaded chapter's path (by the `.cbz` suffix, in the same work folder) and
  format, committed by the record's conditional update under the downloaded chapter
  guard; `ChapterOutputRewriter`'s `container.json` marker and startup recovery
  complete or undo an interrupted switch, and the old output is deleted only after
  the record points to the new one. It never changes the "Salvar como CBZ" setting.

Library, chapters and reading:

- The snapshot of a library work holds only what its source said. What a person chose (**Editar obra**,
  or a value kept in a migration) stays apart: `kept_title` and `kept_description` (empty for none,
  NULL follows the source), `server_library_covers.chosen` for the cover. `libraryEntryOf` is the only
  place where the chosen name and description replace the source's, and `LibraryEntry.metadata` tells
  them apart; a source refresh never changes them and starts from `sourceSnapshot`. Chapter numbers are
  recognized with `Manga.recognizedTitle`, the source's title, so editing never changes numbers, keys,
  progress or downloads. An edit carries `metadata_revision` and a mismatch is a 409, never an overwrite.
- Alternative names live in `server_library_titles`, once per work by the form
  `WorkTitleBusinessService.folded` compares, the only definition of how searches compare names. The
  source's names follow each refresh of the details and each migration, never a query of their own; a
  source name a person removed stays recorded as removed, and a name a person replaced becomes an
  alternative one. Every library search matches the shown name or any alternative one from columns;
  searches of a source or a tracker use an alternative name only when a person chooses it.
- An uploaded cover is recognized by its content, never its name or declared type, and limited to
  8 MiB while it is read. A chosen cover is never replaced by a source on its own; refreshing it,
  adopting the new source's in a migration or deleting every cover returns the work to the source's.
- Only an explicit library admission creates membership; guard conditional updates
  with the membership or binding revision. Allow at most one installed origin per
  textual source ID; reinstalling requires explicit rebinding and new jobs.
- Library searches and lists (the reading API catalog, OPDS, the library pages) choose, order and
  page works from database columns only (`title`, `source_cover`, the alternative names, the NSFW
  classification) and link covers from their records: they never parse a work's snapshot or look at a
  file. Every write of a work's snapshot writes `title` and `source_cover` in the same statement.
- Keep discovery results in bounded process memory, never in business storage;
  catalog expiry never affects jobs, history or outputs.
- Every replacement of a library chapter list goes through one pure domain diff. An
  empty source list is a failure, vanished chapters stay marked unavailable, and
  first or migrated lists are baselines without discovery, event or download.
  Never auto-admit baselines or reposts. Persist a check run and its planned works before
  it starts, never overlap runs, skip the rest of a source after an intervention and never
  retry in a loop. Each cron time is attended once: times missed while the server was down
  make one run, a time that comes during a run waits as one pending run, and an automatic
  run a restart interrupted resumes with its unchecked works. **Verificar agora** uses the
  automatic selection; only the work page buttons and the retry of failed works ignore its
  rules, and opening a work queries its source only when it is due and its list outlived the
  details TTL.
- A library work last read by another revision of its source keeps references the installed one may
  not understand, so they are never used: a download, the refresh of a single part and **Baixar
  enquanto lê** first read its details and chapters again, once (`SourceService.renewed`). Updating a
  source never queries its works by itself, and readahead waits for that query outside the reader's
  request.
- A work whose latest check failed keeps one pending error in `library_update_errors`, recorded
  in the transaction of its run item and deleted in the transaction that updates its chapter
  list by any path, migrates the work or removes it (never by a refresh of the details alone).
  The work whose query met a block is skipped, and no error yet, only while a person can still
  solve its verification: any end but `RESOLVED` turns the run item and the pending error into
  a failure, and a block without a verification fails at once. The other works of the source
  stay skipped and never get an error from that block. "Erros na atualização da biblioteca"
  (curator or above) lists, retries (one manual run of just those works) and clears them, its
  bulk actions follow its filters, and the table stays out of backups. The API sends only the
  code and HTTP status of a failure; Angular explains them.
- The chapter import is the only creator of local chapters: entries of a work's list for a
  chapter its source does not list, created with their imported downloaded chapter in one
  transaction, when no listed chapter has the item's number (the review fills one in with the
  recognized number and a name: an archive's `ComicInfo.xml` `Title`, else the chapter name read
  from the item; the user may change both). A local chapter is never available
  at the source, its reference is never sent to the runner (refreshes, downloads, readahead,
  online reading, upstream identity), it takes no part in the predicted release date, the
  automatic removal never deletes its download and deleting that download removes it. The
  list diff merges it, in a baseline too, into the source chapter that appears with its
  canonical number: that chapter takes its key (never its dates), is not discovered, and the
  local chapter stays replaced by it. A migration keeps the local chapters, naming the new
  source work, and merges them again.
- `chapter_key` is a random UUID, never derived from the source ID, URL or number. A
  job's key is fixed at admission and its downloaded chapter inherits it; a
  downloaded chapter keeps the effective key and number (the ones the work's list gives
  it, by key, by identity or else by number, updated with every write of the list). A
  migration gives the chapters of the new source the keys of the same numbers, so
  downloads, read state and public ids follow them. The runner never receives keys, read
  state belongs to the key and position to the version, and variants never share a key.
- Readers identify chapters by source, work and chapter IDs; job IDs never reach
  them. Online reading keeps page references in a user-owned in-memory record behind
  an unguessable `readingId`, uses the `interactive` wait, caches nothing and
  writes nothing but the bounded, short-lived image overflow of a slow client and
  the real-time conversion files below, creates no job, preloads at most three
  images and cancels on leave. Each tab identifies its chapter visit from the
  first request so leaving cancels the pending page list and images of that visit
  even before a `readingId` exists. Work already waiting on an intervention survives
  the visit and follows its own verification deadline so it can be resolved on the interventions screen.
- Real-time conversion serves images converted by the ordered admin rules
  (consumer x origin, first enabled rule wins, `RealTimeConversionBusinessService`
  is the only resolver) and never changes stored outputs. A rule stores its
  consumers explicitly: "Todos" is a UI shortcut and never covers consumers added
  later. Conversions wait for a fair slot (never fall back to the original under
  load), write only short-lived files in the backend's own `conversions` folder,
  deleted when the response ends and cleared at startup, and serve the original
  only when the conversion itself fails. The served type, the reader ETag and the
  reading API version change only for images whose served encoding changes.
- Progress is keyed by user and chapter identity, never by job, library entry or
  reading session. Saves carry the last seen revision, and a mismatch is a 409,
  never an overwrite. The one exception is OPDS, whose clients carry no revision:
  with the key's "record progress" option on, each stream page applies over the
  current progress by the reader's rules and its last page completes the chapter,
  and only the automations the key chose (readahead, removal after reading, chosen
  tracker connections) follow; OPDS, like the reading API, never reads online. Never
  lower a tracker counter automatically, only by manual action, and on a numbering
  restart change and send nothing.
- Removing a server work removes personal entries, jobs, downloaded chapters (their
  files through `output_removals`) and local progress but keeps remote tracker
  progress, and new downloads of it are blocked while the removal is pending.
- Chapter maintenances (image format conversion and container conversion) share one
  durable run with a kind; only one runs at a time, each kind keeps its last finished
  run and runs stay out of backups. The reading API content version depends only on
  the downloaded chapter and the served images, never on the container.

Accounts, keys and outbound traffic:

- With no users, every route except setup answers `SETUP_REQUIRED`; setup counts and
  inserts in one transaction, and the domain keeps one enabled administrator inside
  the write transaction. Only health, setup status, setup and sign-in are public,
  and routes no rule matches require a session. Reject unsafe methods whose
  `Origin` is not this application.
- The session cookie is `HttpOnly`, `SameSite=Strict`, `Path=<prefix>/`, and `Secure`
  when `MANGA_PUBLIC_URL` is HTTPS or the request arrived over HTTPS; the known-device
  cookie `manga_device` and the pending code-step cookie `manga_login` share those
  attributes. Re-read the user on every request; disabling a user or changing or
  resetting a password ends their other sessions in the same transaction, and a password
  change or reset also forgets the user's known devices. A session ends 30 days after its
  last use and at the latest 90 days after its sign-in.
- `X-Forwarded-For` and `X-Forwarded-Proto` count only from loopback, private or
  link-local connections, by their last value (`ClientConnection.kt`), with no setting;
  without a proxy nothing changes. Nothing that protects an account depends on them:
  failed sign-ins count per account, or instead per known device of the account, and per
  client address, with reserved attempts so a burst never passes the free ones, and the
  password checks of unknown browsers wait in a bounded queue that leaves one slot to
  known devices.
- The optional second factor is TOTP (RFC 6238, `SecondFactorBusinessService`) with ten
  one-use recovery codes stored as SHA-256 hashes; a code is accepted only after the last
  accepted step. A correct password of an account with it opens a single-use code step of
  5 minutes and 5 wrong codes before any session exists. Reading API keys and OPDS never
  ask for it. Known devices and pending code steps never enter backups; a restore leaves an
  account with the second factor only when its secret comes from the file or is kept.
- The server sets its own security headers on every response (`SecurityHeaders`):
  `nosniff`, `Referrer-Policy: same-origin`, `X-Frame-Options: DENY`, a restrictive
  `Permissions-Policy`, a content security policy (`'self'` only, `'unsafe-inline'` for
  styles alone, the Swagger page's own script by hash, `default-src 'none'; sandbox` for
  the other `/api` answers) and HSTS only over HTTPS. JSON request bodies are limited to
  1 MiB while they are read. A reverse proxy is recommended and never required. The
  events stream rechecks the session on keepalive. Angular never retries on 401 or
  403; the backend is the authority.
- Never trim passwords. Store them only as Argon2id hashes in PHC format, with a
  per-password random salt and a bounded number of concurrent computations.
  Sign-in failures answer a uniform `INVALID_CREDENTIALS` and are rate-limited.
- Hash one-way values (session tokens, API keys) with SHA-256; encrypt reversible
  secrets with a random 96-bit nonce per value in the versioned `v1:` format. Never
  read tracker clients from the environment, and keep `MANGA_SECRETS_KEY` out of
  database backups.
- Reading API keys are `mhk_` plus 256 random bits, stored as a SHA-256 hash and
  shown once. Never log `X-API-Key` or the `Authorization` header, and never put a
  key in a URL. Reading and OPDS routes ignore and never renew the session cookie,
  and disabling an account deletes its keys in the same transaction.
- Scope distribution headers to their repository origin, re-evaluate them on every
  redirect before applying them and never put header values in URLs.
- Tracker adapters never follow redirects, keep cookies or touch the runner or
  browsers; address overrides exist for tests only. OAuth state is single-use, 256
  bits, bound to the session and valid for 10 minutes. Kitsu passwords are used once
  and never stored or logged.
- Webhooks write their outbox in the producing transaction and deliver outside it,
  never follow redirects, accept only http/https URLs without credentials or line
  breaks, never fire for a disabled owner, and administrators never edit other
  users' webhooks.
- Logs live only in a bounded in-memory buffer of the backend, fed by the logback
  root logger and sized in "Configurações do servidor"; never on disk, in SQLite,
  backups, webhooks, the reading API or the tab channel. Reading and exporting
  them is admin-only and `no-store`; the `logs` SSE event carries only the buffer
  revision and each tab fetches records through the API.
- Log each 5xx with method, path and code, never query strings, upstream messages
  or credentials, and log runner unavailability once per transition.
- The runner logs each source HTTP exchange, including redirect hops, with its
  status, method and origin only. The level is `trace` for 2xx, `warn` for 3xx, and
  `error` for 4xx and 5xx. The per-process trace budget is independent of the budget
  for other stderr records. A separate warning logs the evidence a challenge
  recovery starts from, with the source, operation and HTTP status when present.
- Keep challenge solvers private to Docker. The runner and solver expose no network
  endpoint; the VNC socket of an intervention is reachable only by the backend.
- Challenge solvers are optional: without an enabled one, recovery skips the solver queue and goes straight to
  a person where available. The example `compose.yaml` starts trawl only with the `trawl` profile and no service
  depends on it, and the documentation never makes it a setup step. Trawl is the solver the documentation, the Compose
  files and the interface recommend and show; FlareSolverr is only mentioned as compatible.
- Every verification ends with an `endReason` the runner publishes with its terminal
  state (`RESOLVED`, `EXPIRED`, `NO_LONGER_NEEDED`, `CANCELLED`, `BROWSER_LOST`,
  `BROWSER_FAILED`, `SERVER_BLOCKED`, `PAGES_DELIVERED`, `RUNNER_STOPPED`; the backend names the end of a
  generation), and an internal failure never reads as a cancellation, neither in the verification
  nor in the error code of the download that waited for it. A `CHALLENGE`
  verification ends with `SERVER_BLOCKED` when no solver that opened the site met a challenge and
  their solutions stay challenged, or when three validations in a row stay challenged while the
  browser shows neither the Cloudflare interstitial nor a Turnstile widget. The session
  then pauses its verifications for 20 minutes of the same generation: a `CHALLENGE`
  fails at once with the retryable `SERVER_BLOCKED` and `pausedUntil`, requests still go
  to the site, and the API answers 502.

## Code and tools

Use Java 25, Node.js 26, exact compatible dependency versions, npm workspaces with
one root lockfile, and the Gradle wrapper. Use TypeScript strict mode, asynchronous
public contracts, Angular standalone components/Signals and Kotlin Gradle DSL.
Inject clocks, transports, and storage where tests need control.

The Kotlin backend is a Ktor application with the CIO engine, composed by hand in
`backend/server` without a dependency injection framework. Routes call application
use cases on the virtual-thread dispatcher, never blocking CIO threads, and stream
bytes through Ktor channels with cancellation when the client leaves. Every JSON
body uses kotlinx.serialization with `@Serializable` types; do not add Jackson or
`kotlin-reflect`. The Ktor client with the Java engine is the only Kotlin HTTP client
library; never install logging of headers or bodies on it.
The `app.mangahappiness.server` package holds only `ServerApplication`, the entry
point. Everything else goes in a subpackage by role: `composition`, `http`,
`security`, `scheduling`, `events`, `payloads` and one `routes.<area>` per API area.
Tests mirror those subpackages and share support code in `testing`. Each file's
package matches its folder. A `*Routes.kt` file starts with its route function and
keeps its own request/response types private at the end of the file; a type used by
more than one file goes to `payloads`, one type per file. `architectureCheck` enforces
these rules.

Flyway owns SQLite schema changes and records their application. The history
starts at `V1__baseline.sql`; every later change adds the next free version, and
databases from before the baseline are rejected. Exposed DSL maps infrastructure
tables to that schema, and the backend compares the mapping with the migrated schema
at startup and refuses to start on any difference. Map each table to its own
`object` in a `*Table.kt` file of the `tables` package, with a single `Int` primary
key column `id`. Adapters implement application ports with Exposed DSL inside short
`transaction(database) { }` blocks they own; they own mapping and coordination
across tables, and express revision checks as conditional updates that verify the
affected row count. Do not use the Exposed DAO API. Maintained production and test
code must not access JDBC directly, call Exposed `exec(`, reach the transaction's
JDBC `connection`, or execute native SQL through a framework or wrapper; the only
exception is the backup and restore adapter in `infrastructure/backup/sqlite`
(see "Backups and restore"). Keep SQL in
Flyway migration resources: production SQL in `db/migration` and test fixtures under
`src/test/resources/db`, run through Flyway. Declarative connection configuration
may set SQLite session options: WAL, foreign keys on every connection and a 5,000 ms
busy timeout.
Use structured typed errors; never invent successful empty results for failures.

ktlint owns `.kt` and `.kts`; ESLint checks TypeScript/JavaScript and Angular
templates; Prettier formats other supported maintained files. Keep configurations
shared at the root, disable conflicting ESLint formatting rules, and exclude only
generated files, dependencies, runtime data, and specifically documented raw fixtures.

Prefix shell commands with `rtk` as required by the imported instructions. The
following commands are identical on Windows/Linux except for the wrapper launcher:

| Purpose         | Windows (PowerShell)                             | Linux                                            |
| --------------- | ------------------------------------------------ | ------------------------------------------------ |
| Install         | `rtk proxy npm ci`                               | `rtk proxy npm ci`                               |
| JS lint/check   | `rtk proxy npm run lint`                         | `rtk proxy npm run lint`                         |
| JS lint/fix     | `rtk proxy npm run lint:fix`                     | `rtk proxy npm run lint:fix`                     |
| Format/check    | `rtk proxy npm run format:check`                 | `rtk proxy npm run format:check`                 |
| Format/fix      | `rtk proxy npm run format`                       | `rtk proxy npm run format`                       |
| Codestyle/fix   | `rtk proxy npm run codestyle:fix`                | `rtk proxy npm run codestyle:fix`                |
| Kotlin/check    | `rtk proxy .\gradlew.bat ktlintCheck`            | `rtk proxy ./gradlew ktlintCheck`                |
| Kotlin/fix      | `rtk proxy .\gradlew.bat ktlintFormat`           | `rtk proxy ./gradlew ktlintFormat`               |
| Architecture    | `rtk proxy npm run architecture:check`           | `rtk proxy npm run architecture:check`           |
| Runner contract | `rtk proxy npm run runner-contract:check`        | `rtk proxy npm run runner-contract:check`        |
| JS build/test   | `rtk proxy npm run build` / `rtk proxy npm test` | `rtk proxy npm run build` / `rtk proxy npm test` |
| Frontend only   | `rtk proxy npm run frontend:check`               | `rtk proxy npm run frontend:check`               |
| Backend checks  | `rtk proxy .\gradlew.bat check build`            | `rtk proxy ./gradlew check build`                |

CI must run reproducible installs, ktlint, ESLint, Prettier checks, architecture
checks, relevant tests, and builds. Check commands must fail on violations without
rewriting files. Run correction commands explicitly, then repeat the affected checks.
Configure these tools before functional implementation.

`.github/workflows/checks.yml` runs every required check on every push and pull
request, in parallel independent jobs that share `.github/actions/setup-project`
(Node, pinned npm, npm cache, `npm ci`, optional Playwright Chromium):
`static` (secret scan with a pinned gitleaks, toolchains, ESLint, Prettier,
architecture, localization, contracts, `verify:style -- --check-only`),
`node` (Linux: every workspace
with `build:workspaces`/`test:workspaces`; Windows: `build:packages`/
`test:packages` with one Vitest worker, so Chromium launches do not compete;
both run `runner-release:test`), `gradle-linux`
(`toolchains ktlintCheck check build`, then `verify:style -- --kotlin --check-only`
on the same daemon), `gradle-windows` (`test`), `ui-build` (packages and frontend)
and `ui` (one job per required UI script, using the frontend builds from `ui-build` and the
`:backend:server:executable` output from `gradle-linux` as one-day artifacts,
without fail-fast so a failure names its script
and a re-run repeats only that script), followed by the `image` job described below.
The browser tests for shared SSE and proxy settings run on demand with `test:sse`
and `test:proxies`; see `CONTRIBUTING.md` for their prerequisites.
Windows stays
on every push, but runs only checks whose result depends on the operating system
(paths, processes, links, short names); the rest runs once, on Linux. A check runs
once per job and each package compiles at most once; the `*:workspaces` and
`*:packages` scripts exist for that, and local `npm run build`/`npm test` keep
running toolchains, architecture, builds and tests. `verify:style` proves ESLint
and Prettier, or with `--kotlin` only ktlint. Caches (npm, Playwright browsers,
Gradle through `setup-gradle` with the basic provider) are keyed by the versions
that define them and saved with `if: always()`; a newer push cancels the run in
progress and the backend jobs keep their test reports when they fail.
`settings.gradle.kts` resolves Maven Central artifacts from Google's mirror first,
including the Kotlin Gradle plugin and its BOM. The Gradle Plugin Portal still
supplies plugins not published to Maven Central.
`.github/workflows/docker-publish.yml` builds the application image on native amd64 and
arm64 runners and runs `infra/image-checks.sh` on it before publishing. It caches Gradle
downloads per architecture, separately from the image layers, so changes to the backend
or bundled frontend can reuse Maven artifacts. A push reaches it only through the
`image` job of `checks.yml` (`workflow_call`), which needs every other job
of that run, so nothing is published from a commit whose checks failed and re-running a
failed job publishes afterwards: a push to `master` publishes
`ghcr.io/manga-happiness/manga-happiness:edge` and `:sha-<short>`, a `vX.Y.Z` tag publishes
`X.Y.Z`, `X.Y` (from `0.1.0`), `X` (from `1.0.0`) and `latest` plus a GitHub Release whose
notes are the `## [X.Y.Z]` section of `CHANGELOG.md`, and any other tag publishes nothing.
Pull requests run it on their own and build and check amd64 without publishing, and it has
no manual trigger. `runner-v*` tags publish only runner releases.

The `packages` job of `checks.yml` calls `npm-publish.yml` after all check jobs
pass. It publishes the SDK, source runtime and extractor testkit together on
public npm with Trusted Publishing and provenance. The three workspaces and all
their mutual dependency pins share a version. A matching `sdk-vX.Y.Z` publishes
under `latest`. A push to `master` publishes `X.Y.Z-edge.<run number>` under
`edge` when any package's normalized contents differ from its last edge release
or any current edge release lacks provenance.
The first public versions are `1.1.0-edge.<run number>`. Source repositories can
start with exact edge pins. `contracts:check` verifies installation with only
`edge` available, and a manual Checks run verifies the release in dry-run mode.
`master` is the main branch, and workflows use only standard GitHub-hosted runners.
Every frontend change MUST run `rtk proxy npm run codestyle:fix`
(`npm run format && npm run lint:fix && npm run format`) before it is
considered complete.

## Angular frontend structure

Organize `frontend/src/app` by feature: `app.config.ts`, `app.routes.ts`, `shell/`,
`core/` (public API client by area, localization, runtime status/SSE, library and
source availability), `shared/` (reusable presentation and UI) and `features/<name>/`
(screens, `data-access/` facades and small public contracts). `core` never imports
`shared`, `features` or `shell`; `shared` never imports `features` or `shell`; a
feature never imports `shell` or another feature's `data-access`. Prefer direct
imports. Invalidating a view never cancels durable jobs or source operations.

Every maintained component lives in `<name>/<name>.ts` with `<name>.html` and
`<name>.scss` in the same folder (an empty SCSS file is valid), uses `templateUrl`
and `styleUrl`, keeps default encapsulation, and is the only component in its folder.
Never use inline templates/styles, `styleUrls`, `ViewEncapsulation.None` or
`::ng-deep`. Generate components with `ng generate component` from `frontend/`.
Keep writable Signals private and expose read-only Signals and explicit operations;
pages never mutate global state or call clients through a store. Guard asynchronous
results with operation/visit tokens and release listeners, SSE and the noVNC desktop
in their owner. An executed search keeps only its criteria (source, query, page,
filters) in the URL and runs again from it; entries without criteria start clean.
A global search ("all sources", the default) is the deliberate exception: its URL
keeps only the text, never per-source pages, so it runs again on page 1. Searches
never send blank text. Results and scroll return only through the one-time
in-memory token from details.

Every existing and future screen or dialog that lists works or chapters uses the
same status filter component under `shared/ui/`, backed by one Optimus UI
`p-multiselect`. Its four localized options are **Não lido**, **Baixado**,
**Iniciados** and **Concluído**. Match any selected option (OR). An empty
selection leaves the list unfiltered by status. Combine this control with the
other filters on the list. The one exception is the dialog of the works of the current
and latest chapter check runs on the "Atualizações de capítulos" page, a report of the run
that shows every work it covered and has neither the status filter nor the NSFW filter.

**Não lido** matches chapters without completed reading, including chapters in
progress. **Iniciados** matches chapters in progress, and **Concluído** matches
chapters read or marked as read. These three options use the signed-in user's
reading progress. **Baixado** uses the downloaded chapter record, including
imported chapters. A work matches if any of its chapters matches a selected
option. Apply the filter before paginating local lists. Use local data to filter
catalog results without extra source queries.

Every existing and future screen or dialog that lists works also offers the shared
NSFW filter under `shared/ui/nsfw-toggle` (an Optimus UI `p-selectbutton` choosing
**Ocultar** or **Mostrar**, labelled "Conteúdo NSFW" like the other filter fields, or
reading "Ocultar NSFW"/"Mostrar NSFW" where filters have no labels), apart from the
status filter and combined with the other filters; the chapter check run report above is
the one exception. It hides works whose effective classification is
NSFW: the work's own Yes or No, otherwise the `nsfw` of its installed source
(`WorkNsfwBusinessService`, expressed in SQL only by the library list query). Server
lists filter before paginating (`hideNsfw`); searches filter only the page the source
returned, never query again, and a source search keeps the choice in the URL only when
it differs from the preference. The switch starts from the user's "Ocultar obras NSFW por
padrão" preference (on by default, kept in `users`), review screens filter only work
suggestions and keep the chosen one, and opening a work, chapter or reader directly is
never blocked by the classification.

Use Tailwind utilities in templates for layout, spacing, typography and breakpoints,
with semantic tokens and complete class names; keep specific rules, animations and
local integrations in component SCSS without Tailwind directives or `@apply`. Global
CSS (`src/styles.css` and `src/styles/`) holds only foundations, tokens, shared
classes and documented third-party adaptations. Preflight stays disabled.
`npm run architecture:check` runs the structural check
(`scripts/frontend-structure.mjs`); ESLint rejects inline resources and checks
external templates for localization and accessibility.

Ktor serves the frontend with build-time Brotli and gzip variants. Runtime
compression is disabled. Immutable caching applies only to root `.js`, `.mjs`
and `.css` files and files under `media/`. The frontend structural check
requires production output hashing and keeps copied assets out of those paths.

Compile Tailwind v4 with `@tailwindcss/postcss` from `src/styles.css`, never through
Sass, with the layer order theme, base, components, utilities; the Optimus theme and
shared classes go in `components`, and component SCSS stays unlayered.

Use standalone Lucide icons for interface controls and indicators. Never use
hand-written SVG or icon glyphs in templates or translations. Every loading
`p-button` supplies `#loadingicon` with `lucideLoaderCircle` and
`motion-safe:animate-spin`. Read state never depends on colour alone.

`SseCoordinator` keeps one elected `EventSource` per origin and browser. The tab
channel never carries credentials or protected payloads; followers query the API
themselves, and an identity change discards outstanding results.

"Configurações do servidor" and "Preferências" select one page at a time from the same
grouped vertical menu (`shared/ui/settings-layout`, `?page=<id>` and fragments for inner
sections; any other query parameter is dropped), build every section with
`shared/ui/settings-section` (a titled panel, no heading icon) and keep each editable page
in a draft (`shared/ui/page-form`) with exactly one **Salvar** in the sticky
`shared/ui/save-bar`, which shows its divider only while it floats. Only that button writes,
with one request the backend applies in a single business transaction (runtime effects and
notices after the commit): `PUT /api/settings/pages/<page>` or
`PUT /api/me/preferences/pages/<page>` for the signed-in account only, or the page's own
endpoint when it already writes the whole page (Proxies, Conversão na entrega, Diagnóstico,
the reader defaults and each webhook on its own subpage). Sections and list items never save
themselves or carry their own save buttons; options of list items (tracker connections, API
keys) are part of the page draft. Direct operations (restart, test, create a backup or a key,
connect a tracker, start a maintenance, revoke, remove) keep their own buttons and
confirmations and never apply nor discard the draft.

Every password field uses the Optimus UI `p-password` through the shared
`shared/ui/password-field` component (show/hide by mouse and keyboard, translated
labels); the strength meter is shown only where a password is chosen and never
blocks submission. Every new feature route declares `minimumRole` in `app.routes.ts`.

Every confirmation dialog uses the Optimus UI ConfirmDialog (https://optimus.openng.org/confirmdialog)
through `shared/ui/confirmation.ts` (`Confirmation.ask`) and the single `app-confirm-dialog` in the
shell. Never hand-build confirmation modals. Confirmation requests carry translation
keys, never translated text; messages render as text, never HTML; destructive
requests use the danger style with a warning icon; focus starts on reject; and the
action runs after the dialog closes.

## Interface localization

All application-owned interface text MUST use ngx-translate and have complete
`pt-br` and `en-us` translations, including validation, status/error messages,
placeholders, tooltips, and accessible names. Keep both catalogs' keys and
interpolation parameters equivalent. Do not store translated sentences as state.
Preserve editorial content received from sources, external verification pages,
proper names, and technical identifiers. Logs and documentation do not require
parallel translations.

The global language preference (`auto`, `pt-br`, or `en-us`) MUST be persisted in
the server database through the Kotlin application API, never localStorage,
sessionStorage, or cookies. Manual selection overrides the browser. Automatic
selection follows browser language preferences; unsupported languages and missing
translations fall back to `en-us`. Angular owns resolution and presentation;
Kotlin owns durable preferences. Check both languages when changing interface text.
Kotlin, the runner and the SDK never translate interface text; Angular shows static
source metadata by stable ID, and before sign-in only the browser decides the
language. The one exception is the fixed catalog of OPDS feed labels
(`backend/server/src/main/resources/opds/`, `pt-br` and `en-us` with equal keys and
parameters, checked by a test), which Kotlin renders in the key owner's language, or
the client's `Accept-Language` when it is `auto`, because OPDS clients never pass
through Angular.

## Completion and provenance

Always write pull request descriptions and commit messages in English.

Commit messages follow [Conventional Commits 1.0.0](https://www.conventionalcommits.org/en/v1.0.0/):
`<type>[optional scope]: <description>`, then an optional body and footers. Use the types
`feat`, `fix`, `docs`, `style`, `refactor`, `perf`, `test`, `build`, `ci`, `chore` and
`revert`; the scope, when useful, names the area (`backend`, `frontend`, `runner`, `sdk`,
`image`, `ui`, ...). Write the description in the imperative mood, in lower case and without
a final period. Mark an incompatible change with `!` after the type or scope and a
`BREAKING CHANGE:` footer. One commit holds one kind of change; split a fix, a refactor and
a CI change into separate commits. Pull request titles use the same format.

Public documentation is in English and covers only installing, configuring, using and
contributing: a short `README.md`, guides in `docs/`, `CONTRIBUTING.md`, `SECURITY.md` and
`CHANGELOG.md`, whose `## [Unreleased]` section collects the changes users notice. Never add
architecture, design or verification documents; permanent rules go in this file.

Verify a change's actual behavior before calling it done.
Use deterministic fixtures/local HTTP and browser integration for CI. Record real
source smoke tests separately; external challenges or outages are not proof of
successful downloads. Keep useful diagnostics without credentials.

Real-source smoke attempts use disposable runtime sessions and Chromium profiles by
default. Never reuse a prior smoke CookieJar, session ID, or browser profile unless
the user explicitly asks for persistence (`--keep-session`). Close owned browser
contexts/processes and discard owned temporary state after success, cancellation,
timeout, or failure, before another attempt. Do not delete personal browser data.
Local cleanup does not guarantee clearing upstream or IP-based cooldowns; stop an
attempt when the source imposes one instead of retrying it in a loop.

Original code is MIT. Preserve Apache-2.0 terms, copyright, modification notices,
and applicable upstream NOTICE files for adaptations. Pin Keiyoushi reference
`ef952a64df831c33c29c276d9c283b4cd7633ce1` and Komikku reference
`290267dd4c99f5b46812240fb0e4bc6b3ee8c562`; never relabel adapted code as solely MIT.
Maintain the application's `THIRD_PARTY_NOTICES.md` and supporting `LICENSES/`
texts in Git and copy them into distributed artifacts. Update them when bundled
dependencies change. Record pinned upstream locations for corresponding source
available separately; do not download or check in source JARs for the notice.
Never copy GPL code; Kavita is a behavior reference only.
A published package or contract version never changes its bytes.
