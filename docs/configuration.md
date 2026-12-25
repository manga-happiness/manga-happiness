# Configuration

Almost everything is configured in the interface, in **Server settings** (administrators) and **Preferences** (each account). The environment holds only what the server needs before it opens its database.

## Environment variables

These go in `.env` and are used by the example [compose.yaml](../compose.yaml):

| Variable                                   | Default                 | Description                                                                                                                                                                                                                                                                                                       |
| ------------------------------------------ | ----------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `MANGA_SECRETS_KEY`                        | required                | 32 random bytes in base64 (`openssl rand -base64 32`). Encrypts the secrets kept in the database: repository headers, tracker clients and tokens, webhook headers, proxy credentials and the automatic backup password. The server does not start without it or with another key. Keep a copy outside the server. |
| `MANGA_PUBLIC_URL`                         | `http://localhost:8080` | The address people use to open the application. Links sent by webhooks start with it.                                                                                                                                                                                                                             |
| `MANGA_BASE_PATH`                          | empty                   | Serves the whole application under a path prefix. See [reverse proxy and path prefix](#reverse-proxy-and-path-prefix).                                                                                                                                                                                            |
| `MANGA_PUID`                               | `10001`                 | User the application runs as, owner of the downloaded chapters. See [file ownership](#file-ownership).                                                                                                                                                                                                            |
| `MANGA_PGID`                               | `MANGA_PUID`            | Group of the same files.                                                                                                                                                                                                                                                                                          |
| `MANGA_UMASK`                              | `022`                   | umask of the files the application creates, such as `002` to give the group write access.                                                                                                                                                                                                                         |
| `MANGA_JVM_XMS` / `MANGA_JVM_XMX`          | `48m` / `128m`          | Initial and maximum heap of the backend. See [memory](#memory).                                                                                                                                                                                                                                                   |
| `MANGA_JAVA_EXTRA_OPTIONS`                 | empty                   | Options added after the default JVM options, such as `-Xlog:gc`.                                                                                                                                                                                                                                                  |
| `MANGA_LISTEN_ADDRESS` / `MANGA_HTTP_PORT` | `127.0.0.1` / `8080`    | Where Compose publishes the application on the host.                                                                                                                                                                                                                                                              |
| `MANGA_DOWNLOADS_PATH`                     | `./downloads`           | Host folder mounted at `/downloads`.                                                                                                                                                                                                                                                                              |

## Volumes

| Container path            | Contents                                                                                                                    |
| ------------------------- | --------------------------------------------------------------------------------------------------------------------------- |
| `/var/lib/manga-business` | `data/` (database, backups, covers and work files), `source-packages/` (installed sources) and `runner/` (runner releases). |
| `/var/lib/manga-runtime`  | Sessions, cookies and browser profiles of the sources.                                                                      |
| `/downloads`              | `library/` with the downloaded chapters and `staging/` with the work in progress.                                           |

Do not edit the database or the sessions while the container runs.

### Download folders

Every chapter of a work is in one folder of `library/`, named after the work and its ID on this server, whatever source each chapter came from:

```text
library/
  Solo Leveling [mh-01JFABCDEFGHJKMNPQRSTVWXYZ]/
    chapter-Chapter 1-<download id>.cbz
    chapter-Chapter 2-<download id>.cbz
```

The folder gets its name once, when it is created, and keeps it: moving the work to another source or renaming it does not change the folder, whose ID is what names the work. Each chapter number has one file: downloading it again, from any source or version, replaces the previous file. You can keep other files, such as a cover for another reader, in the folder; the server never touches them. Do not rename the folders or the chapters: the server manages them.

## File ownership

By default the application runs as user and group `10001`, so downloaded chapters belong to `10001:10001` on the host and other apps (or you) may not be able to change them. To make them belong to your user, set `MANGA_PUID` and `MANGA_PGID` on the service (run `id` on the host to see yours):

```yaml
environment:
  MANGA_PUID: 1000
  MANGA_PGID: 1000
  # Optional: 002 also gives the group write access.
  MANGA_UMASK: '002'
```

- Do not use Compose's `user:` option instead: the container has to start as root to prepare its volumes, and it stops with an error if it does not.
- The application never runs as root: `0` is refused for both variables.
- **`10002` and `10003` are reserved.** The runner, which executes the code of the installed sources, always runs as user `10002` and reads the installed sources through group `10003`. `MANGA_PUID=10002` and `MANGA_PGID` set to `10002` or `10003` are refused, because they would let source code read your data. There is no setting to change the runner's identity.
- `MANGA_UMASK` must keep every access for the owner and read access for the group, such as `022`, `027` or `002`: the runner reads the installed sources through the group. Values such as `077` are refused.
- On every start the application takes ownership of its own volumes and of the `library/` and `staging/` folders of the downloads volume. It does not touch the mounted folder itself nor the chapters inside `library/`, and it stops with an error if the chosen user cannot write there. Other users get no access to `library/` and `staging/`, so the runner never reaches a download; share the library with other apps through the group of `MANGA_PGID`.
- If you change `MANGA_PUID` after chapters were downloaded by another user, give them to the new one once, for example `sudo chown -R 1000:1000 ./downloads`.

Do not add `security_opt: [no-new-privileges]` to the application: the runner launcher needs its file capabilities to switch to the runner user, and the runner does not start without them.

## Reverse proxy and path prefix

Outside `localhost`, keep `MANGA_LISTEN_ADDRESS=127.0.0.1` and publish Manga Happiness through a reverse proxy with TLS, so the session cookie is `Secure`. The proxy must pass WebSocket upgrades (remote browser of verifications) and must not buffer the event stream.

`MANGA_BASE_PATH` serves everything under a prefix, such as `https://example.org/manga/`. It is read only at startup, never from request headers. `manga`, `/manga` and `/manga/` mean the same; each segment may use ASCII letters, digits, `.`, `_`, `~` and `-`. The path of `MANGA_PUBLIC_URL` must be empty, `/` or the prefix itself. Everything outside the prefix answers 404, and the session cookie uses `Path=/manga/`.

nginx example, with `proxy_pass` **without** a trailing slash so the prefix is kept:

```nginx
location /manga/ {
    proxy_pass http://127.0.0.1:8080;
    proxy_http_version 1.1;
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection $connection_upgrade;
    proxy_buffering off;
}
location = /manga {
    proxy_pass http://127.0.0.1:8080;
}
```

`$connection_upgrade` comes from `map $http_upgrade $connection_upgrade { default upgrade; '' close; }` in the `http` block. If every page answers 404, the proxy is removing the prefix. When you add or change the prefix, update the redirect URIs of your MyAnimeList and AniList clients; **Server settings > Integrations** shows the addresses to register. Health checks use `<prefix>/api/health`.

## FlareSolverr and verifications

The runner and its browser run inside the application container and are started when needed; **Server settings > Runner** adjusts idle times, workers, memory recycling and runner updates. Source requests leave with the TLS and HTTP/2 handshake of the browser their User-Agent names, so sites that only refuse clients that are not browsers answer without a verification.

When a site still asks for a verification, curators and administrators solve it in a remote browser from **Verifications**. Every verification that ends says why: resolved, expired, no longer needed, cancelled, browser lost, the browser could not open the site, the runner stopped, or the site blocks the server. That last one means the browser sees the site without a challenge while the server's requests are still refused, so solving it would not help; the source then opens no verification for 20 minutes, and its operations fail at once with that explanation unless the site answers again.

FlareSolverr is optional. It tries to solve a verification automatically before a person is asked, which helps with sites that challenge every visitor and with verifications that come back often. Without it, every verification goes straight to a person. To use it with the example Compose file, set `COMPOSE_PROFILES=flaresolverr` in `.env`, run `docker compose up -d`, and set `http://flaresolverr:8191` as the FlareSolverr address in **Server settings > Runner**. Leave the address empty to stop using it.

A verification cookie only works with the User-Agent that obtained it, and FlareSolverr always uses its own. So source requests, FlareSolverr and the verification browser all use FlareSolverr's User-Agent, which the server asks FlareSolverr for when it starts and when you change the address; without FlareSolverr they use the User-Agent of the image's Chromium, the verification browser. **Server settings > Runner** shows the one in use and where it comes from. An administrator can give one source a User-Agent of its own in **Sources**: that source then uses it for its requests and its verification browser and skips FlareSolverr, so every verification it needs is solved by hand.

Sites can compare languages too. Source requests, the verification browser and automatic browser tasks ask for the language of the source, then English. FlareSolverr has one language for every site and takes no other per request: its `LANG` variable, which the example Compose file fills from `FLARESOLVERR_LANG` in `.env` (`en-US,en` by default). Set it to the language most of your sources use, for example `FLARESOLVERR_LANG=pt-BR,pt,en-US,en`. If you run FlareSolverr from a Compose file of your own, set `LANG` there: without it, its image asks sites for a language named `C.UTF-8`, which no browser does.

The cookie also only works from the public address that obtained it, so FlareSolverr must reach the internet through the same connection as the server. When one of them uses IPv4 and the other IPv6, the server finds out which one the site accepts and keeps it for that source. A FlareSolverr on another network, or behind a VPN the server does not use, cannot help.

## Outbound proxies

In **Server settings > Proxies**, add HTTP proxies (`http://host:port`, with an optional user and password) and choose what each one covers: sources, webhooks, trackers, source repositories and runner releases. The first enabled proxy that covers a category is used; without one the connection is direct. Each source can inherit the sources proxy, use its own or use none. Changing the route of a source discards its cookies and browser profile. Basic authentication reaches the proxy without TLS; HTTPS destinations stay encrypted through the tunnel.

## Memory

The default JVM options are `-Xms48m -Xmx128m -XX:+UseSerialGC -XX:TrimNativeHeapInterval=5000 -XX:TieredStopAtLevel=1`. Images are transformed by libvips in separate processes, so count native memory, file cache and conversions when sizing the host. To give the backend more room, raise `MANGA_JVM_XMX`; for full JIT compilation add `MANGA_JAVA_EXTRA_OPTIONS=-XX:TieredStopAtLevel=4`. The `Picked up JAVA_TOOL_OPTIONS` line of the log shows the options in use.

## Logs

Administrators read recent logs of the backend, the runner and the solver in **Logs**, filter them and export them. Logs are kept only in memory (4 MiB by default, set in **Server settings > Diagnostics**) and are lost on restart; the container output (`docker compose logs`) shows the same lines. FlareSolverr logs are in its own container.
