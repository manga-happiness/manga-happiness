// Source package module of the Kotlin integration tests ("test.kotlin"). The backend tests copy it,
// with a `fixture.json` next to it, into a package store and run it with the real runner over stdio:
// `fixture.json` holds the manifest, the control file tests write to steer the source and the
// optional statistics file, so the source never reads the runner's environment.
import { SourceError, defineSource, sourceLog, urlTemplateIdentity } from '@manga-happiness/extractor-sdk';
import { readFile, writeFile } from 'node:fs/promises';
import { setTimeout as delay } from 'node:timers/promises';
import fixture from './fixture.json' with { type: 'json' };

export const manifest = fixture.manifest;

const manga = {
  sourceId: manifest.id,
  id: '9007199254740993',
  title: 'Wire round trip',
  coverUrl: 'https://fixture.invalid/private-cover',
  url: 'https://fixture.invalid/manga',
  metadata: { upstreamId: '9007199254740993' },
};
const chapter = {
  sourceId: manifest.id,
  id: 'chapter-1',
  mangaId: manga.id,
  name: '1',
  number: '1',
  url: 'https://fixture.invalid/1',
  metadata: {
    mangaId: manga.id,
    chapterId: 'chapter-1',
    opaque: { identifier: '9007199254740993' },
  },
};
/** UI tests may ask for several numbered chapters (`chapterCount`), listed newest first like a source. */
const chapters = (count) =>
  count > 1
    ? Array.from({ length: count }, (_, index) => count - index).map((number) => ({
        ...chapter,
        id: `chapter-${number}`,
        name: String(number),
        number: String(number),
        uploadedAt: '2026-11-23T12:00:00Z',
        url: `https://fixture.invalid/${number}`,
        metadata: { ...chapter.metadata, chapterId: `chapter-${number}` },
      }))
    : [chapter];
/**
 * Comments links (`commentsUrls`) per chapter; `invalidCommentsUrl` lists chapter IDs that get an
 * address with embedded credentials, which the runner drops.
 */
const withComments = (list, control) =>
  control.commentsUrls
    ? list.map((item) => ({
        ...item,
        commentsUrl: (control.invalidCommentsUrl ?? []).includes(item.id)
          ? `https://user:secret@fixture.invalid/comments/${item.id}`
          : `https://fixture.invalid/comments/${item.id}`,
      }))
    : list;
/** Thumbnails (`thumbnails`) per chapter, at an address that changes with `thumbnailVariant`. */
const withThumbnails = (list, control) =>
  control.thumbnails
    ? list.map((item) => ({ ...item, thumbnailUrl: `https://fixture.invalid/thumbnails/${item.id}${control.thumbnailVariant ?? ''}.png` }))
    : list;
const calls = {
  thumbnails: 0,
  search: 0,
  details: 0,
  mangaDetails: 0,
  chapters: 0,
  images: 0,
  imagesCancelled: 0,
  identitiesHeld: 0,
  identitiesCancelled: 0,
  pageLists: 0,
  pageListsCancelled: 0,
};
let statsWrite = Promise.resolve();

async function readControl() {
  return fixture.control ? JSON.parse(await readFile(fixture.control, 'utf8').catch(() => '{}')) : {};
}

async function count(operation) {
  calls[operation]++;

  if (fixture.stats) {
    statsWrite = statsWrite.then(() => writeFile(fixture.stats, JSON.stringify(calls)));
    await statsWrite;
  }
}

async function tallImage() {
  return readFile(fixture.image);
}

const identity = urlTemplateIdentity({ manga: '/manga/{mangaId}', chapter: '/chapter/{chapterId}' });

