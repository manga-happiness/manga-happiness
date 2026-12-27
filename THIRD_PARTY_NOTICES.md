# Third-party notices

The root MIT license applies to original Manga Happiness code. It does not
replace the terms of adapted upstream code or bundled dependencies.

## Keiyoushi extensions-source

- Upstream: https://github.com/keiyoushi/extensions-source
- Reference: `ef952a64df831c33c29c276d9c283b4cd7633ce1`
- Paths: `src/pt/mangalivre/` (ToonLivre) and `src/pt/mangaflix/` (MangaFlix).
- Attribution: Keiyoushi extensions-source and its contributors, including the
  Tachiyomi extensions contributors whose work the project continues.
- Terms: Apache License 2.0; the exact upstream license is retained in
  `LICENSES/Keiyoushi-Apache-2.0.txt`.
- Adaptations: TypeScript ports of discovery, metadata, page acquisition,
  and reader verification behavior, replacing Android APIs with SDK capabilities.
  Each adapted file must identify the upstream path/revision and modifications.

## Komikku

- Upstream: https://github.com/komikku-app/komikku
- Reference: `290267dd4c99f5b46812240fb0e4bc6b3ee8c562`
- Paths: `core/common/src/main/kotlin/tachiyomi/core/common/util/system/ImageUtil.kt`
  and `app/src/main/java/eu/kanade/tachiyomi/data/download/Downloader.kt`.
- Attribution: Komikku and Tachiyomi contributors.
- Terms: Apache License 2.0; the exact upstream license is retained in
  `LICENSES/Komikku-Apache-2.0.txt`.
- Adaptations: JVM image processing with a configured server target
  height, integer aspect-ratio classification, ordered equal-height parts,
  preservation of animations, and JPEG output. No Android UI is included.
