import '@angular/compiler';
import { DOCUMENT } from '@angular/common';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector, signal } from '@angular/core';
import { convertToParamMap, Router } from '@angular/router';
import { describe, expect, it, vi } from 'vitest';
import { CatalogApi } from '../../../core/api/catalog-api.js';
import type { Manga, SearchResult } from '../../../core/api/catalog.models.js';
import { LibraryApi } from '../../../core/api/library-api.js';
import { NsfwPreference } from '../../../core/library/nsfw-preference.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { ALL_SOURCES, SEARCH_CONTEXT_STATE, SearchContext, readSearchUrl, searchQueryParams } from '../search-context.js';
import { CatalogSearch } from './catalog-search.js';

const manga = (id: string, sourceId = 'pt.source') => ({ sourceId, id, title: id }) as Manga;

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((ok, fail) => {
    resolve = ok;
    reject = fail;
  });

  return { promise, resolve, reject };
}

const SOURCES = [
  { id: 'pt.zeta', name: 'Zeta' },
  { id: 'pt.alpha', name: 'Alpha' },
  { id: 'pt.middle', name: 'Middle' },
];

function setup(sources = [{ id: 'pt.source', name: 'Source' }]) {
  const searches: {
    source: string;
    query: string;
    page: number;
    signal: AbortSignal;
    requestId: string | undefined;
    reply: ReturnType<typeof deferred<SearchResult>>;
  }[] = [];
  const api = {
    filters: vi.fn(async () => []),
    cancelSearch: vi.fn(async () => undefined),
    search: vi.fn((source: string, query: string, page: number, _f: unknown, _r: boolean, signal: AbortSignal, requestId?: string) => {
      const reply = deferred<SearchResult>();

      searches.push({ source, query, page, signal, requestId, reply });

      return reply.promise;
    }),
  };
  const router = { navigateByUrl: vi.fn(async () => true), navigate: vi.fn(async () => true) };
  const library = { findBinding: vi.fn(async () => manga('saved')) };
  const injector = Injector.create({
    providers: [
      CatalogSearch,
      SearchContext,
      { provide: CatalogApi, useValue: api },
      { provide: LibraryApi, useValue: library },
      { provide: Router, useValue: router },
      { provide: DOCUMENT, useValue: { defaultView: { scrollY: 120 } } },
      { provide: SourceAvailability, useValue: { sources: signal(sources) } },
      { provide: NsfwPreference, useValue: { hide: signal(true), load: async () => true } },
    ],
  });

  return {
    api,
    router,
    searches,
    injector,
    search: injector.get(CatalogSearch),
    context: injector.get(SearchContext),
  };
}

const result = (page: number, ids: string[], hasNextPage = false, source = 'pt.source') => ({
  items: ids.map((id) => manga(id, source)),
  page,
  hasNextPage,
});
const settle = () => new Promise((resolve) => setTimeout(resolve));

