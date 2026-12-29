# Sources

A source is a small package that knows how to search one site and read its works. Manga Happiness ships with no sources and no repository: administrators add the repositories they trust and install the sources they want, one by one.

> [!CAUTION]
> Sources run code on your server, with network access and access to the sessions of other sources. There are no per-source permissions. Install only from repositories whose maintainers you trust.

## Add a repository

1. Open **Sources > Repositories** and choose **Add repository**.
2. Paste the address of the repository index (an `index.json` URL) and, for a private repository, the HTTP headers it needs, such as `Authorization`.
3. Save. Adding a repository installs nothing.

The sources of the project are published at:

```text
https://raw.githubusercontent.com/manga-happiness/extensions/master/index.json
```

Their code is in [manga-happiness/extensions-source](https://github.com/manga-happiness/extensions-source). Any other repository that follows the same format works the same way; no repository is official or added by default.

Header values are kept encrypted with `MANGA_SECRETS_KEY` and sent only to the repository's own origin.

## Install and update sources

- **Sources > Sources** lists what the registered repositories offer. Choose **Install source** on the ones you want.
- When a repository publishes a compatible newer version, the installed source shows **Update to** that version. Updating keeps the library, downloads and reading progress. If the new version requires a newer SDK than the runner provides, the screen explains the requirement and the installed version stays available.
- Opening the list of new sources reads every repository index again. That never installs or updates a source.
- The server also reads the indexes by itself every 24 hours and then updates the installed sources to the newest compatible version of the repository they came from. It never installs new ones. Administrators change how often in **Server settings > Catalog and repositories**, or turn it off. A new version runs on your server without asking first: clear **Also update the installed sources** there to keep the refresh and update only by hand.
- A source with unfinished downloads, paused ones included, is updated once they end. A version that failed to install, or an update you cancelled, waits for you to try it again.
- Each source may have its own preferences and, in **Server settings > Proxies**, its own outbound proxy.

Removing a repository keeps the sources already installed from it. Uninstalling a source ends its work in progress; its downloaded chapters stay on disk and readable.

## Search and read

Curators and administrators search one source or all of them in **Search sources**, open a work and add it to the **Server library**, where readers find it. Chapters are read from their download or, without one, online through the source. When a site asks for a verification that no optional challenge solver solves, it appears in **Verifications**, where a curator solves it in a remote browser.

## Writing your own sources

Install the current pre-release of the extractor SDK from public npm with `npm install --save-exact @manga-happiness/extractor-sdk@edge`. Keep the SDK, runtime and testkit on the same exact pre-release when you use them together.

Set `minimumSdk` in the source manifest to the oldest SDK version that supports the source. Use a SemVer version without a pre-release suffix. For an edge pin such as `1.1.0-edge.42`, use `1.1.0`. Keep the same value in the repository index, package declaration and exported manifest. [Extractor SDK guide](../packages/extractor-sdk/README.md) · [Source repository examples and publishing workflow](https://github.com/manga-happiness/extensions-source)
