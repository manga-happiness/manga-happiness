import type { SolverWaitClass } from './solver-wait-class.js';

export interface SolverRequest {
  interventionId: string;
  url: string;
  signal?: AbortSignal;
  /** Current wait class of the attempt; read whenever the solver queue grants a slot. */
  priority?: () => SolverWaitClass;
  /** Remaining time the interested operations still accept, read when the slot is granted. */
  remainingMs?: () => number | undefined;
  /** Upper bound for this resolution, never above the solver's configured timeout. */
  timeoutMs?: number;
  /** Ids of the solvers this verification already tried; the next one in order answers. */
  exclude?: readonly string[];
}
