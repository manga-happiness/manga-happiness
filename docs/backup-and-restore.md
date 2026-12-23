# Backup and restore

Administrators back up and restore the server in **Server settings > Backup and restore**.

## What a backup holds

A backup is a `.mhbackup` file with the database groups you choose:

| Group                                           | Contents                                                                                                      |
| ----------------------------------------------- | ------------------------------------------------------------------------------------------------------------- |
| Users                                           | Accounts and their roles. Required by every group kept per account.                                           |
| Server settings                                 | Every setting of **Server settings**, including the runner.                                                   |
| Repositories and sources                        | The repositories you added and the installed sources, as references (source, repository, version and hash).   |
| Server library, Default server categories       | The works of the server library, their names and descriptions, chapter lists and categories.                  |
| Covers                                          | Every stored cover, uploaded or obtained from the sources. Requires the server library and is off by default. |
| Personal libraries, Default personal categories | Each account's library and categories.                                                                        |
| Reading, Trackers, Webhooks, Reading API keys   | Progress and history, tracker connections, webhooks and API keys of each account.                             |
| Download records                                | Which downloaded chapter each output in the downloads folder is.                                              |
| Internal secrets                                | Repository headers, tracker clients and tokens, webhook headers and proxy credentials, decrypted.             |

Backups never contain downloaded chapters, chapter thumbnails, installed source packages, runner releases, sessions, cookies or browser profiles. With **Internal secrets** and no password, the secrets are readable by anyone who has the file: protect such backups with a password. A forgotten password cannot be recovered.

Covers are the only files a backup can hold. The backup page shows how much space they take now; every automatic backup kept has its own copy. A backup with covers uses a newer file format, so servers from before this option refuse it, while a backup without covers still opens on them.

## Manual and automatic backups

- **Create a backup** writes a file with the groups you choose and, optionally, a password used only for that file. Manual backups stay on the server until you delete them.
- **Automatic backup** creates a backup at every interval (1 to 720 hours) with its own groups and keeps the last ones (5 by default); each new one replaces the oldest. It can use a saved password, kept encrypted with `MANGA_SECRETS_KEY`.
- Download a file from **Backups on the server** to keep it elsewhere.

### Keep the backup files in a host folder

Backup files live in `data/backups` of the business volume. To keep them in a folder of the host instead, mount that folder exactly there, next to the volume, and set `MANGA_PUID`/`MANGA_PGID` to the host user who should own the files:

```yaml
services:
  manga-happiness:
    environment:
      MANGA_PUID: '1000'
      MANGA_PGID: '1000'
    volumes:
      - business:/var/lib/manga-business
      - ./backups:/var/lib/manga-business/data/backups
```

The server writes each backup in that folder and renames it when it is complete, and it gives the folder to `MANGA_PUID:MANGA_PGID` at every start. The automatic backup's retention and **Delete** remove files from that folder too. A backup with **Internal secrets** and no password holds the secrets in clear text, so keep the host folder readable only by its owner.

## Restore

**Restore a backup** is a step-by-step wizard. Nothing on the server changes before the confirmation, except the sources whose installation you confirm on the way.

1. **File**: upload the backup, enter its password and choose whether to keep the current downloads.
2. **Analysis**: see what the file contains and what will need configuration afterwards. A backup from an older version is migrated first; one from a newer version is refused.
3. **Sources**: install the sources the backup references from its repositories, and choose whether to keep the installed sources it does not list.
4. **Works** and **Downloads**: decide what happens to works and outputs that differ between the backup and the server. Outputs left without a link are deleted.
5. **Confirmation**: apply. The server stops its queue, writes the restored database, keeps a safety copy of the current one with its covers and restarts. With the example Compose file, `restart: unless-stopped` brings it back.

Only the groups in the file are restored. A file with **Covers** replaces the stored covers, and a work it has no cover for gets one from its source later; a file without them keeps the current covers of the works that stay. Without **Internal secrets**, you choose to keep or delete the current secrets of the restored rows. A result without an enabled administrator is refused before anything stops, and you may keep your own account when the file does not have it.

The key that decrypts the secrets is not in the backup: a restore on another server encrypts the secrets again with that server's `MANGA_SECRETS_KEY`.

## Copying the volumes

To move a whole installation, including downloads and sessions, stop it and copy the volumes at the same point in time:

```bash
docker compose stop -t 30
docker compose cp manga-happiness:/var/lib/manga-business ./backup-business
docker compose cp manga-happiness:/var/lib/manga-runtime ./backup-runtime
```

The downloads are already in the host folder of `MANGA_DOWNLOADS_PATH`. Keep `.env` (with `MANGA_SECRETS_KEY`) with the copy, protected: the runtime copy holds source sessions. To restore, create the containers with `docker compose create`, copy the folders back with `docker compose cp ./backup-business/. manga-happiness:/var/lib/manga-business/` (and the same for the runtime), then `docker compose up -d`. The application fixes the owner of its volumes when it starts.

Do not run `docker compose down -v` on an installation you want to keep: it deletes the volumes.
