import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type { RepositoryRefreshes, RepositoryRefreshRun } from '../../../core/api/automation.models.js';
import { RepositoryRefreshesState } from './repository-refreshes.js';

const run: RepositoryRefreshRun = {
  origin: 'MANUAL',
  startedAt: 1,
  finishedAt: null,
  refreshed: 0,
  failed: 0,
  updatesAvailable: 0,
  updatesStarted: 0,
};
const idle: RepositoryRefreshes = {
  intervalHours: 24,
  updateSources: true,
  nextScheduledAt: 10,
  updatesWaiting: false,
  running: null,
  latest: null,
};

function setup(api: Partial<Record<keyof AutomationApi, unknown>>) {
  const injector = Injector.create({ providers: [RepositoryRefreshesState, { provide: AutomationApi, useValue: api }] });

  return { state: injector.get(RepositoryRefreshesState), destroy: () => (injector as unknown as { destroy(): void }).destroy() };
}

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

it('starts a run now, reads it again while it runs and stops when it ends', async () => {
  const finished = { ...run, finishedAt: 2, refreshed: 2, failed: 1, updatesAvailable: 3 };
  const repositoryRefreshes = vi
    .fn()
    .mockResolvedValueOnce(idle)
    .mockResolvedValueOnce({ ...idle, running: run })
    .mockResolvedValueOnce({ ...idle, latest: finished });
  const runRepositoryRefresh = vi.fn(async () => run);
  const { state } = setup({ repositoryRefreshes, runRepositoryRefresh });

  await state.load();
  await state.run();
  expect(runRepositoryRefresh).toHaveBeenCalledOnce();
  expect(state.status()).toBe('repositoryRefresh.started');
  expect(state.refreshes()?.running).toEqual(run);
  await vi.advanceTimersByTimeAsync(2000);
  expect(state.refreshes()?.running).toBeNull();
  expect(state.refreshes()?.latest).toEqual(finished);
  await vi.advanceTimersByTimeAsync(10000);
  expect(repositoryRefreshes).toHaveBeenCalledTimes(3);
});

it('reports a refused run with its translated error and keeps the state', async () => {
  const failure = new HttpErrorResponse({ status: 409, error: { code: 'REFRESH_ALREADY_RUNNING' } });
  const { state } = setup({
    repositoryRefreshes: vi.fn(async () => idle),
    runRepositoryRefresh: vi.fn(async () => Promise.reject(failure)),
  });

  await state.load();
  await state.run();
  expect(state.error()).toBe('automationErrors.REFRESH_ALREADY_RUNNING');
  expect(state.refreshes()).toEqual(idle);
  expect(state.starting()).toBe(false);
});

it('stops polling once destroyed', async () => {
  const repositoryRefreshes = vi.fn(async () => idle);
  const { state, destroy } = setup({ repositoryRefreshes });

  state.apply({ ...idle, running: run });
  destroy();
  await vi.advanceTimersByTimeAsync(5000);
  expect(repositoryRefreshes).not.toHaveBeenCalled();
});
