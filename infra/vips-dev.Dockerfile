# Development-only libvips. The application image installs the same packages; this one exists for a
# backend on the host (Windows), which runs `vips` and `vipsheader` here through
# `MANGA_VIPS_COMMAND=node scripts/dev-vips.mjs` (`docker exec -i`). Keep both pins in step with
# infra/backend.Dockerfile.
FROM ubuntu:24.04
RUN apt-get update && apt-get install -y --no-install-recommends libvips-tools=8.15.1-1.1build4 \
       libheif-plugin-aomdec=1.17.6-1ubuntu4.11 \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /downloads
CMD ["sleep", "infinity"]
