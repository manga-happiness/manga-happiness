#!/bin/sh
# Checks a built application image: the owner settings the entrypoint accepts and refuses, the
# owner of the files it prepares and the runner isolation with the default and a custom owner.
# Usage: sh infra/image-checks.sh <image>
# In Git Bash on Windows, keep the bind mounts as written and the work folder on the Windows side:
# MSYS_NO_PATHCONV=1 TMPDIR="$(cygpath -m "$TEMP")" sh infra/image-checks.sh <image>
set -eu

image="$1"
work=$(mktemp -d)
trap 'docker run --rm -v "$work:/work" --entrypoint sh "$image" -c "rm -rf /work/*" >/dev/null 2>&1 || true; rm -rf "$work"' EXIT

run() {
  docker run --rm --tmpfs /tmp:exec "$@"
}

# Refused settings: the container stops before the JVM with a message naming the setting.
refused() {
  expected="$1"
  shift
  if output=$(run "$@" "$image" id 2>&1); then
    echo "accepted, expected a refusal mentioning $expected: $*" >&2
    exit 1
  fi
  case "$output" in
    *"$expected"*) echo "refused as expected: $expected" ;;
    *) echo "refused without mentioning $expected: $output" >&2; exit 1 ;;
  esac
}

refused 'MANGA_PUID cannot be 10002' -e MANGA_PUID=10002
refused 'MANGA_PGID cannot be 10003' -e MANGA_PGID=10003
refused 'MANGA_PGID cannot be 10002' -e MANGA_PGID=10002
refused 'does not run as root' -e MANGA_PUID=0
refused 'MANGA_PGID must be a numeric id' -e MANGA_PGID=users
refused 'MANGA_UMASK must be an octal value' -e MANGA_UMASK=abc
refused 'MANGA_UMASK must keep read access for the group' -e MANGA_UMASK=077
refused "remove 'user:'" --user 1000

# Accepted settings: the command runs with that identity and the prepared folders belong to it.
identity() {
  expected="$1"
  shift
  actual=$(run "$@" "$image" sh -c 'printf "%s:%s" "$(id -u)" "$(id -g)"')
  [ "$actual" = "$expected" ] || { echo "ran as $actual, expected $expected ($*)" >&2; exit 1; }
  echo "runs as $expected: $*"
}

identity 10001:10001
identity 1000:1000 -e MANGA_PUID=1000
identity 1000:1001 -e MANGA_PUID=1000 -e MANGA_PGID=1001

mkdir -p "$work/downloads"
run -v "$work/downloads:/downloads" -e MANGA_PUID=1000 -e MANGA_PGID=1000 -e MANGA_UMASK=002 "$image" \
  sh -c 'touch /downloads/library/chapter && stat -c "%u:%g %a" /downloads/library /downloads/library/chapter' > "$work/owner"
[ "$(sed -n 1p "$work/owner")" = "1000:1000 770" ] || { echo "library folder: $(sed -n 1p "$work/owner")" >&2; exit 1; }
[ "$(sed -n 2p "$work/owner")" = "1000:1000 664" ] || { echo "downloaded file: $(sed -n 2p "$work/owner")" >&2; exit 1; }
echo "downloads belong to 1000:1000 with group write under MANGA_UMASK=002"

# A downloads folder the chosen user cannot write is refused.
mkdir -p "$work/readonly"
refused 'not writable' -v "$work/readonly:/downloads:ro" -e MANGA_PUID=1000

# The bundled runner of this architecture starts and opens the handshake with its hello.
run "$image" sh -c 'MANGA_RUNTIME_DIRECTORY=/tmp/runner timeout 60 node /opt/manga/runner/dist/composition/main.js </dev/null 2>/dev/null | head -c 65536' > "$work/hello" || true
grep -a -q '"t":"hello"' "$work/hello" || { echo "the bundled runner did not send its hello" >&2; exit 1; }
echo "the bundled runner starts and sends its hello"

# The runner user loads impit, the network client of sources, in the version the image declares.
run "$image" sh -c 'MANGA_RUNTIME_DIRECTORY=/var/lib/manga-runtime /usr/local/bin/manga-runner-launcher /usr/bin/node -e "
const { Impit } = require(\"/opt/manga/node_modules/impit\");
new Impit({ browser: \"chrome157\", followRedirects: false, timeout: null });
const engines = require(\"/opt/manga/runner-engines.json\");
const version = require(\"/opt/manga/node_modules/impit/package.json\").version;
console.log(JSON.stringify({ uid: process.getuid(), loaded: version === engines.impit, version }));
"' > "$work/impit"
grep -q '"uid":10002,"loaded":true' "$work/impit" || { echo "the runner user did not load impit: $(cat "$work/impit")" >&2; exit 1; }
echo "the runner user loads impit $(sed 's/.*"version":"\([^"]*\)".*/\1/' "$work/impit")"

# The runner isolation, with the default owner and with a custom owner and umask.
run "$image" sh /app/infra/isolation-check.sh
run -e MANGA_PUID=1000 -e MANGA_PGID=1000 -e MANGA_UMASK=002 "$image" sh /app/infra/isolation-check.sh
echo "image checks passed"
