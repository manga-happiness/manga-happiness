# Changelog

All notable changes to Manga Happiness are documented here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Fixed

- Chapter imports and downloads accept images that end with a line break, spaces or zeros after the image, as some tools and sites save them. Such chapters failed with "not a valid image" although every viewer opens them; images cut before their end, or followed by other data, are still refused.
- Searching the library from Komikku, OPDS clients and the library pages no longer reads every work's stored details or looks at the cover files. The server keeps each work's title and cover in the database and searches only those; existing works are filled in once when the server updates.
- The reading API, the OPDS catalog and the web reader answer faster, so apps such as Komikku no longer time out while listing a work's chapters, for example when confirming a migration. Downloaded chapters are checked against the SHA-256 of their manifest when a download or an import finishes, and reading then checks only their files' names and sizes instead of hashing every page again. Chapter lists now come from the downloaded chapter records without opening any file, so a work with hundreds of chapters answers at once even when the disk is busy; a chapter whose files were removed outside the server stays listed and fails when opened. Chapter lists, page lists and images also no longer read the whole library and every downloaded chapter of the server.
- The library no longer cancels and reloads its page, or blanks it, every time a download is queued or finishes. A change made while the page is loading reads it once more afterwards, keeping the works on screen meanwhile.
- Pages stay responsive while many chapters download at once. The download queue sent to open tabs every second read each job's whole library work, with every chapter, and listed every page of every job; it now reads each work once and sends only the page counts. Listing source operations no longer reads the whole download history for each one, and listing installed sources reads them and their offers once instead of once per source.
- The server no longer keeps a processor core busy while idle once the download history grows. The download queue re-read every finished job twice a second; it now reads only the active queue, and a cancelled or failed download releases its pages once instead of on every pass.
- Verifications solved by FlareSolverr are accepted when it reaches the site over IPv4 and the server over IPv6, or the opposite. The server retries from the other kind of address and keeps the one that works for that source.
- Leaving the web reader cancels the chapter's source requests, including a page list that is still loading.
- Browser verifications already waiting for a person stay available after leaving the web reader.
- Verification access reports when a remote display is unavailable instead of opening a blank desktop that appears expired.
- Hosts without a remote display fail operations that need manual verification without creating an intervention.
- The reader reports when the source challenges the server again after automatic verification.
- Ordinary HTTP failures, including forbidden pages with embedded examples of challenge markup, no longer trigger Cloudflare recovery. The runner logs what triggered recovery.
- Source requests report HTTP errors and invalid responses without prompting for Cloudflare verification. Manual verification appears once the browser finds a challenge that a person can resolve.
- The desktop sidebar spaces its section headings consistently and adjusts to fit the full navigation on Full HD displays without scrolling.
- Library transfer buttons use an upload icon for import and a download icon for export.
- Mihon imports group migrated and merged works by backup identities and combine their progress. Manual work selection shows covers and links to the source site when available.
- Mihon review selects an exact title match from the original source's search results when the backup identity cannot be resolved. Pending entries can be analyzed again before confirmation, and the manual picker opens with the original source when it can identify it.
- Searching many sources at once no longer fails with "Too many migration searches are pending" or a catalog capacity error. Searches wait their turn and every source answers as soon as it can; closing the search cancels the ones still waiting.
- Personal Mihon imports review only favorites, carrying over progress from older entries linked by a migration or merge. If the backup identity cannot be resolved, an exact title from the original source can match an existing server library work even if its stored title has changed. The manual picker starts with the original source when known and can search across all sources in the server library.

### Changed

