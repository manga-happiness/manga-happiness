# Extractor SDK

The public contract of Manga Happiness sources: manifests, the `Source` methods, the injected `SourceContext` and the helpers sources use to read sites. A source depends only on this SDK; the host (the application runner or a standalone tool) supplies it at run time.

## Install

Use `npm install --save-exact @manga-happiness/extractor-sdk@edge`. The `edge` tag identifies pre-releases such as `1.1.0-edge.42`. npm saves the resolved version as an exact pin. If you also use `@manga-happiness/source-runtime` or `@manga-happiness/extractor-testkit`, pin all three to the same exact version.

## Context

Sources use async public methods and an injected `SourceContext`; production services are optional. `createDefaultContext` provides HTTP, a clock, preferences, session correlation and private acquisition references. Runtime contexts supply their live session ID and generation and keep sole authority over cookies and identity. A source cannot override the User-Agent or Cookie headers.

`context.httpPolicies` keeps source quotas scoped to the live context, transport and injected clock. Recreating a source after a preference update does not reset its request budget. Explicit transport and clock overrides receive their own policy; there is no application-global limiter configuration.

`HttpRequest.priority` (`interactive` or `background`) is the wait class of a request within the concurrency and rate limits of its origin. The host sets it from the operation that makes the request (reading online is `interactive`; downloads and checks are `background`) and replaces any value the source sets. When both classes wait, `interactive` requests go first, but `background` keeps one request in flight on an origin with two or more slots, alternates with `interactive` on a single slot and gets a start turn after at most three `interactive` ones. Requests without a class count as `background`.

`HttpRequest.destination` (`document`, `empty` or `image`, the names of the Fetch standard) declares what a request is for, as a browser makes it, and `HttpRequest.initiator` the page that makes it, which is never sent and defaults to the `Referer`. With a destination, the transport sends the fetch metadata a browser sends for it, replacing any `Sec-Fetch-*` the source set: `Sec-Fetch-Dest`, `Sec-Fetch-Mode` and `Sec-Fetch-Site` (the registrable domain of the public suffix list decides `same-site`, and a redirect keeps the farthest site reached), `Sec-Fetch-User` and `Upgrade-Insecure-Requests` for a `document`, and the browser's `Accept` for a `document` or an `image` when the source set none. The source's `Referer` goes out as the browser's default `strict-origin-when-cross-origin` policy sends it. Without a destination, the source's headers go out unchanged. `fetchImage` and the default `getCover` declare `image`, with the page or the work as initiator. Node's own `fetch`, the SDK's client without the runtime, sets `Sec-Fetch-Mode` itself; the runtime's client sends the value above.

A request that cannot reach the source (refused, reset, DNS or TLS failure) fails with `HTTP_ERROR` without an HTTP status, carrying only the origin; hosts treat it as retryable.

`context.references` holds only private JSON acquisition metadata. `put` returns an opaque ID; `get` returns a clone, `update` preserves the original expiry and `clear` discards everything. A store holds at most 128 entries, 256 KiB per entry and 2 MiB in total. References live at most five minutes; use the upstream's shorter known lifetime. Eviction, restart or expiry returns absence, which the source reports as an explicit re-resolution. Never store image bytes, a download queue or session cookies in this store. Public page models keep the logical page identity and order and can carry the opaque ID without exposing bearer tokens.

`BrowserPage.observeResponses` is an optional observation of private JSON metadata for source-defined criteria. The shared runtime implements it with response size and count bounds, same-origin path filters and cleanup on unsubscribe or close. Source code never receives Playwright or CDP objects or browser cookie headers. See the source-runtime README for the adapter's limits and standalone configuration.

`BrowserRequest.automatic` (since 1.3.0) is a way through a verification that needs nobody, beside the `collect` a person completes. It declares the `checks` it may pass (`turnstile`) and a `collect` of its own, which gets an `AutomaticCheckPage` with only `goto`, `evaluate` and `pass(check)`. A host with an automatic browser for those checks tries it first; any other host ignores the field, so a source that offers it needs no higher `minimumSdk`. Keep the whole action in that page: open it as a visitor does, record what you need of the site's requests with your own script, call `pass` when the site shows the check, and wait for the site's own answer, since `pass` only says whether the browser got through. The browser's cookies and User-Agent become the session's before `resolve` answers, so bind what you authorize to `sessionScope` after it, never inside `collect`.