describe('search visits and concurrency', () => {
  it('publishes only the latest request for the same source, including errors and loading', async () => {
    const { search, searches, injector } = setup();

    try {
      search.startVisit({ source: 'pt.source' });
      search.setQuery('title');
      const first = search.search(1);
      const second = search.search(2);

      expect(searches[0]!.signal.aborted).toBe(true);
      searches[1]!.reply.resolve(result(2, ['current']));
      await second;
      expect(search.busy()).toBe(false);
      searches[0]!.reply.reject(new Error('late failure'));
      await first;
      expect(search.results().map((item) => item.id)).toEqual(['current']);
      expect(search.page()).toBe(2);
      expect(search.error()).toBe('');
      const third = search.search(3);
      const fourth = search.search(3);

      searches[3]!.reply.resolve(result(3, ['newest']));
      searches[2]!.reply.resolve(result(3, ['older']));
      await Promise.all([third, fourth]);
      expect(search.results().map((item) => item.id)).toEqual(['newest']);
    } finally {
      injector.destroy();
    }
  });

  it('starts a clean visit and ignores a query that completes after leaving', async () => {
    const { search, searches, api, injector } = setup();

    try {
      search.startVisit({ source: 'pt.source' });
      search.setQuery('one piece');
      const pending = search.search(1);

      expect(search.busy()).toBe(true);
      search.startVisit({ source: 'pt.source' });
      expect([search.query(), search.results(), search.busy(), search.searched()]).toEqual(['', [], false, false]);
      expect(api.cancelSearch).toHaveBeenCalledWith(searches[0]!.requestId);
      searches[0]!.reply.resolve(result(1, ['stale']));
      await pending;
      expect(search.results()).toEqual([]);
      expect(search.searchPending()).toBe(false);
      expect(search.searched()).toBe(false);
    } finally {
      injector.destroy();
    }
  });

  it('never cancels a search that already answered, so a verification it waits for outlives the page', async () => {
    const { search, searches, api, injector } = setup();

    search.startVisit({ source: 'pt.source' });
    search.setQuery('title');
    const failed = search.search(1);

    // The source needs a verification: the runner keeps the operation waiting for a person.
    searches[0]!.reply.reject(
      new HttpErrorResponse({ status: 502, error: { code: 'INTERVENTION_REQUIRED' }, url: '/api/catalog/pt.source/search' }),
    );
    await failed;
    expect(search.error()).not.toBe('');
    // Opening a result or leaving to solve the verification leaves that operation alone.
    await search.open(manga('one'));
    injector.destroy();
    expect(api.cancelSearch).not.toHaveBeenCalled();
  });

  it('keeps an executed search in the URL and runs it again from the URL', async () => {
    const { search, searches, router, api, injector } = setup();

    try {
      search.startVisit({ source: 'pt.source' });
      search.setQuery('one piece');
      search.setFilter('order', 'views');
      const done = search.search(2);

      searches[0]!.reply.resolve(result(2, ['a']));
      await done;
      const url = { source: 'pt.source', query: 'one piece', page: 2, filters: { order: 'views' } };

      expect(router.navigate).toHaveBeenCalledWith(['/sources/search'], {
        queryParams: searchQueryParams(url),
      });
      expect(searchQueryParams(url)).toEqual({
        source: 'pt.source',
        query: 'one piece',
        page: 2,
        filters: '{"order":"views"}',
      });
      expect(search.ownsUrl(url)).toBe(true);

      search.startVisit({ url });
      expect(search.ownsUrl(url)).toBe(true);
      expect([search.query(), search.page(), search.filterValues()]).toEqual(['one piece', 2, { order: 'views' }]);
      expect(api.search).toHaveBeenLastCalledWith(
        'pt.source',
        'one piece',
        2,
        { order: 'views' },
        false,
        expect.any(AbortSignal),
        expect.any(String),
      );
      searches[1]!.reply.resolve(result(2, ['b']));
      await vi.waitFor(() => expect(search.results().map((item) => item.id)).toEqual(['b']));
      expect(router.navigate).toHaveBeenCalledTimes(1);
    } finally {
      injector.destroy();
    }
  });

  it('filters NSFW results locally and keeps the choice in a source URL only when it differs from the preference', async () => {
    const { search, searches, router, api, injector } = setup();

    try {
      search.startVisit({ source: 'pt.source' });
      search.setQuery('one piece');
      const done = search.search(1);

      searches[0]!.reply.resolve(result(1, ['a']));
      await done;
      expect(search.hideNsfw()).toBe(true);
      expect(router.navigate).toHaveBeenLastCalledWith(['/sources/search'], { queryParams: { source: 'pt.source', query: 'one piece' } });

      search.setHideNsfw(false);
      expect(router.navigate).toHaveBeenLastCalledWith(['/sources/search'], {
        queryParams: { source: 'pt.source', query: 'one piece', nsfw: 'show' },
      });
      expect(api.search).toHaveBeenCalledTimes(1);

      const url = readSearchUrl(convertToParamMap({ source: 'pt.source', query: 'one piece', nsfw: 'show' }));

      expect(search.ownsUrl(url)).toBe(true);
      search.startVisit({ url });
      expect(search.hideNsfw()).toBe(false);
      expect(searchQueryParams({ source: ALL_SOURCES, query: 'x', page: 1, filters: {}, nsfw: 'show' })).toEqual({ query: 'x' });
      expect(readSearchUrl(convertToParamMap({ query: 'x', nsfw: 'show' }))?.nsfw).toBeUndefined();
    } finally {
      injector.destroy();
    }
  });

  it('opens an unsaved manga on its dedicated catalog route with the search context', async () => {
    const { search, router, context, injector } = setup();

    try {
      const library = injector.get(LibraryApi);

      library.findBinding = async () => undefined;
      search.startVisit();
      await search.open(manga('one piece'));
      const [url, extras] = router.navigateByUrl.mock.calls[0] as unknown as [string, { state: Record<string, unknown> }];

      expect(url).toBe('/search/pt.source/one%20piece');
      expect(context.isAvailable(extras.state[SEARCH_CONTEXT_STATE] as string)).toBe(true);
    } finally {
      injector.destroy();
    }
  });

  it('restores only through a one-time context token and never stores results in navigation', async () => {
    const { search, searches, router, context, injector } = setup();

    try {
      search.startVisit({ source: 'pt.source' });
      search.setQuery('query');
      const done = search.search(1);

      searches[0]!.reply.resolve(result(1, ['saved']));
      await done;
      await search.open(manga('saved'));
      const [url, extras] = router.navigateByUrl.mock.calls[0] as unknown as [string, { state: Record<string, unknown> }];

      expect(url).toBe('/manga/pt.source/saved');
      const token = extras.state[SEARCH_CONTEXT_STATE] as string;

      expect(Object.values(extras.state)).toEqual([token]);
      expect(context.isAvailable(token)).toBe(true);
      const restored = context.consume(token);

      expect(restored).toMatchObject({ query: 'query', page: 1, scroll: 120, searched: true });
      expect(context.consume(token)).toBeNull();
      search.startVisit({ restore: restored });
      expect(search.results().map((item) => item.id)).toEqual(['saved']);
      context.save(search.snapshot());
      context.discard();
      expect(context.isAvailable(token)).toBe(false);
    } finally {
      injector.destroy();
    }
  });
});

