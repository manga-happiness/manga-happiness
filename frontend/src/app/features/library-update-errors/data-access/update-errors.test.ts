import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { afterEach, expect, it, vi } from 'vitest';
import { LibraryUpdateErrorsApi } from '../../../core/api/library-update-errors-api.js';
import type { UpdateError, UpdateErrorsPage } from '../../../core/api/library-update-errors.models.js';
import { UpdateErrorsState } from './update-errors.js';

const error = (libraryId: string, httpStatus: number | null = 404, code = 'HTTP_ERROR'): UpdateError => ({
  libraryId,
  title: libraryId,
  sourceId: 'source',
  coverUrl: null,
  code,
  httpStatus,
  failedAt: 100,
  retryable: true,
});

/** The answer with [items], whose groups and total count them unless [change] says otherwise. */
function answer(items: UpdateError[], change: Partial<UpdateErrorsPage> = {}): UpdateErrorsPage {
  const groups = new Map<string, UpdateErrorsPage['groups'][number]>();

  for (const { code, httpStatus } of items) {
    const key = `${code}:${httpStatus}`;

    groups.set(key, { code, httpStatus, count: (groups.get(key)?.count ?? 0) + 1 });
  }

  return { groups: [...groups.values()], total: items.length, hiddenNsfw: 0, running: false, asOf: 100, items, next: null, ...change };
}

const injectors: { destroy(): void }[] = [];

function setup() {
  const api = {
    page: vi.fn<LibraryUpdateErrorsApi['page']>(async () => answer([])),
    retryAll: vi.fn(async () => ({ counts: { total: 12 } })),
    retry: vi.fn(async () => ({ counts: { total: 1 } })),
    clear: vi.fn(async () => ({ cleared: 8 })),
  };
  const injector = Injector.create({ providers: [UpdateErrorsState, { provide: LibraryUpdateErrorsApi, useValue: api }] });

  injectors.push(injector);

  return { api, state: injector.get(UpdateErrorsState), injector };
}

afterEach(() => injectors.splice(0).forEach((injector) => injector.destroy()));

it('groups the loaded works by reason and status with the counts of the whole list', async () => {
  const { api, state } = setup();

  api.page.mockResolvedValue(
    answer([error('a'), error('b', 503), error('c', null, 'VERIFICATION_EXPIRED')], {
      groups: [
        { code: 'HTTP_ERROR', httpStatus: 404, count: 3 },
        { code: 'HTTP_ERROR', httpStatus: 503, count: 1 },
        { code: 'VERIFICATION_EXPIRED', httpStatus: null, count: 1 },
        { code: 'TIMEOUT', httpStatus: null, count: 9 },
      ],
      total: 14,
      next: 'more',
    }),
  );
  await state.refresh();
  // A reason none of whose works was loaded yet waits for its page.
  expect(state.sections().map((section) => [section.key, section.count, section.items.map((item) => item.libraryId)])).toEqual([
    ['HTTP_ERROR:404', 3, ['a']],
    ['HTTP_ERROR:503', 1, ['b']],
    ['VERIFICATION_EXPIRED:', 1, ['c']],
  ]);
  expect(state.sections()[2]!.failure.verification).toBe(true);
  expect(state.total()).toBe(14);
  expect(state.hasMore()).toBe(true);
});

it('loads the next page and, on a change, reads as many works as were shown and drops the solved ones', async () => {
  const { api, state } = setup();
  const works = Array.from({ length: 80 }, (_, index) => error(`w${index}`));

  api.page.mockResolvedValueOnce(answer(works.slice(0, 50), { total: 80, next: 'second' }));
  await state.refresh();
  api.page.mockResolvedValueOnce(answer(works.slice(50), { total: 80 }));
  await state.more();
  expect(api.page).toHaveBeenLastCalledWith({ statuses: [], hideNsfw: true }, 'second', 50, expect.any(AbortSignal));
  expect(state.sections()[0]!.items).toHaveLength(80);
  await state.more();
  expect(api.page).toHaveBeenCalledTimes(2);

  api.page.mockResolvedValueOnce(answer(works.slice(1, 51), { total: 79, next: 'second' }));
  api.page.mockResolvedValueOnce(answer(works.slice(51), { total: 79 }));
  await state.refresh();
  expect(state.sections()[0]!.items).toHaveLength(79);
  expect(state.sections()[0]!.items[0]!.libraryId).toBe('w1');
});

