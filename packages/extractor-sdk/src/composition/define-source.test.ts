import { describe, expect, it } from 'vitest';
import { createDefaultContext, defineSource, SourceError, UnsupportedCapabilityError } from '../index.js';
import type { HttpRequest, Manga, SourceManifest } from '../index.js';

const manifest: SourceManifest = {
  id: 'test.public',
  name: 'Public source',
  language: 'pt-BR',
  version: '1.0.0',
  manifestVersion: 1,
  entrypoint: 'index.mjs',
  capabilities: {
    popular: false,
    latestUpdates: false,
    filters: false,
    dynamicFilters: false,
    preferences: false,
    browserVerification: false,
    imageUrlResolution: false,
  },
};

describe('direct public factories', () => {
  it('rejects an upstream identity declaration without both conversion methods', () => {
    const withIdentity: SourceManifest = { ...manifest, capabilities: { ...manifest.capabilities, upstreamIdentity: 'offline' } };
    const withoutMethods = defineSource(withIdentity, () => factory());

    expect(() => withoutMethods()).toThrowError(expect.objectContaining({ code: 'INVALID_SOURCE_MANIFEST' }));
    expect(factory().upstreamIdentity).toBeUndefined();
  });

  const factory = defineSource(manifest, (context) => ({
    async getSearchManga({ page, query }) {
      return {
        page,
        hasNextPage: false,
        items: [
          {
            sourceId: manifest.id,
            id: query ?? 'default',
            title: String(context.preferences.title ?? 'Default'),
            url: '/manga',
            metadata: {},
          },
        ],
      };
    },
    async getMangaUpdate(input) {
      return {
        manga: input.manga,
        ...(input.fetchChapters ? { chapters: input.chapters ?? [] } : {}),
      };
    },
    async getPageList() {
      return [
        {
          sourceId: manifest.id,
          id: 'page-1',
          chapterId: 'chapter',
          index: 0,
          url: '/page',
          metadata: {},
        },
      ];
    },
    async getImage() {
      const response = new Response(new Uint8Array([1, 2, 3]));

      return {
        body: response.body!,
        contentType: 'image/png',
        url: '/image',
        cancel: (reason) => response.body!.cancel(reason),
      };
    },
  }));

  it('instantiates directly with independent default or injected contexts', async () => {
    const standalone = factory();

    expect((await standalone.getSearchManga({ page: 1 })).items[0]?.title).toBe('Default');
    const injected = factory(createDefaultContext({ preferences: { title: 'Injected' } }));

    expect((await injected.getSearchManga({ page: 2, query: '9007199254740993' })).items[0]).toMatchObject({
      id: '9007199254740993',
      title: 'Injected',
    });
    expect((await standalone.getSearchManga({ page: 1 })).items[0]?.title).toBe('Default');
  });

  it('fetches covers through the source transport with Referer and never starts human recovery for a thumbnail', async () => {
    const png = new Uint8Array(64).fill(137);
    let headers: Record<string, string> | undefined;
    let requested: HttpRequest | undefined;
    let recoveries = 0;
    let blocked = false;
    const context = createDefaultContext({
      http: {
        async request(request) {
          if (blocked) {
            throw new SourceError('CHALLENGE', 'Controlled cover challenge');
          }

          headers = request.headers;
          requested = request;

          return new Response(png, { headers: { 'content-type': 'image/png' } });
        },
      },
      recovery: {
        async recover() {
          recoveries++;

          throw new Error('unexpected recovery');
        },
      },
    });
    const source = factory(context);
    const manga = {
      sourceId: manifest.id,
      id: 'cover',
      title: 'Cover',
      url: 'https://source.test/manga',
      metadata: {},
      coverUrl: 'https://source.test/cover',
    };
    const image = await source.getCover(manga);

    expect(Buffer.from(await new Response(image.body).arrayBuffer())).toEqual(Buffer.from(png));
    expect(headers?.Referer).toBe(manga.url);
    // The transport turns the declared image load into the browser's fetch metadata.
    expect(requested).toMatchObject({ destination: 'image', initiator: manga.url });
    blocked = true;
    await expect(source.getCover(manga)).rejects.toMatchObject({ code: 'CHALLENGE' });
    await expect(source.getCover({ ...manga, sourceId: 'other.source' })).rejects.toMatchObject({
      code: 'INVALID_ARGUMENT',
    });
    await expect(source.getCover({ ...manga, coverUrl: undefined } as unknown as Manga)).rejects.toMatchObject({
      code: 'COVER_NOT_FOUND',
    });
    expect(recoveries).toBe(0);
  });

  it('exposes every asynchronous method and rejects unsupported optional capabilities', async () => {
    const source = factory();

    for (const operation of [
      () => source.getPopularManga(1),
      () => source.getLatestUpdates(1),
      () => source.getFilters(),
      () => source.getPreferences(),
    ]) {
      const result = operation();

      expect(result).toBeInstanceOf(Promise);
      await expect(result).rejects.toBeInstanceOf(UnsupportedCapabilityError);
    }

    const manga = (await source.getSearchManga({ page: 1 })).items[0]!;

    expect(await source.getMangaUpdate({ manga, fetchDetails: false, fetchChapters: true })).toEqual({ manga, chapters: [] });
    const chapter = {
      sourceId: manifest.id,
      id: 'chapter',
      mangaId: manga.id,
      name: 'Chapter',
      url: '/chapter',
      metadata: {},
    };
    const page = (await source.getPageList(chapter))[0]!;

    await expect(source.getImageUrl(page)).rejects.toMatchObject({
      code: 'UNSUPPORTED_CAPABILITY',
    });
    const image = await source.getImage(page);

    expect(await new Response(image.body).arrayBuffer()).toEqual(new Uint8Array([1, 2, 3]).buffer);
  });
});
