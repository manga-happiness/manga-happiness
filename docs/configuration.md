# Configuration

Almost everything is configured in the interface, in **Server settings** (administrators) and **Preferences** (each account). The environment holds only what the server needs before it opens its database.

## Environment variables

These go in `.env` and are used by the example [compose.yaml](../compose.yaml):

| Variable                                   | Default                 | Description                                                                                                                                                                                                                                                                                                                                     |
| ------------------------------------------ | ----------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `MANGA_SECRETS_KEY`                        | required                | 32 random bytes in base64 (`openssl rand -base64 32`). Encrypts the secrets kept in the database: repository headers, tracker clients and tokens, webhook headers, proxy credentials, the automatic backup password and the two-step sign-in secrets. The server does not start without it or with another key. Keep a copy outside the server. |
| `MANGA_PUBLIC_URL`                         | `http://localhost:8080` | The address people use to open the application. Links sent by webhooks start with it.                                                                                                                                                                                                                                                           |
| `MANGA_BASE_PATH`                          | empty                   | Serves the whole application under a path prefix. See [reverse proxy and path prefix](#reverse-proxy-and-path-prefix).                                                                                                                                                                                                                          |
| `MANGA_PUID`                               | `10001`                 | User the application runs as, owner of the downloaded chapters. See [file ownership](#file-ownership).                                                                                                                                                                                                                                          |
| `MANGA_PGID`                               | `MANGA_PUID`            | Group of the same files.                                                                                                                                                                                                                                                                                                                        |
| `MANGA_UMASK`                              | `022`                   | umask of the files the application creates, such as `002` to give the group write access.                                                                                                                                                                                                                                                       |
| `MANGA_JVM_XMS` / `MANGA_JVM_XMX`          | `48m` / `128m`          | Initial and maximum heap of the backend. See [memory](#memory).                                                                                                                                                                                                                                                                                 |
| `MANGA_JAVA_EXTRA_OPTIONS`                 | empty                   | Options added after the default JVM options, such as `-Xlog:gc`.                                                                                                                                                                                                                                                                                |
| `MANGA_LISTEN_ADDRESS` / `MANGA_HTTP_PORT` | `127.0.0.1` / `8080`    | Where Compose publishes the application on the host.                                                                                                                                                                                                                                                                                            |
| `MANGA_DOWNLOADS_PATH`                     | `./downloads`           | Host folder mounted at `/downloads`.                                                                                                                                                                                                                                                                                                            |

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

A reverse proxy with TLS in front of Manga Happiness is recommended outside `localhost` and outside a private encrypted network such as Tailscale, but not required: everything works with the server alone.

| With a reverse proxy                                    | Without one                                                                                                   |
| ------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------- |
| HTTPS, with a certificate the proxy obtains             | Plain HTTP: passwords, codes and the session cookie travel unencrypted unless the network itself is encrypted |
| The session cookie is `Secure` and responses carry HSTS | No `Secure` cookie and no HSTS                                                                                |
| Sign-in limits see each visitor's address               | Sign-in limits see the address that connects, which is the visitor's                                          |

The server reads `X-Forwarded-For` and `X-Forwarded-Proto` only from connections that come from the same host or a private network (loopback, `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, link-local and IPv6 private addresses), and uses their last value, the one the nearest proxy wrote. Nothing is configured, and the addresses of your visitors may change freely, behind CGNAT or a mobile network included. The protection of accounts never depends on these headers: a forged one only changes which address a failed sign-in counts against.

Keep `MANGA_LISTEN_ADDRESS=127.0.0.1` so only the proxy reaches the server, and set `MANGA_PUBLIC_URL` to the HTTPS address people open, such as `https://manga.example.org`. The proxy must pass WebSocket upgrades (remote browser of verifications) and must not buffer the event stream. The server already sends its security headers (a content security policy, no framing, `nosniff`, `Referrer-Policy`, and HSTS over HTTPS) and limits JSON request bodies to 1 MiB, so the proxy needs to add neither.

### Caddy

Caddy obtains the certificate, forwards WebSockets and the event stream and sends `X-Forwarded-For` and `X-Forwarded-Proto` by default. With Caddy on the host:

```caddy
manga.example.org {
	reverse_proxy 127.0.0.1:8080
}
```

With Caddy in the same Compose file, it reaches the application by its service name; the application then needs no published port at all:

```yaml
services:
  caddy:
    image: caddy:2
    restart: unless-stopped
    ports:
      - 80:80
      - 443:443
    volumes:
      - ./Caddyfile:/etc/caddy/Caddyfile:ro
      - caddy-data:/data
    networks: [private]

volumes:
  caddy-data:
```

```caddy
manga.example.org {
	reverse_proxy manga-happiness:8080
}
```

Under a path prefix (`MANGA_BASE_PATH=/manga`), use `handle`, which keeps the prefix, and not `handle_path`, which removes it:

```caddy
example.org {
	handle /manga* {
		reverse_proxy 127.0.0.1:8080
	}
}
```

Optional limits, in the global options at the top of the `Caddyfile`, end slow or idle connections. Keep the body timeout generous, since chapter imports and restores upload large files:

```caddy
{
	servers {
		timeouts {
			read_header 10s
			idle 2m
		}
	}
}
```

To check the setup, `curl -sI https://manga.example.org/ | grep -i strict-transport` must print `Strict-Transport-Security`: the server sends it only when it sees the visit arrived over HTTPS, the same condition that makes the session cookie `Secure`.

### nginx

`proxy_pass` goes **without** a trailing slash, so the prefix is kept:

```nginx
location /manga/ {
    proxy_pass http://127.0.0.1:8080;
    proxy_http_version 1.1;
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection $connection_upgrade;
    proxy_buffering off;
}
location = /manga {
    proxy_pass http://127.0.0.1:8080;
}
```

`$connection_upgrade` comes from `map $http_upgrade $connection_upgrade { default upgrade; '' close; }` in the `http` block. Without a prefix, use `location /` with the same directives.

### Path prefix

`MANGA_BASE_PATH` serves everything under a prefix, such as `https://example.org/manga/`. It is read only at startup, never from request headers. `manga`, `/manga` and `/manga/` mean the same; each segment may use ASCII letters, digits, `.`, `_`, `~` and `-`. The path of `MANGA_PUBLIC_URL` must be empty, `/` or the prefix itself. Everything outside the prefix answers 404, and the session cookie uses `Path=/manga/`. If every page answers 404, the proxy is removing the prefix. When you add or change the prefix, update the redirect URIs of your MyAnimeList and AniList clients; **Server settings > Integrations** shows the addresses to register. Health checks use `<prefix>/api/health`.

## Accounts and sign-in

Each account can turn on two-step sign-in in **Account**: after the password, the server asks for a code from an authenticator app (any TOTP app, such as Aegis, 2FAS, Google Authenticator or a password manager). Turning it on shows ten recovery codes once; each one signs in a single time in place of the app. **Keep them outside the server**: an account that loses its phone and its codes can only be recovered by another administrator in **Users**, who can turn its two-step sign-in off, and the only administrator can only recover it by restoring a backup taken while it was off. Reading API keys and OPDS clients keep working without codes.

After five wrong passwords for an account, further attempts wait, longer each time, up to five minutes. A browser where the account signed in before is not held by the failures of others, so another person cannot lock you out of your own devices; a new browser waits. **Account** also lists the active sessions, with the device and address of each, and ends any of them. A session ends after 30 days without use and at the latest 90 days after its sign-in.

## Challenge solvers and verifications

The runner and its browser run inside the application container and are started when needed; **Server settings > Runner** adjusts idle times, workers, memory recycling and runner updates. Source requests leave with the TLS and HTTP/2 handshake of the browser their User-Agent names, so sites that only refuse clients that are not browsers answer without a verification.

When a site still asks for a verification, curators and administrators solve it in a remote browser from **Verifications**. Every verification that ends says why: resolved, expired, no longer needed, cancelled, browser lost, the browser could not open the site, the runner stopped, the site blocks the server, or pages are coming from the solver (see below). When the site blocks the server, the browser sees the site without a challenge while the server's requests are still refused, so solving a verification would not help; the source then opens no verification for 20 minutes, and its operations fail at once with that explanation unless the site answers again.

Solvers are optional. They try to get through a verification before a person is asked, which helps with sites that challenge every visitor and with verifications that come back often. Without one, every verification goes straight to a person. We recommend [trawl](https://github.com/germondai/trawl), which drives a Firefox-based browser and gets through both the challenges of Cloudflare and the checks a site itself asks for.

### Set up trawl

The example Compose file includes trawl, turned off:

1. In `.env`, set `COMPOSE_PROFILES=trawl` and `TRAWL_LOCALE` to the language of most of your sources, for example `TRAWL_LOCALE=pt-BR`.
2. Run `docker compose up -d`.
3. In **Server settings > Runner**, choose **Add solver**, keep the type **Trawl** and its time limit of 120 seconds, give it a name and the address `http://trawl:8191`, and save.

In a Compose file of your own, add this service:

```yaml
trawl:
  image: ghcr.io/germondai/trawl:2.0.1
  restart: unless-stopped
  environment:
    # Its default cache needs a Redis server.
    SESSION_CACHE_DRIVER: memory
    # Always use the browser: a plain request brings no verification cookie.
    SCRAPE_MIN_TIER: '3'
    # One browser, so its User-Agent stays the same.
    BROWSER_POOL_SIZE: '1'
    # Start the browser when it is needed and close it after 10 idle minutes.
    BROWSER_COLD_BOOT: 'true'
    BROWSER_IDLE_TIMEOUT_MS: '600000'
    # The language its browser asks sites for; use the one of most of your sources.
    BROWSER_LOCALE: pt-BR
    # Only if trawl logs "Browser GeoIP lookup failed": your public IP address.
    # BROWSER_GEOIP_IP: 203.0.113.10
  networks: [private]
  shm_size: 1gb
```

- **Disk and memory:** the image takes about 3.5 GB. Trawl uses 200 to 400 MB of memory while its browser is closed and 1 GB or more with it open. With the options above the browser opens only when a verification needs it.
- **Your address:** when its browser opens, trawl asks a public service for your server's IP address, to give the browser the matching time zone. Networks that block those services, as some DNS filters do, need `BROWSER_GEOIP_IP` (`TRAWL_GEOIP_IP` in `.env`).
- **Version:** checks of the site itself need trawl 2.0.0 or newer.
- **Privacy:** never publish the port of a solver. Solvers ask for no password, so whoever reaches one controls its browser and can read the cookies of your sources. Keep it on the private network of your containers.

Trawl is a separate project under the AGPL-3.0 license; Manga Happiness only talks to it over the network.

Any other service with FlareSolverr's `/v1` API also works, with the type **FlareSolverr compatible**. It serves the first two uses below, not the checks of the site itself.

### What a solver is used for

Each solver has the uses you select for it:

| Use                       | What it does                                                                                                                                         |
| ------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------- |
| Cloudflare challenges     | Gets through the page Cloudflare shows in place of a site. The server goes on with the cookies the solver obtained.                                  |
| Delivering pages          | Requests the pages of a source whose site refuses the server, only for sources that allow it. See [Pages through a solver](#pages-through-a-solver). |
| Checks of the site itself | Gets through a check the site asks for one action, such as the Turnstile ToonLivre can require before it opens a chapter. Only with trawl.           |

A check of the site itself belongs to the action that asked for it, so the whole action happens in one place: the source opens the chapter in trawl's browser, as a visitor of the same session, trawl gets through the check, and the server then downloads the images with the cookies of that browser. Only sources that know how to do this without a person use it; the others go straight to **Verifications**. A check that began is never repeated with another solver, because sites count the ones left unfinished: if it does not pass, a person is asked.

Sites can also make their visitors wait, for example after too many chapters. The server respects it and asks nobody: the chapter goes back to the download queue until the time the site gave, up to three attempts, and the reader shows until when it has to wait. **Try now** in **Downloads** tries before that time.

**Logs** shows which solver each attempt used, for what and how it ended, and says why when none was used.

### More than one solver

**Server settings > Runner** keeps a list of up to 8 solvers, tried in the order shown among those with the use the verification needs. The next one is tried when a solver fails, takes longer than its time limit or is offline, and also when it reports success but the site still refuses the server's requests. A person is asked only after the last one. While someone waits on screen, for example for a search, the time left is shared among the solvers still to try; downloads and chapter checks give each solver its full time limit.

### Which User-Agent a source uses

A verification cookie only works with the User-Agent that obtained it, and every solver uses its own. So a source that a solver solved uses that solver's User-Agent from then on, and every other source uses the one of the image's Chromium, the verification browser. The verification browser never uses a solver's: when a person takes over, the source returns to the Chromium's User-Agent. **Sources** shows which one a source uses. An administrator can also give one source a User-Agent of its own there: that source then uses it for its requests and its verification browser and skips the solvers, so every verification it needs is solved by hand.

### Pages through a solver

Some sites open in a solver's browser but refuse the server's requests whatever cookie they carry. For those, an administrator can turn on **Receive pages through the solver when the site refuses the server** in the settings of the source. It is off by default and is the last resort before a person: after every solver was tried, the first one that opened the site and has the use **Delivering pages** requests the source's pages for the server, for up to 20 minutes, and then the solvers are tried again. The server still makes each request itself first, so a site that stops refusing it is used directly at once.

Before turning it on, consider that:

- Each page opens a browser, so searches, chapter lists and checks of that source take several seconds each.
- Images never come through a solver. When the images are on the site that refuses the server, chapters still cannot be read or downloaded.
- The source receives the page as the browser shows it, which some sources may not understand.
- Trawl refuses pages with almost no text. Other solvers may not tell a page from an error page, so a search may show no results where the site reported an error.

### Languages and addresses

Sites can compare languages too. Source requests, the verification browser and automatic browser tasks ask for the language of the source, then English. A solver has one language for every site and takes no other per request: trawl's is `BROWSER_LOCALE`, which the example Compose file fills from `TRAWL_LOCALE` in `.env`. Set it to the language most of your sources use. ToonLivre sends browsers that ask for English to an address that no longer exists, so a solver without Portuguese cannot open it.

A verification cookie also only works from the public address that obtained it, so every solver must reach the internet through the same connection as the server. When one of them uses IPv4 and the other IPv6, the server finds out which one the site accepts and keeps it for that source. A solver on another network, or behind a VPN the server does not use, cannot help.

## Outbound proxies

In **Server settings > Proxies**, add HTTP proxies (`http://host:port`, with an optional user and password) and choose what each one covers: sources, webhooks, trackers, source repositories and runner releases. The first enabled proxy that covers a category is used; without one the connection is direct. Each source can inherit the sources proxy, use its own or use none. Changing the route of a source discards its cookies and browser profile. Basic authentication reaches the proxy without TLS; HTTPS destinations stay encrypted through the tunnel.

## Memory

The default JVM options are `-Xms48m -Xmx128m -XX:+UseSerialGC -XX:TrimNativeHeapInterval=5000 -XX:TieredStopAtLevel=1`. Images are transformed by libvips in separate processes, so count native memory, file cache and conversions when sizing the host. To give the backend more room, raise `MANGA_JVM_XMX`; for full JIT compilation add `MANGA_JAVA_EXTRA_OPTIONS=-XX:TieredStopAtLevel=4`. The `Picked up JAVA_TOOL_OPTIONS` line of the log shows the options in use.

## Logs

Administrators read recent logs of the backend, the runner and the solver in **Logs**, filter them and export them. Logs are kept only in memory (4 MiB by default, set in **Server settings > Diagnostics**) and are lost on restart; the container output (`docker compose logs`) shows the same lines. The logs of a solver are in its own container.
