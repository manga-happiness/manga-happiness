import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { RunnerApi } from '../../../core/api/runner-api.js';
import type { RunnerReleases, RunnerSettings, RunnerStatus } from '../../../core/api/runner.models.js';
import { RunnerState, warnsAboutOnlineImages } from './runner.js';

const settings: RunnerSettings = {
  idleMinutes: 10,
  recycleMegabytes: null,
  workers: 6,
  workersInUse: 4,
  maxWorkers: 4,
  solverIdleMinutes: 5,
  flareSolverrUrl: null,
  flareSolverrTimeoutSeconds: 60,
  imageOverflowEnabled: true,
  imageOverflowQuotaMegabytes: 512,
  stalledClientSeconds: 60,
  updatePolicy: 'NOTIFY',
  onlineImagesPerReading: 4,
  browserUserAgent: null,
  browserUserAgentOrigin: null,
};
const releases: RunnerReleases = {
  unavailable: null,
  bundledVersion: '1.0.0',
  activeVersion: null,
  previous: false,
  previousVersion: null,
  lastCheckAt: null,
  lastCheckError: null,
  update: null,
  offers: [],
  rejected: [],
};
const status: RunnerStatus = {
  process: {
    state: 'STOPPED',
    generation: null,
    version: null,
    release: false,
    residentBytes: null,
    activeOperations: 0,
    lastEnd: null,
    failure: null,
  },
  releases,
};

function setup(api: Partial<Record<keyof RunnerApi, unknown>>) {
  const injector = Injector.create({ providers: [RunnerState, { provide: RunnerApi, useValue: api }] });

  return injector.get(RunnerState);
}

it('loads the settings with the workers in use and the process state', async () => {
  const state = setup({ settings: vi.fn(async () => settings), status: vi.fn(async () => status) });

  await state.load();
  expect(state.settings()?.workers).toBe(6);
  expect(state.settings()?.workersInUse).toBe(4);
  expect(state.status()?.process.state).toBe('STOPPED');
});

it('warns about online images per reading only above what HTTP/1.1 browsers use', () => {
  expect(warnsAboutOnlineImages(settings.onlineImagesPerReading)).toBe(false);
  expect(warnsAboutOnlineImages(1)).toBe(false);
  expect(warnsAboutOnlineImages(5)).toBe(true);
  expect(warnsAboutOnlineImages(10)).toBe(true);
  expect(warnsAboutOnlineImages(null)).toBe(false);
});

it('shows the releases a check found and the installed one for the next start', async () => {
  const found = { ...releases, update: '0.2.0', lastCheckAt: 5 };
  const installed = { ...found, activeVersion: '0.2.0', update: null };
  const status$ = vi
    .fn()
    .mockResolvedValueOnce(status)
    .mockResolvedValueOnce({ ...status, releases: found });
  const state = setup({
    settings: vi.fn(async () => settings),
    status: status$.mockResolvedValue({ ...status, releases: installed }),
    check: vi.fn(async () => found),
    install: vi.fn(async () => installed),
  });

  await state.load();
  expect(await state.check()).toBe(true);
  expect(state.notice()?.key).toBe('runner.updates.checked');
  expect(await state.install('0.2.0')).toBe(true);
  expect(state.status()?.releases.activeVersion).toBe('0.2.0');
});

it('reports a refused action with its translated code and keeps the state', async () => {
  const failure = new HttpErrorResponse({ status: 422, error: { code: 'RUNNER_RELEASE_INVALID_SIGNATURE' } });
  const state = setup({
    settings: vi.fn(async () => settings),
    status: vi.fn(async () => status),
    install: vi.fn(async () => Promise.reject(failure)),
  });

  await state.load();
  expect(await state.install('0.2.0')).toBe(false);
  expect(state.notice()).toEqual({ kind: 'error', key: 'runner.errors.RUNNER_RELEASE_INVALID_SIGNATURE' });
  expect(state.status()?.releases.activeVersion).toBeNull();
  expect(state.busy()).toBeNull();
});

it('tells how many operations a restart interrupts before restarting', async () => {
  const restart = vi.fn(async () => ({ operations: 3 }));
  const state = setup({
    status: vi.fn(async () => status),
    restartImpact: vi.fn(async () => ({ operations: 3 })),
    restart,
  });

  expect(await state.restartImpact()).toBe(3);
  expect(restart).not.toHaveBeenCalled();
  expect(await state.restart()).toBe(true);
  expect(state.notice()?.key).toBe('runner.restart.done');
});
