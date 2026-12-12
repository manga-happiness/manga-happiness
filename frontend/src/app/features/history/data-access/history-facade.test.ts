import '@angular/compiler';
import { Injector } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { ReadingHistoryApi } from '../../../core/api/reading-history-api.js';
import type { ReadingHistoryEntry, ReadingHistoryPage } from '../../../core/api/reading-history.models.js';
import { HistoryFacade } from './history-facade.js';

const entry = (libraryId: string): ReadingHistoryEntry => ({
  libraryId,
  title: libraryId,
  coverUrl: null,
  sourceId: 'source',
  mangaId: libraryId,
  chapterId: '1',
  chapterName: 'Chapter 1',
  chapterNumber: '1',
  readAt: 100,
  state: 'unread',
  position: null,
  readable: true,
});

it('drops a previous visit’s page after a reload and continues from the new cursor', async () => {
  const first = Promise.withResolvers<ReadingHistoryPage>();
  const api = {
    page: vi
      .fn()
      .mockReturnValueOnce(first.promise)
      .mockResolvedValueOnce({ entries: [entry('latest')], nextCursor: 'next' })
      .mockResolvedValueOnce({ entries: [entry('older')], nextCursor: null }),
  };
  const injector = Injector.create({ providers: [HistoryFacade, { provide: ReadingHistoryApi, useValue: api }] });

  try {
    const history = injector.get(HistoryFacade);
    const original = history.reload();

    await history.reload();
    first.resolve({ entries: [entry('stale')], nextCursor: 'stale' });
    await original;
    await history.loadMore();
    expect(history.entries().map(({ libraryId }) => libraryId)).toEqual(['latest', 'older']);
    expect(api.page).toHaveBeenLastCalledWith('next', expect.any(AbortSignal));
    expect(history.hasMore()).toBe(false);
  } finally {
    injector.destroy();
  }
});
