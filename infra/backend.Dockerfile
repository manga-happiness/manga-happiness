FROM node:26.13.0-bookworm-slim AS frontend
WORKDIR /app
COPY package.json package-lock.json .npmrc ./
COPY frontend ./frontend
COPY packages ./packages
COPY scripts ./scripts
COPY tsconfig.base.json tsconfig.node.json ./
COPY LICENSE THIRD_PARTY_NOTICES.md ./
COPY LICENSES ./LICENSES
COPY third-party/jvm-sources/ ./third-party/jvm-sources/
ARG MANGA_BUILD_VERSION
# The frontend, the notices and the runner bundled in the image (same layout as a runner release).
# Playwright and impit (with the native package of this architecture, which `npm ci` installed) stay
# outside the runner bundle; the impit packages ship no license text, so the pinned one goes with them.
RUN npm install --global npm@12.2.2 && npm ci && npm run build --workspace @manga-happiness/frontend \
    && npm run build \
       --workspace @manga-happiness/extractor-sdk \
       --workspace @manga-happiness/source-runtime \
       --workspace @manga-happiness/source-packages \
       --workspace @manga-happiness/runtime-protocol \
       --workspace @manga-happiness/extractor-runner \
    && node scripts/package-notices.mjs /app/distribution \
    && node scripts/runner-release.mjs build --out /app/runner-release \
    && mkdir -p /opt/manga/node_modules \
    && tar -xzf /app/runner-release/runner-*.tar.gz -C /opt/manga \
    && cp /app/runner-release/runner-release.json /opt/manga/runner/runner-release.json \
    && cp -a node_modules/playwright node_modules/playwright-core /opt/manga/node_modules/ \
    && cp -a node_modules/impit node_modules/impit-linux-*-gnu /opt/manga/node_modules/ \
    && for package in /opt/manga/node_modules/impit /opt/manga/node_modules/impit-linux-*-gnu; do \
         cp LICENSES/Impit-Apache-2.0.txt "$package/LICENSE.md"; done

# Only the runner identity is reachable through this binary; see the source for the rules.
FROM ubuntu:24.04 AS launcher
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev linux-libc-dev && rm -rf /var/lib/apt/lists/*
COPY infra/launcher/manga-runner-launcher.c /src/manga-runner-launcher.c
RUN gcc -O2 -Wall -Wextra -Werror -static -o /manga-runner-launcher /src/manga-runner-launcher.c

FROM ubuntu:24.04 AS vips-splitter
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev pkg-config libvips-dev=8.15.1-1.1build4 \
    && rm -rf /var/lib/apt/lists/*
COPY infra/vips/ /src/
RUN sh /src/build-splitter.sh /manga-vips-split

FROM eclipse-temurin:25.0.2_10-jdk AS build
WORKDIR /app
COPY gradle ./gradle
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY backend ./backend
COPY LICENSE THIRD_PARTY_NOTICES.md ./
COPY LICENSES ./LICENSES
COPY --from=frontend /app/frontend/dist/browser ./backend/server/src/main/resources/static
RUN chmod +x gradlew && ./gradlew --no-daemon :backend:server:executable

FROM node:26.13.0-bookworm-slim AS node

FROM eclipse-temurin:25.0.2_10-jre
WORKDIR /app
ENV PLAYWRIGHT_BROWSERS_PATH=/opt/manga/ms-playwright
COPY --from=node /usr/local/bin/node /usr/local/bin/node
RUN ln -s /usr/local/bin/node /usr/bin/node \
    && apt-get update && apt-get install -y --no-install-recommends libvips-tools=8.15.1-1.1build4 \
       libheif-plugin-aomdec=1.17.6-1ubuntu4.11 libcap2-bin libatomic1 procps xvfb x11vnc \
       fonts-liberation fonts-noto-color-emoji \
    && rm -rf /var/lib/apt/lists/*
COPY --from=frontend /opt/manga /opt/manga
# Chromium of the bundled Playwright, with its system libraries.
RUN cd /opt/manga && node node_modules/playwright/cli.js install --with-deps chromium && rm -rf /var/lib/apt/lists/* \
    && node -e "const b=require('/opt/manga/node_modules/playwright-core/browsers.json').browsers.find(b=>b.name==='chromium');require('fs').writeFileSync('/opt/manga/runner-engines.json',JSON.stringify({node:process.versions.node,chromium:b.browserVersion,playwright:require('/opt/manga/node_modules/playwright/package.json').version,impit:require('/opt/manga/node_modules/impit/package.json').version})+'\n')"
# The JVM runs as MANGA_PUID:MANGA_PGID (10001, `manga`, by default) with the extra group `manga`;
# the runner is always 10002 and reads packages through 10003. Both are reserved (see the entrypoint).
# The business volume is the app's and the runner only traverses it to read packages; the runtime
# volume is the runner's and the app only reaches the VNC sockets of interventions.
RUN groupadd --gid 10001 manga && useradd --uid 10001 --gid manga --create-home manga \
    && groupadd --gid 10003 manga-packages \
    && groupadd --gid 10002 manga-runner && useradd --uid 10002 --gid manga-runner --groups manga-packages --no-create-home --home-dir /var/lib/manga-runtime manga-runner \
    && mkdir -p /var/lib/manga-business /downloads /var/lib/manga-runtime
COPY --from=launcher /manga-runner-launcher /usr/local/bin/manga-runner-launcher
COPY --from=vips-splitter /manga-vips-split /usr/local/bin/manga-vips-split
RUN chown root:manga /usr/local/bin/manga-runner-launcher && chmod 0750 /usr/local/bin/manga-runner-launcher \
    && setcap cap_setuid,cap_setgid,cap_kill=ep /usr/local/bin/manga-runner-launcher
COPY --from=build /app/backend/server/build/executable/ ./
COPY --from=frontend /app/distribution ./distribution
COPY LICENSE THIRD_PARTY_NOTICES.md ./
COPY LICENSES ./LICENSES
COPY --from=frontend /opt/manga/runner/DEPENDENCY_NOTICES.txt ./distribution/third-party/runner-DEPENDENCY_NOTICES.txt
# The release public key is optional: without it, runner updates stay disabled.
COPY infra/runner-release/README.md infra/runner-release/public-key.pe[m] /opt/manga/runner-release/
ENV MANGA_DATA_DIRECTORY=/var/lib/manga-business MANGA_DOWNLOAD_DIRECTORY=/downloads \
    MANGA_RUNTIME_DIRECTORY=/var/lib/manga-runtime MANGA_BIND=0.0.0.0
COPY infra/capture-platform-notices.sh /app/infra/capture-platform-notices.sh
COPY infra/application-entrypoint.sh /app/infra/application-entrypoint.sh
# Run as the command of the image to check the runner isolation with the chosen owner settings.
COPY infra/launcher/isolation-check.sh /app/infra/isolation-check.sh
RUN sh /app/infra/capture-platform-notices.sh && chmod 0755 /app/infra/application-entrypoint.sh /app/infra/isolation-check.sh
EXPOSE 8080
# Starts as root only to check MANGA_PUID, MANGA_PGID and MANGA_UMASK and prepare the volumes, then
# runs the JVM as that user.
ENTRYPOINT ["/app/infra/application-entrypoint.sh"]
CMD ["java", "--enable-native-access=ALL-UNNAMED", "-jar", "server.jar"]
