# Manga Happiness

[![Checks](https://github.com/manga-happiness/manga-happiness/actions/workflows/checks.yml/badge.svg?branch=master&event=push)](https://github.com/manga-happiness/manga-happiness/actions/workflows/checks.yml?query=branch%3Amaster+event%3Apush)
[![Docker image](https://github.com/manga-happiness/manga-happiness/actions/workflows/docker-publish.yml/badge.svg?branch=master&event=push)](https://github.com/manga-happiness/manga-happiness/actions/workflows/docker-publish.yml?query=branch%3Amaster+event%3Apush)

Manga Happiness is a self-hosted server to find, read and download manga from the sources you install. It keeps a shared library for the people of your server, a reader that works in any browser, and the chapters you download as folders or CBZ files you own.

> [!WARNING]
> Manga Happiness does not host, index or provide any content, and no source is installed by default. You choose which source repositories to add and which sources to install, and source code runs on your server. You are responsible for what you read and download and for complying with the copyright laws of your country and the terms of the sites you use.

## Features

- Add source repositories, install sources one by one and search them all at once. See [sources](docs/sources.md).
- Read in the browser, vertically or page by page, right to left or left to right, from downloaded chapters or online.
- Download chapters to folders or CBZ files, split tall images and convert them to JPEG, WebP or PNG.
- Keep a server library with scheduled chapter checks, automatic downloads, download while reading and removal after reading.
- Give each person a role (reader, curator or administrator), their own library, categories, reading progress and history.
- Sync progress with MyAnimeList, AniList and Kitsu, and send events to your own webhooks.
- Import existing CBZ, ZIP and image folders, and libraries from Mihon backups.
- Read with other apps through the [reading API](docs/reading-api.md) and the [OPDS catalog](docs/opds.md).
- Back up and restore the server from the interface. See [backup and restore](docs/backup-and-restore.md).
- Reach sources with the network handshake of a real browser, and solve the site verifications that remain by hand in a remote browser, or first without anyone, with an optional [trawl](docs/configuration.md#challenge-solvers-and-verifications).
- English and Português (Brasil) interface.

## How to use

You need Docker with Docker Compose.

### 1. Get the files

Put [compose.yaml](compose.yaml) and [.env.example](.env.example) in an empty folder. Save the second file as `.env`, or download both with:

```bash
curl -fsSLo compose.yaml https://raw.githubusercontent.com/manga-happiness/manga-happiness/master/compose.yaml
curl -fsSLo .env https://raw.githubusercontent.com/manga-happiness/manga-happiness/master/.env.example
```

In `.env`, set `MANGA_SECRETS_KEY` to the output of `openssl rand -base64 32` and keep a copy of it somewhere safe. To make the downloaded files belong to your user, uncomment `MANGA_PUID` and `MANGA_PGID` in `compose.yaml` (see [file ownership](docs/configuration.md#file-ownership)).

### 2. Start Manga Happiness

```bash
docker compose up -d
```

Open <http://localhost:8080> or the port set in `MANGA_HTTP_PORT`.

> [!IMPORTANT]
> Create the administrator account before exposing Manga Happiness to the internet: until it exists, whoever opens the server first becomes its administrator. Outside `localhost` or a private encrypted network, serve it behind a reverse proxy with TLS, such as [Caddy](docs/configuration.md#caddy), and consider [two-step sign-in](docs/configuration.md#accounts-and-sign-in).

### 3. Finish the setup

1. Create the administrator account.
2. In **Sources**, add a source repository and install the sources you want. See [sources](docs/sources.md).
3. Search, open a work, add it to the server library and read or download its chapters.

Site verifications go to **Verifications**, where a curator solves them in a remote browser. To let trawl, which the example Compose file includes, try them first, see [Challenge solvers and verifications](docs/configuration.md#challenge-solvers-and-verifications).

## Updating

```bash
docker compose pull
docker compose up -d
```

The `business` and `runtime` volumes and the downloads folder keep your data. Take a backup in **Server settings > Backup and restore** before updating. The example Compose file follows `edge`, the latest build of `master`.

## Documentation and contributing

- [Configuration](docs/configuration.md): variables, volumes, file ownership, reverse proxies, verifications and the optional challenge solvers, proxies and memory.
- [Backup and restore](docs/backup-and-restore.md), [sources](docs/sources.md), [reading API](docs/reading-api.md) and [OPDS](docs/opds.md).
- [Contributing guide](CONTRIBUTING.md) for development, checks and pull requests.
- [Changelog](CHANGELOG.md) and [security policy](SECURITY.md).
- Sources live in [manga-happiness/extensions-source](https://github.com/manga-happiness/extensions-source).

## License

[MIT](LICENSE). Third-party terms are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and [LICENSES](LICENSES).
