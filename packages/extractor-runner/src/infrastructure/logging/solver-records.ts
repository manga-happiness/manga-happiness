import type { SolverReport } from '@manga-happiness/source-runtime';
import type { ProcessLogRecord } from '../../application/models/process-log-record.js';

const OUTCOMES: Record<SolverReport['outcome'], { level: 'info' | 'warn'; text: string }> = {
  resolved: { level: 'info', text: 'resolved the challenge' },
  refused: { level: 'warn', text: 'gave a solution the site refused' },
  failed: { level: 'warn', text: 'did not resolve the challenge' },
  delivered: { level: 'info', text: 'delivered a page' },
  undelivered: { level: 'warn', text: 'did not deliver a page' },
};

/** The log record of one use of a challenge solver: never an address, a cookie or a page. */
export function solverRecord({ sourceId, solver, outcome, durationMs }: SolverReport): ProcessLogRecord {
  const { level, text } = OUTCOMES[outcome];

  return {
    level,
    message: `Challenge solver ${solver.name} ${text} in ${durationMs} ms`,
    ctx: { source: sourceId },
    tags: { solver: solver.name.slice(0, 64), outcome },
  };
}
