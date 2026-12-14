# Development-only runner image. The application image embeds the runner; this one exists for a
# backend running on the host, which starts the runner (and its solver) through
# `MANGA_RUNNER_COMMAND` with `docker run -i`. Isolation is the container itself: no launcher.
FROM node:26.13.0-bookworm-slim AS build
WORKDIR /app
COPY package.json package-lock.json .npmrc ./
COPY packages ./packages
COPY frontend ./frontend
COPY tsconfig.base.json tsconfig.node.json ./
COPY scripts ./scripts
COPY LICENSE THIRD_PARTY_NOTICES.md ./
COPY LICENSES ./LICENSES
RUN npm install --global npm@12.2.2 && npm ci \
    && npm run build \
       --workspace @manga-happiness/extractor-sdk \
       --workspace @manga-happiness/source-runtime \
       --workspace @manga-happiness/source-packages \
       --workspace @manga-happiness/runtime-protocol \
       --workspace @manga-happiness/extractor-runner \
    && node scripts/runner-release.mjs build --out /app/runner-release \
    && mkdir -p /opt/manga/node_modules \
    && tar -xzf /app/runner-release/runner-*.tar.gz -C /opt/manga \
    && cp -a node_modules/playwright node_modules/playwright-core /opt/manga/node_modules/ \
    && cp -a node_modules/impit node_modules/impit-linux-*-gnu /opt/manga/node_modules/ \
    && for package in /opt/manga/node_modules/impit /opt/manga/node_modules/impit-linux-*-gnu; do \
         cp LICENSES/Impit-Apache-2.0.txt "$package/LICENSE.md"; done

FROM node:26.13.0-bookworm-slim
ENV PLAYWRIGHT_BROWSERS_PATH=/opt/manga/ms-playwright \
    MANGA_RUNTIME_DIRECTORY=/var/lib/manga-runtime MANGA_PACKAGES_ROOT=/packages MANGA_REPORT_SDK_VERSION=1
COPY --from=build /opt/manga /opt/manga
RUN cd /opt/manga && node node_modules/playwright/cli.js install --with-deps chromium \
    && apt-get update && apt-get install -y --no-install-recommends xvfb x11vnc fonts-liberation fonts-noto-color-emoji \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /var/lib/manga-runtime /packages && chown node:node /var/lib/manga-runtime
COPY LICENSE THIRD_PARTY_NOTICES.md /opt/manga/
USER node
# `docker run -i <image>` is the runner; `docker run -i <image> solver` is a solver process.
ENTRYPOINT ["node", "/opt/manga/runner/dist/composition/main.js"]