```ts
const access = await context.browser.resolve({
  ...request,
  collect: collectWithPerson,
  automatic: {
    checks: ['turnstile'],
    async collect(page, signal) {
      await page.goto(chapterUrl, signal);
      let state = await page.evaluate<ReaderState>(readerState, undefined, signal);

      if (state.asksForCheck) {
        if (!(await page.pass('turnstile', signal))) throw new SourceError('BROWSER_FAILED', 'The check did not pass');
        state = await page.evaluate<ReaderState>(readerState, undefined, signal);
      }

      return state.access;
    },
  },
  validate: (value) => validAccess(value),
});
```

`SOURCE_LIMITED` is the error of a site that makes its visitors wait, with `pausedUntil` (epoch milliseconds) in `details` when the site says until when. Throw it from an ordinary request or from `automatic.collect`: no person is asked, a download waits until that time and a reader sees it. Remember the time and answer without a request until it passes.

`inspectChallenge` treats only the Cloudflare interstitial as a challenge; a page that embeds Turnstile or the `challenge-platform/scripts/jsd` beacon passes.

## HTML, chapters and images

`parseHtml`, `selectAll`, `selectFirst`, `htmlText` and `htmlAttribute` read HTML pages as inert data and decode entities. Selectors support compounds joined by descendant or child combinators and selector lists; results are in document order and never include the scope itself. Text collapses whitespace and skips scripts, styles and comments. Elements are not closed implicitly, so select by stable descendants.

`Chapter.commentsUrl` is the optional public address of the chapter's discussion on the source site. Hosts keep it only when it is an absolute HTTP(S) URL with a host and without embedded credentials, and otherwise drop just that field; the chapter stays readable.

`fetchImage` resolves immediately before HTTP acquisition and validates a binary stream. `readImageResponse` applies the same validation to an already acquired SDK response, avoiding a second GET for a one-use endpoint. Both preserve backpressure and cancellation and reject challenge HTML as an image. `imageRelay` lets a host stream an image returned unchanged by `readImageResponse` straight from its response. A request or image resolver can set `redirect: 'error'` when its source contract only authorizes the exact destination. `isNativeAddonPath` names the `.node` entries that the static package validation refuses.

## Logs

A source logs through the optional `SourceContext.log` capability. Always read it with `sourceLog(context)`: the helper returns the host's logger, or a console logger (`[warn] message key=value`) when the host does not offer the capability.

```ts
import { sourceLog } from '@manga-happiness/extractor-sdk';

sourceLog(context).warn('page without image', { cdn: 'b', layout: 'webtoon' });
```

Each logger has `trace`, `debug`, `info`, `warn` and `error`, taking a message and optional `key=value` tags. In the application:

- the runtime sets the record's context (source, operation, worker, wait class); a source sets only its tags, so a `source=` tag stays a tag;
- at most 8 tags are kept, with keys of 1–32 lowercase letters, digits or hyphens starting with a letter and values of up to 64 characters; tags out of that format are dropped and control characters are removed;
- records below `info` are discarded, and each source writes at most 30 records per 10 seconds; the rest are counted and reported as one warning;
- plain `console.*` calls still work and use the severity of the method.

Never log request or response headers, cookies, tokens, credentials or signed URLs, in the message or in tags. Logs are shown to administrators and may be exported to a file. In tests, pass `new CapturingSourceLogger()` from the testkit as `log` and read `records` (or `at('warn')`).

## Manifests and upstream IDs

A manifest declares the source's textual `id`, `name`, `language`, code `version`, `manifestVersion` (the format of the manifest and the execution API together), `entrypoint` and `capabilities`. Adapted sources also declare `upstream` with `repository`, `revision`, `path`, `license` and an optional `sourceId`, and keep the licenses, copyright, modification notices and NOTICE files of the code they adapt inside every package.

