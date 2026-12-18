import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { ChapterImportApi } from '../../../core/api/chapter-import-api.js';
import type { ImportBatch } from '../../../core/api/chapter-import.models.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { ImportList, applyMove, queueMove } from './import-list.js';

const batch = (id: string, state: ImportBatch['state'] = 'QUEUED', running = false): ImportBatch => ({
  id,
  state,
  ownerName: 'curadora',
  running,
  replaceExisting: false,
  uploadedFiles: 1,
  uploadedBytes: 10,
  items: 1,
  marked: 1,
  handled: 0,
  outcomes: {},
  titles: ['Obra'],
  createdAt: 1,
  updatedAt: 1,
  queuedAt: 1,
  finishedAt: null,
});

const ids = (order: readonly ImportBatch[]) => order.map((entry) => entry.id);

it('moves an import never above the one being applied, which itself never moves', () => {
  const order = [batch('a', 'APPLYING', true), batch('b'), batch('c', 'PAUSED'), batch('d')];

  expect(queueMove(order, 3, 1)).toEqual({ id: 'd', after: null });
  expect(queueMove(order, 3, 0)).toEqual({ id: 'd', after: null });
  expect(queueMove(order, 1, 2)).toEqual({ id: 'b', after: 'c' });
  expect(queueMove(order, 2, 1)).toEqual({ id: 'c', after: null });
  expect(queueMove(order, 0, 2)).toBeNull();
  expect(queueMove(order, 1, 1)).toBeNull();
  expect(queueMove(order, 1, 0)).toBeNull();
  expect(ids(applyMove(order, { id: 'd', after: null }))).toEqual(['a', 'd', 'b', 'c']);
  expect(ids(applyMove(order, { id: 'b', after: 'd' }))).toEqual(['a', 'c', 'd', 'b']);
  // Without an import being applied, the start is the first place.
  expect(ids(applyMove([batch('b'), batch('c')], { id: 'c', after: null }))).toEqual(['c', 'b']);
});

function harness(api: Partial<Record<keyof ChapterImportApi, unknown>>) {
  const listeners = new Set<() => void>();
  const injector = Injector.create({
    providers: [
      ImportList,
      {
        provide: ChapterImportApi,
        useValue: {
          queue: vi.fn(async () => [batch('a', 'APPLYING', true), batch('b'), batch('c')]),
          history: vi.fn(async () => ({ batches: [], page: 1, size: 20, total: 0 })),
          drafts: vi.fn(async () => ({ drafts: [], draftBytes: 0, pendingBytes: 0, maxPendingBytes: 100 })),
          ...api,
        },
      },
      {
        provide: RuntimeStatus,
        useValue: {
          onImportsChange: (listener: () => void) => {
            listeners.add(listener);

            return () => listeners.delete(listener);
          },
        },
      },
    ],
  });

  return { injector, list: injector.get(ImportList), notify: () => listeners.forEach((listener) => listener()) };
}

it('reads every list again when the imports change elsewhere, and stops listening when it goes away', async () => {
  const queue = vi.fn(async () => [batch('b')]);
  const { injector, list, notify } = harness({ queue });

  await list.reload();
  expect(ids(list.queue())).toEqual(['b']);
  expect(list.canPauseAll()).toBe(true);
  expect(list.canResumeAll()).toBe(false);
  notify();
  await vi.waitFor(() => expect(queue).toHaveBeenCalledTimes(2));
  injector.destroy();
  notify();
  expect(queue).toHaveBeenCalledTimes(2);
});

it('moves at once on the screen and reloads with a notice when the queue changed first', async () => {
  const move = vi.fn(async () => {
    throw new HttpErrorResponse({ status: 409, error: { code: 'IMPORT_QUEUE_CHANGED' } });
  });
  const queue = vi.fn(async () => [batch('a', 'APPLYING', true), batch('b'), batch('c')]);
  const { injector, list } = harness({ move, queue });

  try {
    await list.reload();
    const moving = list.move({ id: 'c', after: null });

    expect(ids(list.queue())).toEqual(['a', 'c', 'b']);
    await moving;
    expect(move).toHaveBeenCalledWith('c', null);
    expect(list.notice()).toBe('imports.list.queueChanged');
    expect(list.error()).toBeNull();
    expect(ids(list.queue())).toEqual(['a', 'b', 'c']);
  } finally {
    injector.destroy();
  }
});

it('retries a failed import and reads the lists again', async () => {
  const retry = vi.fn(async () => null);
  const queue = vi.fn(async () => [batch('r')]);
  const { injector, list } = harness({ retry, queue });

  try {
    await list.retry('r');
    expect(retry).toHaveBeenCalledWith('r');
    expect(ids(list.queue())).toEqual(['r']);
  } finally {
    injector.destroy();
  }
});

it('moves a history page emptied by removals back to the last page with imports', async () => {
  const history = vi.fn(async (page: number) => ({ batches: page === 1 ? [batch('x', 'DONE')] : [], page, size: 20, total: 1 }));
  const { injector, list } = harness({ history });

  try {
    list.choosePage(2, 20);
    await vi.waitFor(() => expect(list.history()?.batches.length).toBe(1));
    expect(list.page()).toBe(1);
  } finally {
    injector.destroy();
  }
});
