import type { SolverReference } from './solver-reference.js';
import type { SolverUse } from './solver-use.js';

/**
 * What one use of a solver came to. In a challenge, its solution got the operation through (`resolved`), the site refused
 * it (`refused`), or it gave none (`failed`). A page it requested arrived (`delivered`) or did not (`undelivered`). In a
 * check of the site, its browser got through (`passed`), the site did not accept it (`unpassed`), the site makes the
 * visitor wait (`limited`), or it failed before the check began (`failed`).
 */
export interface SolverReport {
  sourceId: string;
  solver: SolverReference;
  use: SolverUse;
  outcome: 'resolved' | 'refused' | 'failed' | 'delivered' | 'undelivered' | 'passed' | 'unpassed' | 'limited';
  durationMs: number;
}
