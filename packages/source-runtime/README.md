# Shared standalone source runtime

`source-runtime` owns the live session and recovery path used by standalone tools
and the production runner. It depends on the public SDK; no Spring, Angular,
SQLite or runner process is required. Node 26.13.0 and npm 12.2.2 are pinned.

This package publishes only sessions, recovery and the standalone
context factories. The package lifecycle used by the runner lives in the private
`@manga-happiness/source-packages` workspace, and local package preparation and
remote distribution for standalone tools live in the private
`@manga-happiness/source-distribution` workspace.

## Installation and direct use

From the repository root (PowerShell or Linux shell):

```sh
npm ci
npm run build
npx --no-install playwright install chromium
```

On Linux, install the browser's system libraries with
`npx --no-install playwright install --with-deps chromium` when needed.
The complete JSON example is `docs/examples/standalone-runtime.example.json`.
Filesystem paths are relative to the config file. Set `sourceId` to the factory's
manifest ID; source/session mismatches are rejected.

```js
import { createStandaloneContextFromFile } from '@manga-happiness/source-runtime';
import { createSource } from './your-source/dist/index.js';

const context = await createStandaloneContextFromFile('./runtime.json');
try {
  const source = createSource(context);
  const result = await source.getSearchManga({ page: 1, query: 'title' });
  console.log(JSON.stringify(result));
} finally {
  await context.close();
}
```

The executable direct-import example continues through details, chapters, pages,
and one image:

```sh
node examples/standalone-runtime.mjs ./your-source/dist/index.js runtime.json "title" page.png
```

The testkit supports the same configuration and public methods:

```sh
npm run extractor -- --factory ./your-source/dist/index.js --runtime-config runtime.json --method getSearchManga --input search.json
```

`--preferences preferences.json` overrides source preference values only. Use
`--identity identity.json` for a fresh SDK memory session, or `--runtime-config`
for the complete shared runtime; supplying both is an error.

## Session identity, persistence and network

Real-source smoke scripts use `createEphemeralStandaloneContextFromFile` by
default. Each attempt gets a fresh session ID, CookieJar and temporary Chromium
profile; configured session/profile directories are ignored. Explicit identity and
`initialCookies` still apply. In a `finally` block, `close()` closes the owned
browser context and HTTP transport, clears cookies and removes the temporary
directory. Closed disposable contexts reject further operations. Persistent user
directories are preserved. For externally provisioned CDP, the caller also owns
closing its Chrome process and removing its temporary launch profile.

Use smoke's `--keep-session` only when persistence is explicitly wanted. Normal
method CLI and `createStandaloneContextFromFile` retain the persistence behavior
described below. Reports record `sessionMode` and `sessionCleanup`. Local cleanup
does not reset a cooldown maintained by the source or by IP; do not loop on it.

Omit `sessionDirectory` for memory-only state. With it, sessions are written as
private atomic JSON files named by opaque session ID. The same source/account/
network scope reopens its existing file. `sessionId` can explicitly select an
existing session. Chromium profiles are separate from the authoritative CookieJar.
On restart, identity/nonexpired cookies are restored as `UNVALIDATED`; interrupted
browser work is marked lost rather than presumed alive.

`initialCookies` contains `{ "url": "https://source.example/", "cookie": "name=value; Path=/; Secure; HttpOnly" }`
entries. They seed an untouched session only; repeated startup does not overwrite
newer persisted cookies. Response cookies merge by domain/path/key, while an old
identity generation cannot overwrite current state. Public snapshots omit cookies,
User-Agent and CDP details.

Configure a User-Agent compatible with the browser/source. The SDK enforces it
across HTTP and Chromium and rejects source overrides. `policy: "fixed"` refuses
solver cookies with a different User-Agent. `"allow-joint-update"` explicitly
authorizes adopting the solver User-Agent and its cookies together. Changing a
stored identity is an explicit `IdentityService.update` command with the expected
generation; editing config does not silently replace an existing session.

An optional `identity.proxy` applies to HTTP, browser and solver. `networkKey` is
an opaque label identifying the intended egress, never a credential or proxy URL.
If omitted, proxy identities receive a stable hash label. An ordinary `direct`
label does not prove that a remote solver shares your machine's public IP.

## Chromium and CDP

The default local Chromium is visible. The public source call waits while a person
interacts with it, with a two-minute default timeout and cancellation. Cookies,
including HttpOnly cookies, are polled every two seconds. New clearance is only a
signal: the original public operation must succeed through the actual source HTTP
transport before the session becomes active.

Set `browser.executablePath` to an installed Chromium/Chrome executable when using
an existing local installation. For example, on Windows it may be
`C:/Program Files/Google/Chrome/Application/chrome.exe`. The local verification
used installed Chrome 157 after the downloaded Playwright Chromium package lacked
`chrome.dll`; that packaging issue is recorded separately from controller results.
CI installs a temporary Playwright browser for controlled tests. The server
image uses Debian Chromium at `/usr/bin/chromium`, without redistributing the
Playwright-downloaded Chrome bundle. `MANGA_BROWSER_EXECUTABLE` selects the default
when no explicit `browser.executablePath` is configured. See the root notices for
the server browser version and terms.

Set `browser.cdpEndpoint` only for a privately provisioned browser, such as
`http://127.0.0.1:9222`. Public CDP addresses are rejected. The controller creates
an isolated source context with the configured identity/proxy and imports the
runtime's scoped cookies. Never expose CDP or a shared raw browser desktop publicly.
`browser.headless: true` is for controlled tests; human resolution requires a
visible window or the remote display profile implemented by the deployment tasks.

