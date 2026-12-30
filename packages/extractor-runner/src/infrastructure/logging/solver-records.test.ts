import { describe, expect, it } from 'vitest';
import { validate } from '@manga-happiness/runtime-protocol';
import type { SolverReport } from '@manga-happiness/source-runtime';
import { processLogLine } from './process-log-lines.js';
import { solverRecord, solverSkipRecord } from './solver-records.js';

describe('solver records', () => {
  it.each([
    ['resolved', 'info'],
    ['refused', 'warn'],
    ['failed', 'warn'],
    ['delivered', 'info'],
    ['undelivered', 'warn'],
    ['passed', 'info'],
    ['unpassed', 'warn'],
    ['limited', 'warn'],
  ] as const)('names the source, the solver, its use, the time and the outcome (%s)', (outcome, level) => {
    const report: SolverReport = {
      sourceId: 'test.source',
      solver: { id: 'private-id', name: 'My solver' },
      use: 'site-check',
      outcome,
      durationMs: 1250,
    };
    const line = validate<{ l: string; m: string; ctx: object; tags: object }>(
      'ProcessLogLine',
      JSON.parse(processLogLine(solverRecord(report))),
    );

    expect(line).toMatchObject({ l: level, ctx: { source: 'test.source' }, tags: { solver: 'My solver', use: 'site-check', outcome } });
    expect(line.m).toMatch(/^Challenge solver My solver .+ in 1250 ms$/);
    expect(JSON.stringify(line)).not.toContain('private-id');
  });

  it.each([
    ['NEEDS_PERSON', /only a person/],
    ['NO_SITE_CHECK_SOLVER', /Turnstile/],
    ['OWN_USER_AGENT', /User-Agent of its own/],
  ] as const)('explains why no solver was asked (%s)', (reason, text) => {
    const line = validate<{ l: string; m: string; ctx: object; tags: object }>(
      'ProcessLogLine',
      JSON.parse(processLogLine(solverSkipRecord({ sourceId: 'test.source', reason }))),
    );

    expect(line).toMatchObject({ l: 'info', ctx: { source: 'test.source' }, tags: { outcome: 'skipped', reason } });
    expect(line.m).toMatch(/^Challenge solvers skipped: /);
    expect(line.m).toMatch(text);
  });
});
