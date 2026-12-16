import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type { ChapterChecks, CheckRun } from '../../../core/api/automation.models.js';
import { ChapterChecksState } from './chapter-checks.js';

const counts = { total: 0, checked: 0, withNews: 0, failed: 0, skipped: 0, pending: 0 };
const run: CheckRun = { id: 'run-1', origin: 'MANUAL', libraryId: null, state: 'RUNNING', startedAt: 1, finishedAt: null, counts };
const idle: ChapterChecks = {
  enabled: false,
  cron: '0 */12 * * *',
  skipUnread: true,
  skipNotStarted: true,
  skipCompleted: true,
  skipCancelled: true,
  skipHiatus: true,
  nextFires: [],
  rule: { include: [], exclude: [] },
  running: null,
  latest: null,
};

function setup(api: Partial<Record<keyof AutomationApi, unknown>>) {
  const injector = Injector.create({ providers: [ChapterChecksState, { provide: AutomationApi, useValue: api }] });

  return { state: injector.get(ChapterChecksState), destroy: () => (injector as unknown as { destroy(): void }).destroy() };
}

beforeEach(() => vi.useFakeTimers());
afterEach(() => vi.useRealTimers());

it('reads the checks again while a run is in progress and stops when it ends', async () => {
  const checks = vi
    .fn()
    .mockResolvedValueOnce({ ...idle, running: run })
    .mockResolvedValueOnce({ ...idle, latest: { ...run, state: 'COMPLETED', finishedAt: 2 } });
  const { state } = setup({ checks });

  await state.load();
  expect(state.checks()?.running?.id).toBe('run-1');
  await vi.advanceTimersByTimeAsync(3000);
  expect(state.checks()?.running).toBeNull();
  expect(state.checks()?.latest?.state).toBe('COMPLETED');
  await vi.advanceTimersByTimeAsync(10000);
  expect(checks).toHaveBeenCalledTimes(2);
});

it('reports a refused manual run with its translated error and keeps the state', async () => {
  const failure = new HttpErrorResponse({ status: 409, error: { code: 'CHECK_ALREADY_RUNNING' } });
  const { state } = setup({ checks: vi.fn(async () => idle), runCheck: vi.fn(async () => Promise.reject(failure)) });

  await state.load();
  await state.run();
  expect(state.error()).toBe('automationErrors.CHECK_ALREADY_RUNNING');
  expect(state.checks()).toEqual(idle);
  expect(state.starting()).toBe(false);
});

it('applies a saved value, polls while it runs and stops once destroyed', async () => {
  const checks = vi.fn(async () => idle);
  const { state, destroy } = setup({ checks });

  state.apply({ ...idle, enabled: true, nextFires: [5], running: run });
  expect(state.checks()?.enabled).toBe(true);
  destroy();
  await vi.advanceTimersByTimeAsync(5000);
  expect(checks).not.toHaveBeenCalled();
});
