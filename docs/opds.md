# OPDS catalog

Manga Happiness serves an OPDS 1.2 catalog with page streaming (OPDS-PSE) at `{server}/api/opds/v1.2`, for reader apps that support OPDS. It lists the downloaded chapters of a person's library; like the [reading API](reading-api.md), it never reads online.

## Turn it on

An administrator enables **Allow OPDS** in **Server settings > Integrations**. While it is off, every OPDS address answers 404.

## Connect a reader

1. In **Preferences > API keys and OPDS**, create a key and give it the **OPDS** scope. Keys never get it implicitly.
2. In the reader app, add an OPDS catalog with:
   - Address: `https://manga.example/api/opds/v1.2` (with the path prefix if there is one).
   - User: `opds`.
   - Password: the key itself (`mhk_…`).

Any other user name is refused. The catalog shows the works of the key owner's library, with titles and labels in that person's interface language (or the app's `Accept-Language` when the language is automatic).

## Options of each key

**OPDS readers**, on the same page, sets per key:

- **Record the progress of page-by-page reading (PSE)**: pages read through page streaming update the reading progress, and the last page completes the chapter.
- **Mark as read when the CBZ is downloaded**: the chapter is marked read once the whole file was sent.
- **Show the reading state in chapter titles**.
- **CBZ type**: `application/vnd.comicbook+zip` (current), `application/x-cbz` (legacy) or `application/x-cbr` (compatible), for apps that only accept one of them.
- **Reading triggers**: run the server's **Download while reading** and **Removal after reading**, and send progress to chosen tracker connections, when this key reads.

Administrators may set, in **Server settings > Image delivery conversion**, that images and archives served over OPDS are converted to another format.