it('reads once more for the changes that arrive during a read', async () => {
  const { api, state } = setup();
  const first = Promise.withResolvers<UpdateErrorsPage>();

  api.page.mockReturnValueOnce(first.promise).mockResolvedValueOnce(answer([]));
  const reading = state.refresh();

  await state.refresh();
  await state.refresh();
  first.resolve(answer([error('a')]));
  await reading;
  expect(api.page).toHaveBeenCalledTimes(2);
  expect(state.total()).toBe(0);
});

it('drops the answer of older filters and starts over with the new ones', async () => {
  const { api, state } = setup();
  const old = Promise.withResolvers<UpdateErrorsPage>();

  api.page.mockReturnValueOnce(old.promise).mockResolvedValueOnce(answer([error('kept')], { hiddenNsfw: 0 }));
  const reading = state.refresh();

  await state.chooseHideNsfw(false);
  old.resolve(answer([error('old')]));
  await reading;
  expect(state.sections()[0]!.items.map((item) => item.libraryId)).toEqual(['kept']);
  await state.chooseStatuses(['downloaded']);
  expect(api.page).toHaveBeenLastCalledWith({ statuses: ['downloaded'], hideNsfw: false }, null, 50, expect.any(AbortSignal));
  expect(state.filtered()).toBe(true);
});

it('sends the filters and the moment of the list to the actions, and announces how many works they reached', async () => {
  const { api, state } = setup();

  api.page.mockResolvedValue(answer([error('a')], { asOf: 700 }));
  await state.chooseStatuses(['unread']);
  await state.retryAll();
  expect(api.retryAll).toHaveBeenCalledWith({ statuses: ['unread'], hideNsfw: true });
  expect(state.notice()).toEqual({ message: 'updateErrors.retryStarted', count: 12 });
  await state.retry('a');
  expect(api.retry).toHaveBeenCalledWith('a');
  await state.clear(state.asOf());
  expect(api.clear).toHaveBeenCalledWith({ statuses: ['unread'], hideNsfw: true }, 700);
  expect(state.notice()).toEqual({ message: 'updateErrors.cleared', count: 8 });
  expect(state.busy()).toBe('');
});

it('translates a refused retry and keeps the list', async () => {
  const { api, state } = setup();

  api.page.mockResolvedValue(answer([error('a')]));
  await state.refresh();
  api.retryAll.mockRejectedValue(new HttpErrorResponse({ status: 409, error: { code: 'CHECK_ALREADY_RUNNING' } }));
  await state.retryAll();
  expect(state.actionError()).toBe('automationErrors.CHECK_ALREADY_RUNNING');
  expect(state.notice()).toBeNull();
  expect(state.total()).toBe(1);
});

it('keeps the shown works when a later read fails', async () => {
  const { api, state } = setup();

  api.page.mockResolvedValueOnce(answer([error('a')]));
  await state.refresh();
  api.page.mockRejectedValueOnce(new HttpErrorResponse({ status: 0 }));
  await state.refresh();
  expect(state.loadError()).toBe('errors.connection');
  expect(state.total()).toBe(1);
});

it('offers no new attempt when no listed work has a linked source', async () => {
  const { api, state } = setup();

  api.page.mockResolvedValueOnce(answer([{ ...error('a'), retryable: false }]));
  await state.refresh();
  expect(state.retryable()).toBe(false);
});
