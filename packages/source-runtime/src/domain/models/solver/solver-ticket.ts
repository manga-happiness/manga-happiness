import type { SolverWaitClass } from './solver-wait-class.js';

export interface SolverTicket {
  /** Current class; re-read on every grant so a waiting attempt can be promoted. */
  priority(): SolverWaitClass;
  signal?: AbortSignal;
}
