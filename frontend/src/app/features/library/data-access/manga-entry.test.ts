import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { Router } from '@angular/router';
import { expect, it, vi } from 'vitest';
import { LibraryApi } from '../../../core/api/library-api.js';
import type { Details } from '../../../core/api/catalog.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { LibraryEntries } from '../../../core/library/library-entries.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { MangaEntry } from './manga-entry.js';

const details = (libraryId: string, title: string) =>
  ({
    manga: {
      libraryId,
      librarySourceId: 'unknown',
      sourceId: 'unknown',
      id: 'x',
      title,
      bindingRevision: 1,
    },
    chapters: [],
  }) as unknown as Details;

it('ignores late details of a previous identity and treats a canonical alias as the same visit', async () => {
  const replies = new Map<string, (value: Details) => void>();
  const api = {
    resolve: vi.fn((_source: string, id: string) => new Promise<Details>((resolve) => replies.set(id, resolve))),
  };
  const router = { url: '/manga/unknown/b', navigateByUrl: vi.fn(async () => true) };
  const injector = Injector.create({
    providers: [
      MangaEntry,
      { provide: LibraryApi, useValue: api },
      { provide: AuthSession, useValue: { hasRole: () => false } },
      { provide: LibraryEntries, useValue: {} },
      { provide: RuntimeStatus, useValue: { refresh: async () => {} } },
      { provide: Router, useValue: router },
    ],
  });

  try {
    const entry = injector.get(MangaEntry);

    expect(entry.open({ source: 'pt.old', id: 'a' })).toBe(true);
    expect(entry.open({ source: 'unknown', id: 'b' })).toBe(true);
    replies.get('b')!(details('b', 'Current'));
    await Promise.resolve();
    expect(entry.busy()).toBe(false);
    replies.get('a')!(details('a', 'Previous'));
    await Promise.resolve();
    expect(entry.data()?.manga.title).toBe('Current');
    expect(entry.busy()).toBe(false);
    expect(router.navigateByUrl).not.toHaveBeenCalled();
    expect(entry.open({ source: 'unknown', id: 'b' })).toBe(false);
    expect(api.resolve).toHaveBeenCalledTimes(2);
  } finally {
    injector.destroy();
  }
});

const bound = (libraryId: string, coverUrl: string) =>
  ({
    manga: {
      libraryId,
      librarySourceId: 'test.kotlin',
      sourceId: 'test.kotlin',
      id: 'x',
      title: 'Bound',
      bindingRevision: 1,
      coverUrl,
    },
    chapters: [],
  }) as unknown as Details;

function coverFixture(refreshCover: (libraryId: string) => Promise<{ coverUrl: string }>) {
  const resolved = new Map<string, Details>([
    ['a', bound('a', 'api/library/entries/a/cover?v=old')],
    ['b', bound('b', 'api/library/entries/b/cover?v=b')],
    ['u', details('u', 'Detached')],
  ]);
  const api = {
    resolve: vi.fn(async (_source: string, id: string) => resolved.get(id)!),
    refreshCover: vi.fn(refreshCover),
  };
  const library = { reload: vi.fn(async () => []) };
  const runtime = { refresh: vi.fn(async () => {}) };
  const router = { url: '/manga/test.kotlin/a', navigateByUrl: vi.fn(async () => true) };
  const injector = Injector.create({
    providers: [
      MangaEntry,
      { provide: LibraryApi, useValue: api },
      { provide: AuthSession, useValue: { hasRole: () => false } },
      { provide: LibraryEntries, useValue: library },
      { provide: RuntimeStatus, useValue: runtime },
      { provide: Router, useValue: router },
    ],
  });

  return { injector, api, library, runtime, entry: injector.get(MangaEntry) };
}

const settle = () => new Promise((resolve) => setTimeout(resolve));

