import type { SolverReference } from './solver-reference.js';

/**
 * What one use of a solver came to: its solution got the operation through (`resolved`), the site refused it
 * (`refused`), or it gave none (`failed`); a page it requested arrived (`delivered`) or did not (`undelivered`).
 */
export interface SolverReport {
  sourceId: string;
  solver: SolverReference;
  outcome: 'resolved' | 'refused' | 'failed' | 'delivered' | 'undelivered';
  durationMs: number;
}
