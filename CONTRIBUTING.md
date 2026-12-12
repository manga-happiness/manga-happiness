# Contributing

Thanks for helping. Bug reports, ideas and pull requests are welcome. For security problems, follow the [security policy](SECURITY.md) instead of opening an issue.

## Before you start

- Read [AGENTS.md](AGENTS.md): it holds the architecture rules, module boundaries and conventions every change follows (they apply to people as well as to coding agents).
- Sources do not live here. To add or fix a source, contribute to [manga-happiness/extensions-source](https://github.com/manga-happiness/extensions-source).
- Code, commits, pull requests and documentation are in English. Interface text has `en-us` and `pt-br` translations.

## Requirements

- Node.js **26.13.0** and npm **12.2.2** (`npm install --global npm@12.2.2`).
- Temurin Java **25** (the Gradle wrapper brings Gradle and Kotlin).
- Docker with Compose, for FlareSolverr, libvips on Windows and the image build.
- On Linux, libvips (`libvips-tools`) and an AVIF decoder plugin for libheif (`libheif-plugin-aomdec` on Ubuntu 24.04).

## Run it from source

The quickest way builds the image from your checkout and starts it with FlareSolverr:

```bash
make up-build
```

Open <http://localhost:8080>. `make logs-build`, `make down-build` and `make recreate-build` (which deletes the database and sessions) manage it. Without Make: `docker compose -p manga-happiness-build -f docker-compose-build.yml --env-file dev.env up -d`. `dev.env` holds fixed development values, including a development `MANGA_SECRETS_KEY`; never use it on a real server.

To work on the backend and the interface with fast reloads:

```bash
npm ci
npm run build
make up-dev        # FlareSolverr and the libvips container
```

Then run the backend with the variables of `dev.env` (IntelliJ loads them in its run configuration) and the interface in another terminal:

```bash
./gradlew :backend:server:run          # .\gradlew.bat on Windows
npm start --workspace @manga-happiness/frontend
```

Open <http://localhost:4200>; the Angular proxy sends `/api` to the backend on port 8080. `dev.env` runs the runner from your checkout (`MANGA_RUNNER_COMMAND`) and libvips from the container (`MANGA_VIPS_COMMAND`, on Linux you can leave it empty to use the host libvips). Both variables exist only for development. FlareSolverr stays on the private Compose network; to use it from a backend on the host, publish its port `8191` in a Compose override and set `http://localhost:8191` in **Server settings > Runner**.

## libvips

libvips is the only image transformer and is required: before serving requests the backend runs `vips --version` and converts small JPEG, PNG, GIF, WebP and AVIF images to JPEG, WebP and PNG, and it does not start if any of them fails. The image installs pinned `libvips-tools` and `libheif-plugin-aomdec`. On Linux, install them on the host and leave `MANGA_VIPS_COMMAND` empty. On Windows, use the `vips` container of `docker-compose-dev.yml` with `MANGA_VIPS_COMMAND=node scripts/dev-vips.mjs`, as `dev.env` does: the script runs `vips` and `vipsheader` in the container and translates the paths under the downloads folder.

## Checks

Every change keeps all checks green. They never rewrite files; the fix commands do.

| Purpose                    | Command                                                                                                                                                    |
| -------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Install                    | `npm ci`                                                                                                                                                   |
| Lint and format (check)    | `npm run lint` and `npm run format:check`                                                                                                                  |
| Fix code style             | `npm run codestyle:fix` (required after any frontend change)                                                                                               |
| Architecture rules         | `npm run architecture:check`                                                                                                                               |
| Runner contract            | `npm run runner-contract:check` (after changing `schemas.ts`, run `npm run runner-contract:sync` and commit both)                                          |
| TypeScript build and tests | `npm run build` and `npm test`                                                                                                                             |
| Frontend only              | `npm run frontend:check`                                                                                                                                   |
| Kotlin style               | `./gradlew ktlintCheck` (fix with `./gradlew ktlintFormat`)                                                                                                |
| Backend checks and build   | `./gradlew check build`                                                                                                                                    |
| Interface tests            | `npm run test:ui --workspace @manga-happiness/frontend` (after the builds above and a Playwright Chromium: `npx --no-install playwright install chromium`) |

The CI runs the same checks on every push and pull request, on Linux and, for what depends on the operating system, on Windows. The Docker workflow also builds the image and runs `infra/image-checks.sh` on it.

## Pull requests

- Keep each pull request focused, with tests for the behavior it changes.
- Write commit messages and the pull request title as [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/), in English: `fix(frontend): keep the reader position after a reload`.
- Describe what changed and why; link the issue it closes.
- Add an entry under `## [Unreleased]` in [CHANGELOG.md](CHANGELOG.md) for changes users notice.
- Never commit credentials, cookies, browser profiles, databases or downloads.

## Releases

Maintainers release by tagging `vX.Y.Z` on `master` after moving the `Unreleased` notes of the changelog to a `## [X.Y.Z] - date` section. Once every check of the tag passed, the Docker workflow publishes `X.Y.Z`, `X.Y`, `X` and `latest` and creates the GitHub Release from that section. Every push to `master` whose checks passed publishes `edge`; if a check failed for an outside reason, re-running the failed jobs publishes it afterwards.

## License

By contributing, you agree that your contributions are licensed under the [MIT License](LICENSE). Code adapted from Apache-2.0 projects keeps its terms and notices.