Use the optional `minimumSdk` field to declare the earliest host SDK version the source supports. Use a SemVer version without a pre-release suffix. For example, a source built against `1.1.0-edge.42` can declare `"minimumSdk": "1.1.0"`. Keep the value in the repository offer, package declaration and exported manifest. Manga Happiness blocks installation and updates when the active runner's SDK is older.

A Tachiyomi/Mihon source ID changes whenever the extension raises its `versionId` or is renamed, and an older Mihon backup keeps the ID of its time. `acceptedUpstreamSourceIds` lists the other Tachiyomi/Mihon IDs the source accepts: earlier versions, former names or, for an original source, the equivalent extension. Declaring it never makes an original source an adaptation.

- The **primary ID** is `upstream.sourceId` when declared, otherwise the first accepted ID. A Mihon export writes works with the primary ID.
- The **effective set** is the primary ID plus every accepted ID. A Mihon import matches installed sources and repository offers by any ID of that set.
- Each accepted ID is the canonical decimal text of a signed 64-bit integer, without leading zeros or a plus sign. The list holds 1–16 unique IDs and never repeats `upstream.sourceId`; otherwise `parseSourceManifest` fails with `INVALID_SOURCE_MANIFEST`.

`UpstreamIdentity.toLocal` receives the backup ID it converts as the optional `upstreamSourceId`, so a source can read the URL layout of an older version. `urlTemplateIdentity` takes optional templates per accepted ID in `accepted`; an ID without its own templates uses the primary ones, and `toUpstream` always uses the primary templates.

An adaptation lists only the IDs it replaced. After the upstream raises the `versionId`, `upstream.sourceId` holds the current ID and the list the older ones:

<!-- manifest-example: adapted -->

```json
{
  "manifestVersion": 1,
  "id": "pt.mangaonline",
  "name": "Manga Online",
  "language": "pt-br",
  "version": "1.0.0",
  "entrypoint": "index.mjs",
  "capabilities": {
    "popular": true,
    "latestUpdates": true,
    "filters": false,
    "dynamicFilters": false,
    "preferences": false,
    "browserVerification": false,
    "imageUrlResolution": false,
    "upstreamIdentity": "offline"
  },
  "upstream": {
    "repository": "https://github.com/keiyoushi/extensions-source",
    "revision": "ef952a64df831c33c29c276d9c283b4cd7633ce1",
    "path": "src/pt/mangaonline",
    "sourceId": "2253598980094211710",
    "license": "Apache-2.0"
  },
  "acceptedUpstreamSourceIds": ["3930085636692943299", "3636158728504296715"]
}
```

An original source puts the current ID of the equivalent extension first, so it becomes the primary ID, and its former names after it:

<!-- manifest-example: original -->

```json
{
  "manifestVersion": 1,
  "id": "pt.taosect",
  "name": "Tao Sect",
  "language": "pt-br",
  "version": "1.0.0",
  "entrypoint": "index.mjs",
  "capabilities": {
    "popular": true,
    "latestUpdates": true,
    "filters": false,
    "dynamicFilters": false,
    "preferences": false,
    "browserVerification": false,
    "imageUrlResolution": false,
    "upstreamIdentity": "offline"
  },
  "acceptedUpstreamSourceIds": ["784276282691018699", "2254206691424219256"]
}
```

## Packages

A package is a gzip-compressed tar archive with `sources.json` (the list of the manifests it contains), the bundled entrypoint, which exports every source as `sources[id] = { manifest, createSource }`, and the licenses and notices of the code it bundles. Archive paths use `/` and portable ASCII segments; absolute paths, backslashes, empty, dot or traversal segments, drive prefixes and links are refused. Bundle the source's dependencies; the host supplies the SDK. Installation never runs package lifecycle scripts, dependency resolution or compilation. The repository index and package format is described in [manga-happiness/extensions-source](https://github.com/manga-happiness/extensions-source).