it('revalidates only stale chapters as a curator and keeps the saved work if revalidation fails', async () => {
  const fresh = bound('a', '/cover');
  const stale = { ...fresh, chaptersNeedRefresh: true };
  const api = {
    resolve: vi.fn().mockResolvedValueOnce(stale).mockResolvedValueOnce(stale).mockResolvedValueOnce(fresh).mockResolvedValueOnce(stale),
    revalidateChapters: vi
      .fn()
      .mockRejectedValueOnce(new HttpErrorResponse({ status: 404, error: { code: 'LIBRARY_NOT_FOUND' } }))
      .mockResolvedValueOnce(fresh),
  };
  const auth = { hasRole: vi.fn(() => true) };
  const injector = Injector.create({
    providers: [
      MangaEntry,
      { provide: LibraryApi, useValue: api },
      { provide: AuthSession, useValue: auth },
      { provide: LibraryEntries, useValue: {} },
      { provide: RuntimeStatus, useValue: {} },
      { provide: Router, useValue: { url: '/manga/test.kotlin/a' } },
    ],
  });

  try {
    const entry = injector.get(MangaEntry);

    entry.open({ source: 'test.kotlin', id: 'a' });
    await settle();
    expect(entry.data()).toBe(stale);
    expect(entry.error()).toBe('library.notFound');
    expect(entry.busy()).toBe(false);

    await entry.load();
    expect(entry.data()).toBe(fresh);
    expect(api.revalidateChapters).toHaveBeenCalledTimes(2);
    expect(api.revalidateChapters).toHaveBeenLastCalledWith('a', 1, expect.any(AbortSignal));

    await entry.load();
    auth.hasRole.mockReturnValue(false);
    await entry.load();
    expect(entry.data()).toBe(stale);
    expect(api.revalidateChapters).toHaveBeenCalledTimes(2);
  } finally {
    injector.destroy();
  }
});

it('replaces the cover address after a successful refresh without reloading the entry', async () => {
  const { injector, api, library, runtime, entry } = coverFixture(async () => ({
    coverUrl: 'api/library/entries/a/cover?v=new',
  }));

  try {
    entry.open({ source: 'test.kotlin', id: 'a' });
    await settle();
    const pending = entry.refreshCover();

    expect(entry.coverRefreshing()).toBe(true);
    await pending;
    expect(entry.coverRefreshing()).toBe(false);
    expect(entry.coverError()).toBe('');
    expect(entry.coverUpdated()).toBe(true);
    expect(entry.data()?.manga.coverUrl).toBe('api/library/entries/a/cover?v=new');
    expect(api.resolve).toHaveBeenCalledTimes(1);
    expect(library.reload).toHaveBeenCalled();
    expect(runtime.refresh).toHaveBeenCalled();
  } finally {
    injector.destroy();
  }
});

it('keeps the previous cover with a recoverable error and ignores detached entries', async () => {
  const failure = new HttpErrorResponse({ status: 502, error: { code: 'INVALID_IMAGE' } });
  const { injector, api, entry } = coverFixture(async () => {
    throw failure;
  });

  try {
    entry.open({ source: 'test.kotlin', id: 'a' });
    await settle();
    await entry.refreshCover();
    expect(entry.coverRefreshing()).toBe(false);
    expect(entry.coverError()).toBe('errors.INVALID_IMAGE');
    expect(entry.data()?.manga.coverUrl).toBe('api/library/entries/a/cover?v=old');
    entry.open({ source: 'unknown', id: 'u' });
    await settle();
    expect(entry.coverError()).toBe('');
    await entry.refreshCover();
    expect(api.refreshCover).toHaveBeenCalledTimes(1);
  } finally {
    injector.destroy();
  }
});

it('drops a late cover result of a previous identity', async () => {
  let reply: (value: { coverUrl: string }) => void = () => undefined;
  const { injector, entry } = coverFixture(() => new Promise<{ coverUrl: string }>((resolve) => (reply = resolve)));

  try {
    entry.open({ source: 'test.kotlin', id: 'a' });
    await settle();
    const pending = entry.refreshCover();

    entry.open({ source: 'test.kotlin', id: 'b' });
    await settle();
    reply({ coverUrl: 'api/library/entries/a/cover?v=late' });
    await pending;
    expect(entry.data()?.manga.coverUrl).toBe('api/library/entries/b/cover?v=b');
    expect(entry.coverRefreshing()).toBe(false);
    expect(entry.coverUpdated()).toBe(false);
  } finally {
    injector.destroy();
  }
});