export const createSource = defineSource(manifest, (context) => ({
  upstreamIdentity: {
    ...identity,
    // Recognized works carry the reference the backend needs to confirm them through details.
    async toLocal(input, options) {
      const { holdIdentityUrls = [] } = await readControl();

      if (input.works.some((work) => holdIdentityUrls.includes(work.url))) {
        await count('identitiesHeld');

        try {
          await delay(120_000, undefined, { signal: options?.signal });
        } catch (error) {
          if (options?.signal?.aborted) await count('identitiesCancelled');

          throw error;
        }
      }

      const result = await identity.toLocal(input, options);

      return {
        works: result.works.map((work) =>
          work.manga
            ? { ...work, manga: { id: work.manga.id, url: `${manga.url}/${work.manga.id}`, metadata: { upstreamId: work.manga.id } } }
            : work,
        ),
      };
    },
  },
  async getCover() {
    // Tests block covers (`coverFails`) or vary their content (`coverVariant`, trailing bytes after the PNG).
    const control = await readControl();

    if (control.coverFails) {
      throw new Error('Fixture cover blocked');
    }

    const image = await tallImage();
    const bytes = control.coverVariant ? Buffer.concat([image, Buffer.from(String(control.coverVariant))]) : image;
    const response = new Response(bytes);

    return {
      body: response.body,
      contentType: 'image/png',
      contentLength: bytes.length,
      url: manga.coverUrl,
      cancel: (reason) => response.body.cancel(reason),
    };
  },
  async getChapterThumbnail(chapter) {
    // Tests block thumbnails (`thumbnailFails`); a served thumbnail is the cover image with the chapter ID after it.
    const control = await readControl();

    await count('thumbnails');

    if (control.thumbnailFails) {
      throw new Error('Fixture thumbnail blocked');
    }

    const bytes = Buffer.concat([await tallImage(), Buffer.from(chapter.id)]);
    const response = new Response(bytes);

    return {
      body: response.body,
      contentType: 'image/png',
      contentLength: bytes.length,
      url: chapter.thumbnailUrl,
      cancel: (reason) => response.body.cancel(reason),
    };
  },
  async getSearchManga() {
    await count('search');

    // Log screen tests (`logWarning`): a warning with tags, one of them claiming another source.
    if ((await readControl()).logWarning) {
      sourceLog(context).warn('page without image', { cdn: 'b', source: 'forged' });
    }

    return {
      items: [{ ...manga, title: context.preferences.alternativeTitlePref ? 'Alternate' : manga.title }],
      page: 1,
      hasNextPage: false,
    };
  },
  async getMangaUpdate(input) {
    if (input.fetchDetails) {
      calls.mangaDetails++;
    }

    if (input.fetchChapters) {
      calls.chapters++;
    }

    await count('details');
    const control = await readControl();

    // Mihon tests name works the source cannot find (`missingMangaIds`).
    if ((control.missingMangaIds ?? []).includes(input.manga.id)) {
      throw new SourceError('HTTP_ERROR', 'Fixture work not found', { status: 404 });
    }

    // Chapter check tests make the chapter list answer with a source challenge (`chaptersChallenge`).
    if (input.fetchChapters && control.chaptersChallenge) {
      throw new SourceError('CHALLENGE', 'Fixture challenge');
    }

    const listed =
      input.fetchChapters && !control.emptyChapters ? withThumbnails(withComments(chapters(control.chapterCount), control), control) : [];
    const mangaId = control.chapterMangaId ?? input.manga.id;

    if (control.duplicateChapter && listed.length > 0) {
      listed.push({ ...listed.at(-1), name: 'Duplicate entry' });
    }

    return {
      manga: input.fetchDetails
        ? {
            ...input.manga,
            title: control.title ?? (context.preferences.alternativeTitlePref ? 'Alternate' : manga.title),
            ...(control.publicationStatus ? { status: control.publicationStatus } : {}),
            ...(control.alternateTitles ? { alternateTitles: control.alternateTitles } : {}),
            ...(control.description ? { description: control.description } : {}),
          }
        : input.manga,
      ...(input.fetchChapters
        ? {
            // Chapters belong to the requested work (other works than the fixture's own reuse its list).
            chapters: listed.map((item) =>
              item.mangaId === mangaId ? item : { ...item, mangaId, metadata: { ...item.metadata, mangaId } },
            ),
          }
        : {}),
    };
  },
  async getPageList(requested, options) {
    // UI tests may ask for more pages (`pageCount`) to exercise the reader layouts.
    const control = await readControl();
    const chapterId = requested?.id ?? chapter.id;

    await count('pageLists');

    try {
      while ((await readControl()).holdPageLists) {
        await delay(25, undefined, { signal: options?.signal });
      }
    } catch (error) {
      if (options?.signal?.aborted) await count('pageListsCancelled');

      throw error;
    }

    return Array.from({ length: control.pageCount ?? 2 }, (_, index) => index).map((index) => ({
      sourceId: manifest.id,
      id: `${chapterId}:${index}`,
      chapterId,
      index,
      url: chapter.url,
      metadata: { opaque: 'uninterpreted' },
    }));
  },
  async getFilters() {
    return [
      {
        id: 'sortBy',
        label: 'Order',
        type: 'select',
        defaultValue: 'popular',
        choices: [
          { value: '', label: '' },
          { value: 'popular', label: 'Popular' },
        ],
      },
    ];
  },
  async getPreferences() {
    return [
      {
        id: 'alternativeTitlePref',
        label: 'Alternative title',
        type: 'boolean',
        defaultValue: false,
      },
    ];
  },
  async getImage(_page, options) {
    // UI tests may ask for decodable images (`readerImages`); other consumers check the raw bytes.
    const control = await readControl();

    await count('images');

    if (control.readerImages) {
      while ((await readControl()).holdReaderImages) {
        await delay(25, undefined, { signal: options?.signal });
      }

      const image = await tallImage();

      return {
        body: new Response(image).body,
        contentType: 'image/png',
        contentLength: image.length,
        url: 'https://fixture.invalid/image',
        async cancel() {},
      };
    }

    // Tests may hold images (`holdImages`) until the control file releases them, to stop the runner
    // mid-transfer; a held image whose operation is cancelled counts as `imagesCancelled`.
    while ((await readControl()).holdImages) {
      if (options?.signal?.aborted) {
        await count('imagesCancelled');

        throw options.signal.reason;
      }

      await new Promise((resolve) => setTimeout(resolve, 25));
    }

    return {
      body: new Response(new Uint8Array(64).fill(37)).body,
      contentType: 'image/png',
      contentLength: 64,
      url: 'https://fixture.invalid/image',
      async cancel() {},
    };
  },
}));
export const sources = { [manifest.id]: { manifest, createSource } };