- **Migrate source** opens a dialog with the global search of the other installed sources for the work's title. Choosing a result compares the current work with it (title, source and chapter count) and offers **Keep downloads** and **Use the new source's name**, both on by default. Without the first, the work's downloaded chapters are deleted after the migration; without the second, the work keeps its current title, also when the new source is updated.
- Each library chapter keeps its release date and each work a predicted release date: its latest release plus the median gap between its 5 latest chapters, at least one day and with no maximum. The forecast moves with every new chapter, however it was found.
- Scheduled chapter checks become **Automatic updates** on a cron expression, every 12 hours by default and at most once a minute. They check only works whose predicted date has arrived, filtered by categories and by options that skip works with unread chapters, works nobody started reading, and completed, cancelled or on-hiatus works. Existing intervals are converted to the matching expression.
- Automatic updates no longer lose a run when the server restarts: missed times make one run and an interrupted run resumes with the works it had not checked.
- **Check now** on the chapter updates page checks the same works an automatic run would. Opening a work queries its source only when the work is due and its chapter list is older than the cache TTL; the work page buttons still check it at any time.
- The chapter updates page shows a summary of each run and lists its works, with covers and links, in a dialog.
- The server log records when each chapter update run starts and ends, the outcome of each work it checks and every due work a filter left out, with the filter.
- Chapter imports show two progress bars while they apply, with the works and chapters already imported out of the total and the work being imported now.
- Downloads now shows unfinished jobs in scheduling order, followed by completed downloads with the most recent first.
- My Library now sorts by latest chapter release by default and can also sort by title in either direction.
- The sidebar footer links the running build's release tag or short commit ID to the corresponding GitHub release or commit. It displays `dev` when neither is available.
- The version and GitHub link stay visible while scrolling the sidebar or the mobile More menu. The browser tab uses the green Manga Happiness logo.
- Source requests leave with the TLS and HTTP/2 handshake of the browser their User-Agent names, through the native impit client the image provides, so sites that refuse clients that are not browsers answer without a verification. The runner does not start without that client.
- Sources can declare what a request is for (a page, a fetch or an image); the server then sends the fetch metadata a browser sends for it. Covers and chapter images fetched through the SDK helpers go as image loads, which sites that refuse other image requests accept.
- FlareSolverr is optional and off in the example `compose.yaml`, which no longer waits for it. If you download the new `compose.yaml` and want to keep FlareSolverr, set `COMPOSE_PROFILES=flaresolverr` in `.env`.

### Added

- **Check SHA-256** in the menu of a downloaded chapter (curators and administrators) compares every file with the SHA-256 of its manifest. A mismatch lists the pages that differ and offers to download the chapter again; the current files stay readable until the new download replaces them.
- Each tracker connection in **Preferences > Trackers** can **Synchronize the whole library** every 12 or 24 hours (off by default). Every work of My Library linked to that account is compared and the higher chapter count wins: chapters are marked read here when the service is ahead, and the service is updated when it is behind. Counters are never lowered and no links are created.
- Server logs record every read counter that tracker synchronization changes, here or at the service, with the user, the work, the chapters and the reason (chapter read, automatic synchronization, synchronization on open, manual mark or edit), and when each periodic library synchronization starts and ends.
- The reading API catalog (`GET /api/reading/v1/manga`) accepts `downloaded=true` to list only works with at least one downloaded chapter, so read-only clients can hide works that would open to an empty chapter list. The filter reads only the server's download records, so it answers about as fast as the unfiltered catalog.
- The chapter import can import a chapter the source no longer has into a **local chapter** of the work. When no chapter of the work matches, the review fills in a local chapter with the recognized number and a name (a CBZ's `ComicInfo.xml` title, otherwise the file name), which you can change or swap for a listed chapter. Local chapters are marked with an icon on the work page, are read only from their files and leave the work when their files are deleted. If the source later lists a chapter with the same number, both are merged and the imported files stay with it.
- Server logs show source HTTP statuses, including redirects, with severity based on the status code.
- Pause, resume, or stop all unfinished downloads from the Downloads page.
- Administrators can request all available source updates from the installed sources page.
- The chapter download menu can queue all available chapters that are not already downloaded or queued, even after the work has been read.
- Source authors can install aligned SDK, runtime and testkit packages from npm. Manga Happiness explains when a source installation or update requires a newer SDK and keeps the installed version available.
- Curators and administrators can stop an active verification and clear finished verifications from the list.
- Every verification says why it ended. A new ending, "the site blocks the server", ends a verification at once when the browser sees the site without a challenge while the server's requests stay refused; the source then opens no verification for 20 minutes.
- First public version: manga discovery through the sources you install, a shared server library, a browser reader, downloads to folders or CBZ, accounts with roles, reading progress, trackers, webhooks, chapter import, the reading API, the OPDS catalog, backups and the `ghcr.io/manga-happiness/manga-happiness` image.
