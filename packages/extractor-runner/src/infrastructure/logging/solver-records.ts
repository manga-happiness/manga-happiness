import type { SolverReport, SolverSkip } from '@manga-happiness/source-runtime';
import type { ProcessLogRecord } from '../../application/models/process-log-record.js';

const OUTCOMES: Record<SolverReport['outcome'], { level: 'info' | 'warn'; text: string }> = {
  resolved: { level: 'info', text: 'resolved the challenge' },
  refused: { level: 'warn', text: 'gave a solution the site refused' },
  failed: { level: 'warn', text: 'did not resolve the challenge' },
  delivered: { level: 'info', text: 'delivered a page' },
  undelivered: { level: 'warn', text: 'did not deliver a page' },
  passed: { level: 'info', text: 'passed the check of the site' },
  unpassed: { level: 'warn', text: 'did not pass the check of the site' },
  limited: { level: 'warn', text: 'found the site making its visitors wait' },
};

const UNTRIED = { level: 'warn' as const, text: 'could not try the check of the site' };

const SKIPS: Record<SolverSkip['reason'], string> = {
  NEEDS_PERSON: 'only a person gets through the check this source needs',
  NO_SITE_CHECK_SOLVER: 'none is used for the checks a site itself asks for, such as a Turnstile',
  OWN_USER_AGENT: 'the source has a User-Agent of its own, which their solutions do not work with',
};

/** The log record of one use of a challenge solver: never an address, a cookie or a page. */
export function solverRecord({ sourceId, solver, use, outcome, durationMs }: SolverReport): ProcessLogRecord {
  const { level, text } = outcome === 'failed' && use === 'site-check' ? UNTRIED : OUTCOMES[outcome];

  return {
    level,
    message: `Challenge solver ${solver.name} ${text} in ${durationMs} ms`,
    ctx: { source: sourceId },
    tags: { solver: solver.name.slice(0, 64), use, outcome },
  };
}

/** The log record of a verification that asked no challenge solver, with the reason. */
export function solverSkipRecord({ sourceId, reason }: SolverSkip): ProcessLogRecord {
  return {
    level: 'info',
    message: `Challenge solvers skipped: ${SKIPS[reason]}`,
    ctx: { source: sourceId },
    tags: { outcome: 'skipped', reason },
  };
}
