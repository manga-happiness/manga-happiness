# Development-only libvips. The application image installs the same packages; this one exists for a
# backend on the host (Windows), which runs the libvips commands here through
# `MANGA_VIPS_COMMAND=node scripts/dev-vips.mjs` (`docker exec -i`). Keep both pins in step with
# infra/backend.Dockerfile.
FROM ubuntu:24.04 AS vips-splitter
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev pkg-config libvips-dev=8.15.1-1.1build4 \
    && rm -rf /var/lib/apt/lists/*
COPY infra/vips/ /src/
RUN sh /src/build-splitter.sh /manga-vips-split

FROM ubuntu:24.04
RUN apt-get update && apt-get install -y --no-install-recommends libvips-tools=8.15.1-1.1build4 \
       libheif-plugin-aomdec=1.17.6-1ubuntu4.11 \
    && rm -rf /var/lib/apt/lists/*
COPY --from=vips-splitter /manga-vips-split /usr/local/bin/manga-vips-split
WORKDIR /downloads
CMD ["sleep", "infinity"]
