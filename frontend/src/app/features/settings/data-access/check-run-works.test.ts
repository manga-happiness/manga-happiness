import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type { CheckItem, CheckItemsPage } from '../../../core/api/automation.models.js';
import { CheckRunWorksState } from './check-run-works.js';

const item = (title: string, inLibrary = true): CheckItem => ({
  libraryId: `lib-${title}`,
  title,
  sourceId: 'toon',
  outcome: 'CHECKED',
  reason: null,
  discovered: 0,
  at: 1,
  inLibrary,
  coverUrl: inLibrary ? `/api/library/entries/lib-${title}/cover` : null,
  url: inLibrary ? `https://example.test/${title}` : null,
  librarySourceId: inLibrary ? 'toon' : null,
});

function setup(checkItems: (runId: string, cursor: string | null, signal?: AbortSignal) => Promise<CheckItemsPage>) {
  const api = { checkItems: vi.fn(checkItems) };
  const injector = Injector.create({ providers: [CheckRunWorksState, { provide: AutomationApi, useValue: api }] });

  return { state: injector.get(CheckRunWorksState), api, destroy: () => (injector as unknown as { destroy(): void }).destroy() };
}

it('loads the works of a run page by page until the last one', async () => {
  const { state, api } = setup(async (_run, cursor) =>
    cursor === null ? { items: [item('a'), item('b')], next: '2' } : { items: [item('gone', false)], next: null },
  );

  await state.open('run-1');
  expect(state.items().map((work) => work.title)).toEqual(['a', 'b']);
  expect(state.done()).toBe(false);
  await state.more();
  expect(state.items().map((work) => work.title)).toEqual(['a', 'b', 'gone']);
  expect(state.done()).toBe(true);
  await state.more();
  expect(api.checkItems.mock.calls.map((call) => call.slice(0, 2))).toEqual([
    ['run-1', null],
    ['run-1', '2'],
  ]);
});

it('reports a failed page and loads it again on retry', async () => {
  const failure = new HttpErrorResponse({ status: 404, error: { code: 'CHECK_RUN_NOT_FOUND' } });
  const { state } = setup(
    vi
      .fn()
      .mockRejectedValueOnce(failure)
      .mockResolvedValueOnce({ items: [item('a')], next: null }),
  );

  await state.open('run-1');
  expect(state.error()).toBe('automationErrors.CHECK_RUN_NOT_FOUND');
  expect(state.items()).toEqual([]);
  await state.more();
  expect(state.error()).toBe('');
  expect(state.items().map((work) => work.title)).toEqual(['a']);
});

it('drops a page that answers after another run was opened or the owner went away', async () => {
  let release: (page: CheckItemsPage) => void = () => undefined;
  const pending = new Promise<CheckItemsPage>((resolve) => (release = resolve));
  const { state, destroy } = setup(
    vi
      .fn()
      .mockReturnValueOnce(pending)
      .mockResolvedValueOnce({ items: [item('second')], next: null }),
  );

  const first = state.open('run-1');

  await state.open('run-2');
  release({ items: [item('stale')], next: null });
  await first;
  expect(state.items().map((work) => work.title)).toEqual(['second']);
  destroy();
});
