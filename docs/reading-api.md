# Reading API

The reading API (`/api/reading/v1`) lets external readers browse and read the downloaded chapters of a person's library. It is read-only: it never reads online, contacts a source, starts a download or records reading progress.

Every server publishes its contract and a Swagger UI page, without a key:

- `{server}/api/reading/v1/openapi.json`: the OpenAPI 3.1 contract.
- `{server}/api/reading/v1/docs`: Swagger UI. Type a key in **Authorize** to try the requests.

## Get a key

In **Preferences > API keys and OPDS**, name a key after the device and create it. The key (`mhk_…`) is shown once: copy it into the reader before closing the dialog. The same page lists and revokes your keys; a revoked key stops working on its next request, and disabling an account deletes its keys. A key reads only the works in its owner's personal library (**My library**) and cannot sign in to the web application.

## Base URL and links

The base URL is the server address followed by `/api/reading/v1/`, with the path prefix if there is one: `https://manga.example/api/reading/v1/` or `https://example.org/manga/api/reading/v1/`. Links in the responses (`url`, `coverUrl`, `chaptersUrl`, `pagesUrl` and page `url`) are relative to it. IDs are opaque strings; a chapter keeps its ID when its source changes the ID it gives the chapter.

Every request sends the key in the `X-API-Key` header. Responses are never cached (`Cache-Control: no-store`).

```bash
BASE=https://manga.example/api/reading/v1
KEY=mhk_...

curl -H "X-API-Key: $KEY" "$BASE/manga?page=1&size=20"
curl -H "X-API-Key: $KEY" "$BASE/manga?q=frieren"
curl -H "X-API-Key: $KEY" "$BASE/manga/<mangaId>"
curl -H "X-API-Key: $KEY" "$BASE/manga/<mangaId>/chapters"
curl -H "X-API-Key: $KEY" "$BASE/chapters/<chapterId>/pages"
curl -H "X-API-Key: $KEY" -o page "$BASE/chapters/<chapterId>/pages/<pageId>"
```

## What is listed

- Every work of the key owner's library, ordered by title, including works without downloads (with an empty chapter list).
- A search (`q`) matches the title the library shows or any alternative title of the work. The details of a work list the alternative titles in `alternativeTitles`; servers from before the field leave it out.
- Only chapters with a downloaded folder or CBZ that still matches its manifest.
- Administrators may set, in **Server settings > Image delivery conversion**, that images served to the API are converted to another format.

## Errors

Errors are JSON with a stable `code`:

| Status | Code                                                                        | Meaning                                                                    |
| ------ | --------------------------------------------------------------------------- | -------------------------------------------------------------------------- |
| 400    | `INVALID_REQUEST`                                                           | `page`, `size` or `q` out of range.                                        |
| 401    | `UNAUTHENTICATED`                                                           | Missing, unknown or revoked key, or a disabled account.                    |
| 404    | `MANGA_NOT_FOUND`, `COVER_NOT_FOUND`, `CHAPTER_NOT_FOUND`, `PAGE_NOT_FOUND` | Not in the library, no stored cover, no verified download or no such page. |
| 410    | `STALE_PAGE`                                                                | The download was replaced or removed: request the page list again.         |

The API only grows by additions; an incompatible change would get a new base path.