`SourceContext.browser.resolve` additionally supports source-defined collection
and validation. Its collector receives the managed page, can observe/abort image
resources, and can finish with validated JSON data without any `cf_clearance`.
Retained results are scoped to operation ID, session generation and opaque chapter
reference for five minutes. This resolves the operation; it does not claim that
every source URL is unlocked. Expired or mismatched result reuse is explicit.

`BrowserPage.observeResponses({ urlPrefix, maxBodyBytes, maxResponses }, listener)`
observes private JSON response metadata, including request URL/method/JSON for
correlation. Prefixes match the same origin and path, not arbitrary host suffixes.
No cookie/authorization headers or image bodies are exposed. The optional SDK
method lets legacy controlled adapters continue using resource observations.
The Chromium adapter bounds its response buffer before transferring JSON to Node:
256 KiB per resource, 2 MiB total, at most eight subscriptions and 256 requests in
flight. Each subscription defaults to 64 KiB/64 responses, with maxima of 256 KiB
and 256 responses. Oversized, missing, malformed and non-JSON data are explicit
observation errors; they do not become empty successful payloads. This internal
CDP connection never reaches the source or the application frontend.

Subscribe before navigation; call the returned unsubscribe function in `finally`.
Browser closure clears pending observations, detaches CDP and prevents callbacks
after unsubscription. Source-specific parsing stays in the extractor. A canvas
page can therefore provide validated operation data without DOM `img` elements,
new clearance cookies or serialization of image bytes.

Final browser cookies are synchronized before returning collected data to the
HTTP acquisition path. A rejected source collector ends its operation; the
runtime does not restart its navigation/polling. At close, retained browser
results and the context's private acquisition reference store are cleared too.
Private source references are volatile metadata, not a second CookieJar or a
download queue. Lost/expired state requires explicit source re-resolution.

## Challenge solvers and transfer limits

`solvers` is an optional list of challenge solvers, in the order to try them. Each entry
has an `endpoint` and an optional `name`, `timeoutMs`, `networkKey`, `service` and
`scopes`. `service` is what the address speaks: `TRAWL` for trawl 2.0.0 or newer, or
`FLARESOLVERR`, the default, for any service with only the FlareSolverr protocol.
`scopes` says what the solver is used for and defaults to everything its service does:

- `CHALLENGES`: the page Cloudflare shows in place of a site.
- `PAGES`: pages for `pageDelivery`; it needs `CHALLENGES`.
- `SITE_CHECKS`, only with `TRAWL`: a check the site itself asks for one action.

`flareSolverr` is the short form of a list with one `FLARESOLVERR` entry, and the two
cannot be used together. A recognized Cloudflare challenge gets one attempt per
intervention and solver, including failures/timeouts. The next solver is tried when one
fails and when the real operation stays challenged with its solution. Ordinary 403s do
not start solving. Human recovery follows the last solver.

A source's own verification goes to the automatic way it declares
(`BrowserRequest.automatic`) in the browser of the first solver with `SITE_CHECKS`, and
otherwise straight to its browser criterion. One browser runs that way from start to
end, with the cookies and proxy of the session. A solver that fails before the source
asks to pass the check leads to the next one, and after it only to a person, because
sites count the checks left unfinished. On success the session takes the browser's
cookies and User-Agent before `resolve` answers. `SOURCE_LIMITED` and `HTTP_ERROR` from
the source end the verification without a person. Other hosts pass their own
`siteChecks` to `createStandaloneContext`.

A session keeps the User-Agent of the solution it uses with its cookies. Browsers
never present it: before one opens, the session returns to the User-Agent it had,
without the Cloudflare cookies and with every other one.

`pageDelivery: true` lets the first solver with `PAGES` that opened a site request its pages while
the site refuses this machine with every solution, for 20 minutes at a time. Requests
still leave directly first. Only a `GET` or a form `POST` the solver can make as the
source did is delivered, never an image, and a page that does not arrive is a failure.

Every automatic attempt first takes a slot in a `SolverQueue`. The runner shares
one queue across all sources of the process (limit 1 until the backend applies the
configured value, at most 8); a standalone context without `solverQueue` gets a
private queue with one slot. Each operation has a wait class resolved by `waitOf`:
`interactive` waits are served before `background` waits when a slot frees, and a
running resolution is never interrupted. An interactive operation's deadline covers
its queue wait and limits the solver timeout when every interested operation is
interactive; background operations wait without a queue deadline. Cancelled
operations leave the queue, and the human-intervention timeout only starts after
the automatic phase. Unknown operations (standalone tools) count as interactive
without a deadline.

Clearance can be bound to IP, browser/TLS fingerprint and User-Agent. Matching
configured headers/cookies alone does not guarantee transfer from a remote solver
or Chromium into HTTP. Mismatched network labels/proxy identities are refused;
failure of real operation validation keeps the intervention pending. Fixed identity
never silently combines solver cookies with another User-Agent. Use a compatible
shared proxy/egress or resolve locally, and inspect the structured outcome.

## Controlled verification

```sh
npm run build
npm run test --workspace @manga-happiness/source-runtime
npm run test --workspace @manga-happiness/extractor-testkit
```

To use an installed executable for local tests in PowerShell:

```powershell
$env:MANGA_BROWSER_EXECUTABLE = 'C:\Program Files\Google\Chrome\Application\chrome.exe'
npm run test --workspace @manga-happiness/source-runtime
```

Linux equivalent:

```sh
MANGA_BROWSER_EXECUTABLE=/path/to/chromium npm run test --workspace @manga-happiness/source-runtime
```

These tests use local HTTP pages and controlled solver responses. They verify
actual browser cookies, cancellation, CDP, post-intervention HTTP validation,
shared intervention capacity/loss, and source-specific observed data. They do not
claim success against real Cloudflare or the production manga sites.
