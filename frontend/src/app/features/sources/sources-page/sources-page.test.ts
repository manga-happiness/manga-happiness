import '@angular/compiler';
import { describe, expect, it } from 'vitest';
import type { RepositoryRefreshRun } from '../../../core/api/automation.models.js';
import { REPOSITORY_REFRESH_MIN_INTERVAL_MS, repositoryRefreshDue } from './sources-page.js';

const run = (startedAt: number, finishedAt: number | null = startedAt + 1000): RepositoryRefreshRun => ({
  origin: 'MANUAL',
  startedAt,
  finishedAt,
  refreshed: 1,
  failed: 0,
  updatesAvailable: 0,
  updatesStarted: 0,
});
const state = (latest: RepositoryRefreshRun | null, running: RepositoryRefreshRun | null = null) => ({
  intervalHours: null,
  updateSources: true,
  nextScheduledAt: null,
  updatesWaiting: false,
  running,
  latest,
});

describe('repository refresh when the sources page opens', () => {
  it('runs when never run or the latest run started at least a minute ago', () => {
    const now = 10 * 60_000;

    expect(repositoryRefreshDue(state(null), now)).toBe(true);
    expect(repositoryRefreshDue(state(run(now - REPOSITORY_REFRESH_MIN_INTERVAL_MS)), now)).toBe(true);
  });

  it('skips a refresh started less than a minute ago or still running', () => {
    const now = 10 * 60_000;

    expect(repositoryRefreshDue(state(run(now - 59_999)), now)).toBe(false);
    expect(repositoryRefreshDue(state(run(0), run(now - 5 * 60_000, null)), now)).toBe(false);
  });
});
