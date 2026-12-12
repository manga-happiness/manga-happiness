#!/bin/sh
set -eu

# Preserve the actual installed platform versions and their distribution terms.
target=/app/distribution/third-party/platform
mkdir -p "$target"
dpkg-query -W '-f=${Package}\t${Version}\t${source:Package}\t${source:Version}\n' > "$target/debian-packages.tsv"
cp -a /usr/share/common-licenses "$target/common-licenses"
find /usr/share/doc -name copyright -exec cp --parents -L '{}' "$target" \;
if [ -f /usr/local/LICENSE ]; then cp /usr/local/LICENSE "$target/Node-LICENSE"; fi
if [ -f /usr/local/lib/node_modules/npm/LICENSE ]; then cp /usr/local/lib/node_modules/npm/LICENSE "$target/npm-LICENSE"; fi
if [ -d /opt/java/openjdk/legal ]; then cp -a /opt/java/openjdk/legal "$target/openjdk-legal"; fi