- Mihon backup format: the field numbers of
  `app/src/main/java/eu/kanade/tachiyomi/data/backup/models/` (`Backup`, `BackupManga`,
  `BackupChapter`, `BackupCategory`, `BackupTracking`, `BackupHistory`, `BackupSource`,
  `BackupPreference`), read at the local Komikku revision `617c8788d5` and shared with Mihon
  (https://github.com/mihonapp/mihon, Apache License 2.0, Mihon and Tachiyomi contributors).
  Komikku's `BackupMergedMangaReference` field numbers also identify the members of a merged work.
  Adaptation: an independent Kotlin protobuf reader/writer in
  `backend/infrastructure/.../mihon/TachibkCodec.kt` covering only the fields the import and
  export use; no Mihon code is copied. The file carries the origin and modifications.
- Chapter updates paths: `domain/src/main/java/tachiyomi/domain/chapter/service/ChapterRecognition.kt`,
  `domain/src/main/java/tachiyomi/domain/manga/interactor/FetchInterval.kt` and
  `app/src/main/java/eu/kanade/domain/chapter/interactor/SyncChaptersWithSource.kt`.
- Chapter updates adaptations: Kotlin domain services in
  `backend/domain/.../catalog/ChapterNumber.kt` (number recognized from the chapter name,
  exact decimals, Portuguese prefixes), `backend/domain/.../services/ChapterIntervalBusinessService.kt`
  (smart check interval over the durable chapter list, injected clock, fixed curator interval,
  doubled interval also used for the next date) and
  `backend/domain/.../services/ChapterListBusinessService.kt` (repost recognition by canonical
  number, chapters kept as unavailable instead of deleted). Each file carries the upstream path,
  revision and its modifications.

Neither reference has a root `NOTICE` file at the pinned revision (GitHub contents
API checked during bootstrap). Preserve any additional notices found in adapted
subdirectories/files. Retain upstream copyright/license notices verbatim where
present. Describe modifications prominently in adapted source files. Apache-2.0
adaptations are not represented as exclusively MIT.

## Primer Octicons

- Upstream: https://github.com/primer/octicons/blob/v19.19.0/icons/mark-github-16.svg
- Path: `frontend/src/assets/github.svg` (the GitHub mark, tinted to match the sidebar).
- Terms: MIT; the upstream license is retained in `LICENSES/Primer-Octicons-MIT.txt`.

## Distribution

Every distribution must contain `LICENSE`, this file, and the entire `LICENSES/`
directory. These files are maintained in the repository and copied into `/app/`
in the application image and `META-INF/` in the backend JAR. Review them when
bundled dependencies or their versions change. JVM dependencies retain their
original embedded license and NOTICE files inside their JARs in `lib/`.

## TypeScript, UI and browser libraries

Principal components. See the browser attributions below and the runner's
`DEPENDENCY_NOTICES.txt` for the terms of dependencies bundled in the runner.

| Components                        | Version       | Terms                                                        |
| --------------------------------- | ------------- | ------------------------------------------------------------ |
| Angular / CDK                     | 22.3.0        | MIT                                                          |
| Optimus UI and companion packages | 2.0.2         | MIT                                                          |
| Lucide for Angular                | 1.79.0        | ISC with Feather portions under MIT                          |
| Tailwind CSS (build-time output)  | 4.3.5         | MIT; generated utilities ship in the Angular stylesheet      |
| RxJS                              | 7.8.2         | Apache-2.0                                                   |
| Panzoom (`@panzoom/panzoom`)      | 4.6.2         | MIT, Timmy Willison                                          |
| uqr (QR codes, drawn in the page) | 0.1.3         | MIT, Project Nayuki and Anthony Fu                           |
| noVNC                             | 1.7.0         | MPL-2.0 core; bundled portions have their own retained terms |
| Playwright / Playwright Core      | 1.65.1        | Apache-2.0, Microsoft and Puppeteer notices retained         |
| ws                                | 8.23.0        | MIT                                                          |
| tough-cookie                      | 6.1.1         | BSD-3-Clause                                                 |
| undici                            | 8.13.1        | MIT                                                          |
| impit (and its platform binary)   | 0.14.10       | Apache-2.0, Apify; see the impit section below               |
| parse5                            | 8.1.1         | MIT                                                          |
| entities                          | 9.0.0         | BSD-2-Clause                                                 |
| ultrahtml                         | 1.7.0         | MIT, Nate Moore                                              |
| Ajv                               | 8.20.0        | MIT                                                          |
| Zod                               | 4.6.7         | MIT                                                          |
| tslib                             | 2.8.1 / 2.9.1 | 0BSD                                                         |

The Angular application serves the unmodified noVNC npm source, `AUTHORS`, nested
license texts and vendor source at `third-party/novnc/`, relative to the
application's base path. This preserves MPL corresponding-source access.

### Browser bundle attributions

The MIT permission notice below applies to the following components:

- Angular Common, Core, Forms, Platform Browser and Router 22.3.0: Copyright (c)
  2010-2026 Google LLC. <https://angular.dev/license>
- Angular CDK 22.3.0: Copyright (c) 2026 Google LLC.
- Optimus UI and its Motion, Styled, Styles, Themes and Utils packages 2.0.2:
  Copyright (c) 2026 OpenNG; Copyright (c) 2016-2026 PrimeTek (as per the PrimeNG
  community version license).
- `@ngx-translate/core` 18.1.0: Copyright (c) 2018 Olivier Combe; Copyright (c)
  2024 Andreas Löw / CodeAndWeb GmbH.
- `broadcast-channel` 7.4.0: Copyright (c) 2018 Daniel Meyer.
- `oblivious-set` 2.0.0: Copyright (c) 2020 Daniel Meyer.
- Panzoom 4.6.2: Copyright 2016-2019 Timmy Willison.
- Tailwind CSS 4.3.5: Copyright (c) Tailwind Labs, Inc.
- `uqr` 0.1.3: Copyright (c) Project Nayuki; Copyright (c) 2023 Anthony Fu. The
  upstream license is retained in `LICENSES/Uqr-MIT.txt`.

```text
Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

`LICENSES/Lucide-ISC.txt` includes the terms for Lucide and the icons derived
from Feather. The Apache-2.0 text in `LICENSES/Keiyoushi-Apache-2.0.txt` also
applies to RxJS 7.8.2 (Copyright (c) 2015-2018 Google, Inc., Netflix, Inc.,
Microsoft Corp. and contributors) and `unload` 2.4.1 (Copyright 2015-2016 Netflix,
Inc., Microsoft Corp. and contributors).

`tslib` 2.8.1 and 2.9.1 use the following 0BSD terms:

```text
Copyright (c) Microsoft Corporation.

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH
REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF MERCHANTABILITY
AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY SPECIAL, DIRECT,
INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM
LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR
OTHER TORTIOUS ACTION, ARISING OUT OF OR IN CONNECTION WITH THE USE OR
PERFORMANCE OF THIS SOFTWARE.
```

## JVM libraries

The backend executable JAR runs with its dependency JARs in `lib/`, unmodified:

| Components                                                                 | Version             | Terms                                                       |
| -------------------------------------------------------------------------- | ------------------- | ----------------------------------------------------------- |
| Kotlin stdlib 2.4.21, reflect 2.3.21 (from Exposed), JetBrains annotations | 2.4.21 / 23.0.0     | Apache-2.0                                                  |
| kotlinx.coroutines, kotlinx.serialization, kotlinx-io, kotlinx-datetime    | 1.11 / 1.13 / 0.9.3 | Apache-2.0                                                  |
| Ktor server (CIO, WebSockets, StatusPages, YAML config) and client (Java)  | 3.6.2               | Apache-2.0, JetBrains                                       |
| Exposed core/JDBC/java-time                                                | 1.6.1               | Apache-2.0, JetBrains                                       |
| Flyway Core                                                                | 12.11.0             | Apache-2.0, Red Gate                                        |
| HikariCP                                                                   | 7.1.0               | Apache-2.0                                                  |
| SQLite JDBC                                                                | 3.54.1.0            | Apache-2.0, retained Zentus BSD terms; SQLite public domain |
| Jackson core/databind 3.1.4 and annotations 2.21 (transitive, from Flyway) | 3.1.4 / 2.21        | Apache-2.0                                                  |
| Typesafe Config, kaml, SnakeYAML Engine KMP, yamlkt, Okio                  | (from Ktor/kaml)    | Apache-2.0                                                  |
| uri-kmp, urlencoder-lib                                                    | 0.0.21 / 1.6.0      | Apache-2.0                                                  |
| Bouncy Castle provider (`bcprov-jdk18on`)                                  | 1.87                | MIT-style Bouncy Castle Licence, text retained in its JAR   |
| SLF4J API                                                                  | 2.0.20              | MIT                                                         |
| JSON Schema Validator (`io.github.optimumcode`)                            | 0.5.5               | MIT, `LICENSES/JsonSchemaValidator-MIT.txt`                 |
| karacteristics                                                             | 0.0.8               | MIT, `LICENSES/Karacteristics-MIT.txt`                      |
| kotlin-codepoints                                                          | 0.11.0              | MIT, `LICENSES/KotlinCodepoints-MIT.txt`                    |
| doistx-normalize                                                           | 1.3.3               | MIT, `LICENSES/DoistxNormalize-MIT.txt`                     |

The JSON Schema Validator validates private runner payloads. karacteristics,
kotlin-codepoints and doistx-normalize are its runtime dependencies. Those four
JARs carry no license text, so the exact upstream texts are kept in `LICENSES/`.
JetBrains, Apache, FasterXML, Red Gate and other upstream attributions remain
applicable. The pinned Apache-2.0 text in `LICENSES/` covers the standard
license. Dependency-specific notices embedded in JARs remain intact.

Logback Classic/Core 1.6.6 is used under its EPL-2.0 option. Its exact upstream
dual-license notice and the EPL text are in `LICENSES/Logback-NOTICE.txt` and
`LICENSES/EPL-2.0.txt`. The libraries are unmodified. Their corresponding source
is available under EPL-2.0 from the [Logback 1.6.6 source tree](https://github.com/qos-ch/logback/tree/a9ee8019ee183e076ff5477957dbf90c4b04dd92)
(upstream tag `v_1.6.6`). Use the repository's **Code → Download ZIP** action or
check out that revision; the sources are in `logback-classic/` and `logback-core/`.

## Container platform

The server uses Node.js 26.13.0/npm 12.2.2 and Eclipse Temurin OpenJDK 25.0.2+10.
Node/npm terms and the JRE `legal/` tree remain in the images and are copied into
the distribution bundle. OpenJDK has GPL-2.0 with the Classpath Exception and
additional component notices; it is a separate unmodified runtime.

The application image embeds the runner and its solver. The solver controls the
Chromium build that Playwright 1.65.1 pins (Chrome for Testing 159.0.8154.6,
installed at image build with `playwright install --with-deps chromium`); its
bundled license and third-party notice files remain in the browser directory under
`/opt/manga/ms-playwright`. The Playwright and playwright-core packages (Apache-2.0)
are copied with their `LICENSE` and `NOTICE` files to `/opt/manga/node_modules`.
Display components are the Ubuntu Xvfb and x11vnc packages (X.Org/component
terms; x11vnc GPL-2.0), started only during a human intervention, plus the
fonts-liberation and fonts-noto-color-emoji packages. The runner launcher
`/usr/local/bin/manga-runner-launcher` is original MIT code built from
`infra/launcher/` and statically linked against the GNU C Library (LGPL-2.1-or-later
with the static-linking exception for its startup code); its build stage records
the Ubuntu glibc source package version in the image build log.

The bundled runner (and every published runner release) is an esbuild bundle of
this repository's packages and their production npm dependencies. Its
`runner/DEPENDENCY_NOTICES.txt` lists each bundled package with its version,
license and license/notice texts, and is available in the application image at
`/opt/manga/runner/DEPENDENCY_NOTICES.txt`. Source packages that bundle npm
dependencies carry the same kind of file, `DEPENDENCY_NOTICES.txt`, generated by
the publication tool.

The development-only runner image (`infra/runner.Dockerfile`) is Debian-based and
carries the same Playwright Chromium, Xvfb and x11vnc components.

The Ubuntu backend image invokes libvips 8.15.1 as a separate process.
The Ubuntu package `libvips-tools=8.15.1-1.1build4` and its dependencies are
recorded in the platform inventory, with the LGPL-2.1-or-later terms and
retained component licenses in the captured package copyright files.
libvips decodes AVIF through libheif 1.17.6 with its AV1 decoder plugin, the
Ubuntu package `libheif-plugin-aomdec=1.17.6-1ubuntu4.12` (libheif under
LGPL-3.0-or-later), which uses libaom (BSD-2-Clause); both are recorded in the
same platform inventory with their captured copyright files. The
development-only libvips image (`infra/vips-dev.Dockerfile`) installs the same
two pinned packages on Ubuntu 24.04.

`infra/capture-platform-notices.sh` captures the actual installed Debian package
and source-package versions, all `/usr/share/doc/*/copyright` files and common
license texts under `third-party/platform/`. This inventory, not the examples
above, is authoritative for each rebuilt image. The platform programs run as
separate processes; their copyleft terms do not change the original application
license. The project supplies Docker build recipes for local installations.
Redistributors of platform binaries must also provide the corresponding sources
or applicable source offer under those packages' terms; retain the captured source
package/version inventory and obtain sources from the Debian or Ubuntu
repositories matching the build. The application image does not include these
platform source archives.

## impit

The source runtime sends source traffic through impit 0.14.10
(<https://github.com/apify/impit/tree/js-0.14.10>), a native Node.js addon under the
Apache License 2.0. Copyright 2018 Apify Technologies s.r.o. The npm packages do not
ship the license text, so its upstream `LICENSE.md` of that release is included in
`LICENSES/Impit-Apache-2.0.txt` and placed as `LICENSE.md` in both package folders
of the images. It is unmodified. Its binary statically links Rust crates published
under MIT, Apache-2.0, ISC and BSD-style terms (among them reqwest, hyper, h2 and
rustls, the last three as Apify forks), as distributed by the impit project. The
images copy `impit` and the binary package of their architecture (`impit-linux-x64-gnu` or
`impit-linux-arm64-gnu`) to `/opt/manga/node_modules`, outside the runner bundle, and runner
releases use that copy.

## JMustache

The JVM includes JMustache 1.16, which renders webhook templates, under the
BSD 3-Clause License. Copyright (c) 2010, Michael Bayne. Its license is included
in `LICENSES/JMustache-BSD-3-Clause.txt` and distributed with backend artifacts.
It is unmodified. Upstream: <https://github.com/samskivert/jmustache/tree/jmustache-1.16>.

## Swagger UI

The JVM includes Swagger UI 5.25.3 (the `org.webjars:swagger-ui:5.25.3` webjar), which
renders the reading API contract at `/api/reading/v1/docs`, under the Apache License 2.0.
Copyright SmartBear Software Inc. Its license is included in `LICENSES/SwaggerUI-Apache-2.0.txt`
and distributed with backend artifacts. It is unmodified; the page only configures it.
Upstream: <https://github.com/swagger-api/swagger-ui/tree/v5.25.3>.
