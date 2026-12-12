/** Controlled example source for testkit verification; never registered as a real manga source. */
import { createDefaultContext, defineSource, fetchImage, SourceError } from '@manga-happiness/extractor-sdk';
import type { Chapter, Manga, MangasPage, Page } from '@manga-happiness/extractor-sdk';

export const createSource = defineSource(
  {
    id: 'test.controlled',
    name: 'Controlled test source',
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
  },
  (context = createDefaultContext()) => {
    const base = String(context.preferences.baseUrl ?? 'http://127.0.0.1:9999');
    const json = async <T>(path: string, signal?: AbortSignal): Promise<T> => {
      const response = await context.http.request({
        url: `${base}${path}`,
        ...(signal ? { signal } : {}),
      });

      if (!response.ok) {
        await response.body?.cancel();

        throw new SourceError('HTTP_ERROR', 'Controlled source failed', {
          status: response.status,
        });
      }

      return response.json() as Promise<T>;
    };

    return {
      async getSearchManga(input, options) {
        return json<MangasPage>(`/search?page=${input.page}&query=${encodeURIComponent(input.query ?? '')}`, options?.signal);
      },
      async getMangaUpdate(input, options) {
        return {
          manga: input.fetchDetails ? await json<Manga>(`/manga/${input.manga.id}`, options?.signal) : input.manga,
          ...(input.fetchChapters
            ? {
                chapters: await json<Chapter[]>(`/manga/${input.manga.id}/chapters`, options?.signal),
              }
            : {}),
        };
      },
      async getPageList(chapter, options) {
        return json<Page[]>(`/chapter/${chapter.id}/pages`, options?.signal);
      },
      async getImage(page, options) {
        return fetchImage(context, page, options);
      },
    };
  },
);
