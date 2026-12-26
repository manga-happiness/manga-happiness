import type { PageRequest } from './page-request.js';
import type { SolverWaitClass } from './solver-wait-class.js';

/** A page to request through the solver [solver] (its id) while the site refuses the server. */
export type SolverPageRequest = PageRequest & {
  solver: string;
  priority: SolverWaitClass;
  signal?: AbortSignal;
};
