#!/bin/sh
set -eu

# Runs as root only to check the owner settings and prepare the volumes, then runs the JVM as
# MANGA_PUID:MANGA_PGID (10001 by default) with the application group `manga` (10001) as an extra
# group: it reaches the runner launcher and the VNC sockets of interventions through it.
# 10002 (the runner) and 10003 (the readers of the package store) are reserved and refused.
#
# Business volume (MANGA_DATA_DIRECTORY): the runner may only traverse its root.
#   data/             0700  owner:group   database, backups, covers, restore and staging files
#   source-packages/  2750  owner:10003   installed packages, read by the runner
#   runner/           2750  owner:10003   runner releases, read and run by the runner
# Runtime volume (MANGA_RUNTIME_DIRECTORY): the runner's; the application reaches only VNC sockets.
# Downloads (MANGA_DOWNLOAD_DIRECTORY): only `library/` and `staging/` are prepared, never the
# mounted folder itself nor anything below them.

fail() {
  printf 'manga-happiness: %s\n' "$1" >&2
  exit 1
}

if [ "$(id -u)" != 0 ]; then
  fail "the container must start as root: remove 'user:' from the service and set MANGA_PUID and MANGA_PGID instead"
fi

# A decimal id without leading zeros (an empty result is 0).
decimal() {
  case "$2" in
    '' | *[!0-9]*) fail "$1 must be a numeric id, not '$2'" ;;
  esac
  value=$(printf '%s' "$2" | sed 's/^0*//')
  printf '%s' "${value:-0}"
}

puid=$(decimal MANGA_PUID "${MANGA_PUID:-10001}")
pgid=$(decimal MANGA_PGID "${MANGA_PGID:-$puid}")
file_umask="${MANGA_UMASK:-022}"

[ "$puid" != 0 ] || fail "MANGA_PUID cannot be 0: the application does not run as root"
[ "$pgid" != 0 ] || fail "MANGA_PGID cannot be 0: the application does not run as root"
[ "$puid" != 10002 ] || fail "MANGA_PUID cannot be 10002: it is reserved for the runner"
[ "$pgid" != 10002 ] || fail "MANGA_PGID cannot be 10002: it is reserved for the runner"
[ "$pgid" != 10003 ] || fail "MANGA_PGID cannot be 10003: it is reserved for the runner's package readers"

case "$file_umask" in
  [0-7][0-7][0-7] | [0-7][0-7][0-7][0-7]) ;;
  *) fail "MANGA_UMASK must be an octal value such as 022 or 002, not '$file_umask'" ;;
esac
# The owner keeps every access and the group keeps reading and traversing: the runner reads the
# installed packages through the group.
[ $((0$file_umask & 0750)) = 0 ] || fail "MANGA_UMASK must keep read access for the group, such as 022, 027 or 002, not '$file_umask'"

business="${MANGA_DATA_DIRECTORY:-/var/lib/manga-business}"
runtime="${MANGA_RUNTIME_DIRECTORY:-/var/lib/manga-runtime}"
downloads="${MANGA_DOWNLOAD_DIRECTORY:-/downloads}"

mkdir -p "$business/data" "$business/source-packages" "$business/runner/releases" "$runtime"
chown "$puid:10003" "$business"
chmod 0710 "$business"
chown -R "$puid:$pgid" "$business/data"
chmod 0700 "$business/data"
chown -R "$puid:10003" "$business/source-packages" "$business/runner"
find "$business/source-packages" "$business/runner" -type d -exec chmod 2750 '{}' +
find "$business/source-packages" -type f -exec chmod 0640 '{}' +
# Downloaded runner releases are run by the runner user, so they keep their executable bits.
find "$business/runner" -type f -exec chmod g+r,g-w,o-rwx '{}' +

# VNC sockets of a previous start are stale; the solver recreates the folder with the application group.
rm -rf "$runtime/vnc"
chown -R manga-runner:manga-runner "$runtime"
# Sessions and profiles are the runner's alone.
find "$runtime" -mindepth 1 -maxdepth 1 ! -name vnc -exec chmod -R go-rwx '{}' +
chown manga-runner:manga "$runtime"
chmod 2710 "$runtime"

# The application writes only inside these two folders of the downloads volume. Other users get no
# access to them, so the runner never reaches a download whatever the umask lets the group see.
folder_mode=$(printf '%o' $((0777 & ~0$file_umask & 0770)))
not_writable="the downloads folder is not writable by MANGA_PUID=$puid / MANGA_PGID=$pgid; give that user write access to the folder mounted at $downloads"
for folder in library staging; do
  { mkdir -p "$downloads/$folder" && chown "$puid:$pgid" "$downloads/$folder" && chmod "$folder_mode" "$downloads/$folder"; } 2>/dev/null ||
    fail "$not_writable"
done
setpriv --reuid="$puid" --regid="$pgid" --clear-groups -- sh -c 'test -w "$1/library" && test -w "$1/staging"' sh "$downloads" ||
  fail "$not_writable"

umask "$file_umask"
export HOME="$business/data"
exec setpriv --reuid="$puid" --regid="$pgid" --groups=10001 -- "$@"