describe('search text is required', () => {
  it('never sends a blank query in either mode', async () => {
    const { search, api, injector } = setup(SOURCES);

    try {
      search.startVisit();

      for (const query of ['', '   ', '\t\n']) {
        search.setQuery(query);
        expect(search.canSearch()).toBe(false);
        await search.search(1);
        search.selectSource('pt.alpha');
        await search.search(1);
        search.selectSource(ALL_SOURCES);
      }

      expect(api.search).not.toHaveBeenCalled();
      search.setQuery('x');
      expect(search.canSearch()).toBe(true);
    } finally {
      injector.destroy();
    }
  });

  it('treats a URL with blank text as an entry without criteria', () => {
    expect(readSearchUrl(convertToParamMap({ query: '  ' }))).toBeUndefined();
    expect(readSearchUrl(convertToParamMap({ source: 'pt.alpha', query: '' }))).toBeUndefined();
    expect(readSearchUrl(convertToParamMap({ source: 'pt.alpha' }))).toBeUndefined();
  });
});

describe('global search', () => {
  it('is the default and keeps only the text in the URL', () => {
    const { search, injector } = setup(SOURCES);

    try {
      search.startVisit();
      expect(search.source()).toBe(ALL_SOURCES);
      expect(search.global()).toBe(true);
      const url = readSearchUrl(convertToParamMap({ query: 'naruto', page: '3', filters: '{}' }));

      expect(url).toEqual({ source: ALL_SOURCES, query: 'naruto', page: 1, filters: {} });
      expect(searchQueryParams(url!)).toEqual({ query: 'naruto' });
    } finally {
      injector.destroy();
    }
  });

  it('sends one independent request per source without filters and shows each answer when it arrives', async () => {
    const { search, searches, router, injector } = setup(SOURCES);

    try {
      search.startVisit();
      search.setFilter('order', 'views');
      search.setQuery('naruto');
      await search.search(1);
      expect(searches.map((item) => [item.source, item.query, item.page])).toEqual([
        ['pt.zeta', 'naruto', 1],
        ['pt.alpha', 'naruto', 1],
        ['pt.middle', 'naruto', 1],
      ]);
      expect(new Set(searches.map((item) => item.requestId)).size).toBe(3);
      expect(router.navigate).toHaveBeenCalledWith(['/sources/search'], {
        queryParams: { query: 'naruto' },
      });
      // Ordered by source name, whatever the answer order.
      expect(search.groups().map((group) => group.name)).toEqual(['Alpha', 'Middle', 'Zeta']);
      expect(search.groups().every((group) => group.pending)).toBe(true);

      searches[0]!.reply.resolve(result(1, ['z1'], true, 'pt.zeta'));
      await settle();
      const zeta = search.groups().find((group) => group.sourceId === 'pt.zeta')!;

      expect([zeta.pending, zeta.items.map((item) => item.id), zeta.hasNext]).toEqual([false, ['z1'], true]);
      expect(search.groups().find((group) => group.sourceId === 'pt.alpha')!.pending).toBe(true);

      searches[1]!.reply.reject(new HttpErrorResponse({ status: 504, error: { code: 'CHALLENGE_SOLVER_TIMEOUT' } }));
      searches[2]!.reply.resolve(result(1, [], false, 'pt.middle'));
      await settle();
      const [alpha, middle] = search.groups();

      expect([alpha!.error, alpha!.errorCode, alpha!.items]).toEqual(['errors.CHALLENGE_SOLVER_TIMEOUT', 'CHALLENGE_SOLVER_TIMEOUT', []]);
      expect([middle!.error, middle!.items, middle!.answered]).toEqual(['', [], true]);
      expect(search.groups().map((group) => group.name)).toEqual(['Alpha', 'Middle', 'Zeta']);
    } finally {
      injector.destroy();
    }
  });

  it('keeps when the pause of a source that blocks the server ends, for its row only', async () => {
    const { search, searches, injector } = setup(SOURCES);

    try {
      search.startVisit();
      search.setQuery('naruto');
      await search.search(1);
      searches[1]!.reply.reject(new HttpErrorResponse({ status: 502, error: { code: 'SERVER_BLOCKED', pausedUntil: 1_800_000_000_000 } }));
      searches[0]!.reply.resolve(result(1, ['z1'], false, 'pt.zeta'));
      await settle();
      const alpha = search.groups().find((group) => group.sourceId === 'pt.alpha')!;
      const zeta = search.groups().find((group) => group.sourceId === 'pt.zeta')!;

      expect([alpha.error, alpha.errorCode, alpha.pausedUntil]).toEqual(['errors.SERVER_BLOCKED', 'SERVER_BLOCKED', 1_800_000_000_000]);
      expect([zeta.error, zeta.items.map((item) => item.id)]).toEqual(['', ['z1']]);
    } finally {
      injector.destroy();
    }
  });

  it('explains a source that blocks the server with a retry and no entry to the verifications', () => {
    const html = readFileSync(fileURLToPath(new URL('../source-result-row/source-result-row.html', import.meta.url)), 'utf8');

    expect(html).toContain("@if (group().errorCode === 'SERVER_BLOCKED' && group().pausedUntil; as until)");
    expect(html).toContain("'search.global.serverBlockedUntil' | translate: { time: (until | uiDate: 'time') }");
    expect(html).toMatch(/@if \(group\(\)\.errorCode === 'INTERVENTION_REQUIRED' && curator\(\)\)/);
  });

  it('pages, retries and refreshes one row without touching the others or the URL', async () => {
    const { search, searches, router, api, injector } = setup(SOURCES);

    try {
      search.startVisit();
      search.setQuery('naruto');
      await search.search(1);
      searches.forEach((item) => item.reply.resolve(result(1, ['a'], true, item.source)));
      await settle();
      const navigations = router.navigate.mock.calls.length;

      search.setQuery('edited but not submitted');

      search.groupPage('pt.alpha', 2);
      expect(searches.at(-1)).toMatchObject({ source: 'pt.alpha', page: 2, query: 'naruto' });
      expect(
        search
          .groups()
          .filter((group) => group.pending)
          .map((group) => group.sourceId),
      ).toEqual(['pt.alpha']);
      const pageTwo = searches.at(-1)!;

      // A newer page request for the same row cancels the previous one end to end.
      search.groupPage('pt.alpha', 2);
      expect(pageTwo.signal.aborted).toBe(true);
      expect(api.cancelSearch).toHaveBeenCalledWith(pageTwo.requestId);
      pageTwo.reply.resolve(result(2, ['stale'], false, 'pt.alpha'));
      searches.at(-1)!.reply.resolve(result(2, ['b'], false, 'pt.alpha'));
      await settle();
      const alpha = search.groups()[0]!;

      expect([alpha.page, alpha.items.map((item) => item.id), alpha.hasNext]).toEqual([2, ['b'], false]);
      search.groupPage('pt.alpha', 3);
      expect(searches.at(-1)!.page).toBe(2);

      search.retryGroup('pt.zeta', true);
      expect(api.search).toHaveBeenLastCalledWith('pt.zeta', 'naruto', 1, {}, true, expect.any(AbortSignal), expect.any(String));
      searches.at(-1)!.reply.resolve(result(1, ['c'], false, 'pt.zeta'));
      await settle();
      search.refreshGroups();
      expect(searches.slice(-3).map((item) => [item.source, item.page])).toEqual([
        ['pt.zeta', 1],
        ['pt.alpha', 2],
        ['pt.middle', 1],
      ]);
      expect(router.navigate.mock.calls.length).toBe(navigations);
    } finally {
      injector.destroy();
    }
  });

  it('cancels pending rows when a new global search starts and ignores their late answers', async () => {
    const { search, searches, api, injector } = setup(SOURCES);

    try {
      search.startVisit();
      search.setQuery('first');
      await search.search(1);
      const first = [...searches];

      search.setQuery('second');
      await search.search(1);
      expect(first.every((item) => item.signal.aborted)).toBe(true);
      expect(api.cancelSearch).toHaveBeenCalledTimes(3);
      first.forEach((item) => item.reply.resolve(result(1, ['old'], false, item.source)));
      await settle();
      expect(search.groups().every((group) => group.pending && group.items.length === 0)).toBe(true);
    } finally {
      injector.destroy();
    }
  });

  it('restores rows on the contextual return and queries again the ones still pending', async () => {
    const { search, searches, router, context, injector } = setup(SOURCES);

    try {
      search.startVisit();
      search.setQuery('naruto');
      await search.search(1);
      searches[0]!.reply.resolve(result(1, ['z'], true, 'pt.zeta'));
      searches[1]!.reply.resolve(result(1, ['a'], true, 'pt.alpha'));
      await settle();
      search.groupPage('pt.alpha', 2);
      searches.at(-1)!.reply.resolve(result(2, ['a2'], false, 'pt.alpha'));
      await settle();
      search.setGroupOffset('pt.alpha', 4);
      await search.open(manga('a2', 'pt.alpha'));
      const [, extras] = router.navigateByUrl.mock.calls[0] as unknown as [string, { state: Record<string, unknown> }];
      const snapshot = context.consume(extras.state[SEARCH_CONTEXT_STATE] as string)!;

      expect(searchQueryParams(snapshot)).toEqual({ query: 'naruto' });
      const before = searches.length;

      search.startVisit({ restore: snapshot });
      const alpha = search.groups()[0]!;

      expect([alpha.page, alpha.items.map((item) => item.id), alpha.offset]).toEqual([2, ['a2'], 4]);
      // Middle was still pending: it is queried again on its page; settled rows are not.
      expect(searches.slice(before).map((item) => [item.source, item.page])).toEqual([['pt.middle', 1]]);
      expect(search.groups().find((group) => group.sourceId === 'pt.middle')!.pending).toBe(true);
    } finally {
      injector.destroy();
    }
  });

  it('reruns every source on page one from a global URL', async () => {
    const { search, searches, injector } = setup(SOURCES);

    try {
      search.startVisit({ url: { source: ALL_SOURCES, query: 'naruto', page: 1, filters: {} } });
      await settle();
      expect(searches.map((item) => [item.source, item.page])).toEqual([
        ['pt.zeta', 1],
        ['pt.alpha', 1],
        ['pt.middle', 1],
      ]);
      expect(search.ownsUrl({ source: ALL_SOURCES, query: 'naruto', page: 1, filters: {} })).toBe(true);
    } finally {
      injector.destroy();
    }
  });

  it('hides source filters in global mode and loads them for a selected source', async () => {
    const { search, api, injector } = setup(SOURCES);

    try {
      search.startVisit();
      search.sourceChanged(search.source());
      expect(api.filters).not.toHaveBeenCalled();
      search.selectSource('pt.alpha');
      search.sourceChanged('pt.alpha');
      expect(api.filters).toHaveBeenCalledWith('pt.alpha', expect.any(AbortSignal));
      search.setFilter('order', 'views');
      search.selectSource(ALL_SOURCES);
      search.sourceChanged(ALL_SOURCES);
      expect(search.filterValues()).toEqual({});
      expect(search.filters()).toEqual([]);
    } finally {
      injector.destroy();
    }
  });
});
