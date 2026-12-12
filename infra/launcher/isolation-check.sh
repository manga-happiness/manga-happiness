#!/bin/sh
# Checks the runner isolation inside the application image, as the application user the entrypoint
# chose (run it as the command of the image so MANGA_PUID, MANGA_PGID and MANGA_UMASK apply):
# runner identity, explicit environment, no access to business data, downloads or the backend's
# process environment, a readable but read-only package store and death with the launcher.
set -eu

business="${MANGA_DATA_DIRECTORY:-/var/lib/manga-business}"
downloads="${MANGA_DOWNLOAD_DIRECTORY:-/downloads}"
launcher=/usr/local/bin/manga-runner-launcher
mkdir -p "$business/source-packages/check/files"
printf 'business-data' > "$business/data/isolation-check.sqlite"
printf 'download' > "$downloads/library/isolation-check.cbz"
printf 'package' > "$business/source-packages/check/files/index.mjs"
# The modes the package store gives every revision, whatever the umask.
chmod 0750 "$business/source-packages/check" "$business/source-packages/check/files"
chmod 0640 "$business/source-packages/check/files/index.mjs"
MANGA_SECRETS_KEY=backend-secret sleep 300 &
backend=$!

MANGA_SECRETS_KEY=leaked MANGA_RUNTIME_DIRECTORY=/var/lib/manga-runtime "$launcher" /usr/bin/node -e "
const fs = require('fs');
const refused = (action) => { try { action(); return false; } catch (error) { return error.code === 'EACCES'; } };
const result = {
  uid: process.getuid(),
  secretInEnvironment: 'MANGA_SECRETS_KEY' in process.env,
  businessDenied: refused(() => fs.readFileSync('$business/data/isolation-check.sqlite')),
  businessListDenied: refused(() => fs.readdirSync('$business/data')),
  downloadDenied: refused(() => fs.readFileSync('$downloads/library/isolation-check.cbz')),
  backendEnvironmentDenied: refused(() => fs.readFileSync('/proc/$backend/environ')),
  packageReadable: fs.readFileSync('$business/source-packages/check/files/index.mjs', 'utf8') === 'package',
  packageWriteDenied: refused(() => fs.writeFileSync('$business/source-packages/check/files/x', 'x')),
};
console.log(JSON.stringify(result));
const passed = result.uid === 10002 && !result.secretInEnvironment && result.businessDenied && result.businessListDenied &&
  result.downloadDenied && result.backendEnvironmentDenied && result.packageReadable && result.packageWriteDenied;
process.exit(passed ? 0 : 1);
"

# Killing the launcher (what the backend does) must kill the runner.
"$launcher" /usr/bin/sleep 300 &
outer=$!
sleep 1
inner=$(ps -o pid= --ppid "$outer" | tr -d ' ')
if [ -z "$inner" ]; then echo '{"pdeathsig":false}'; exit 1; fi
kill -9 "$outer"
sleep 1
# `kill -0` cannot tell: this user may not signal the runner's. A dead runner is gone or a zombie.
state=$(sed -n 's/^State:[[:space:]]*\([A-Z]\).*/\1/p' "/proc/$inner/status" 2>/dev/null || true)
if [ -n "$state" ] && [ "$state" != Z ]; then echo '{"pdeathsig":false}'; exit 1; fi
echo '{"pdeathsig":true}'
kill "$backend"
rm -rf "$business/data/isolation-check.sqlite" "$business/source-packages/check" "$downloads/library/isolation-check.cbz"
