# Standalone extractor development

The testkit imports a source factory and calls its public SDK methods. It does
not start Spring, Angular, SQLite or the production runner. Node 26.13.0 and npm
12.2.2 are sufficient for this workflow.

It has no dependency on concrete sources. Pass an explicit factory/module to
`loadSource`, or construct the exported `SourceCatalog` with explicit manifest
and factory pairs. An empty catalog remains empty. The source repository
[manga-happiness/extensions-source](https://github.com/manga-happiness/extensions-source)
uses these contract packages at exact versions.

From the repository root, on Windows or Linux:

```sh
npm ci
npm run build
npm run test --workspace @manga-happiness/extractor-testkit
```

The integration tests start only a controlled local HTTP source, run the compiled
CLI as a separate Node process, and execute `examples/direct-import.mjs`. They
verify search, manga details/chapters, opaque chapter serialization, pages and
image bytes. These are controlled tests, not real-site smoke results.

## CLI

```sh
npm run extractor -- --factory ./path/to/source/dist/index.js --method getSearchManga --input search.json
npm run extractor -- --factory ./path/to/source/dist/index.js --method getMangaUpdate --input update.json
npm run extractor -- --factory ./path/to/source/dist/index.js --method getPageList --input chapter.json
npm run extractor -- --factory ./path/to/source/dist/index.js --method getImage --input page.json --output page.png
```

The module must export `createSource`; use `--export <name>` for another factory.
Package names and local absolute/relative module paths are accepted. All public
methods are supported:

| Method                                | JSON input                                                              |
| ------------------------------------- | ----------------------------------------------------------------------- |
| `getSearchManga`                      | `{ "page": 1, "query": "title", "filters": {} }`                        |
| `getPopularManga`, `getLatestUpdates` | `{ "page": 1 }`                                                         |
| `getMangaUpdate`                      | `{ "manga": <reference>, "fetchDetails": true, "fetchChapters": true }` |
| `getPageList`                         | A complete chapter reference returned by the source                     |
| `getImageUrl`, `getImage`             | A complete page reference returned by the source                        |
| `getCover`                            | A complete manga returned by the source; requires `--output`            |
| `getFilters`, `getPreferences`        | No input required                                                       |

Results are JSON on stdout. Errors are JSON on stderr with exit status 1;
unsupported optional methods are explicit errors. `getImage` requires `--output`
and writes a binary file, returning only its path/type/byte count as JSON. It
streams through `.part` and atomically links the complete file without replacing
existing output. Interrupted/failed new partials are removed. Ctrl+C cancels the
operation through the SDK.

`--preferences preferences.json` supplies source preference values. An optional
`--identity identity.json` initializes the shared memory session:

```json
{
  "identity": { "userAgent": "Your configured browser User-Agent", "policy": "fixed" },
  "cookies": [{ "url": "https://source.example/", "cookie": "name=value; Path=/; Secure; HttpOnly" }]
}
```

Keep identity files outside Git. Cookies retain domain/path semantics; they are
not installed as one global header. For persistence and complete browser/solver
configuration, use `--runtime-config runtime.json`; see `../source-runtime/README.md`.
The CLI imports that shared runtime rather than duplicating its recovery path.

## Direct import

`examples/direct-import.mjs` demonstrates the full public chain and saves one
image using the same streaming writer:

```sh
node examples/direct-import.mjs ./path/to/source/dist/index.js preferences.json "title" page.png
```

The file dynamically imports a public factory, creates an injectable SDK context,
then directly calls `getSearchManga`, `getMangaUpdate`, `getPageList`, and `getImage`.
There is no source registry or runner involved. Source guides and real smoke
instructions are in
[manga-happiness/extensions-source](https://github.com/manga-happiness/extensions-source). The application
smoke utility accepts `--source <id> --module <trusted compiled ESM entry>` and
uses disposable runtime sessions by default.

## Browser fakes

`FakeBrowserCapability` stands for the host's browser in source tests. `run` gets the page
of `page` (a `FakeBrowserPage` with a programmable `evaluate` by default). For a
verification with an automatic way, give it a `checkPage`, usually a `FakeCheckPage`,
whose `pass` answers what the test decides:

```js
const page = new FakeCheckPage({ evaluate: (script) => answerFor(script), pass: () => true });
const context = { ...base, browser: new FakeBrowserCapability({ checkPage: () => page }) };
```

It records `visited`, `evaluations` and `passed`. A check the source did not declare and a
result its `validate` refuses fail as they do in a real host.
