import type { SessionCookieInput } from '@manga-happiness/extractor-sdk';
import type { SolverReference } from '../solver/solver-reference.js';

export interface SolverIdentityResult {
  generation: number;
  userAgent: string;
  proxy?: string;
  networkKey: string;
  cookies: SessionCookieInput[];
  /** Whether the solver met a challenge on the page (FlareSolverr's solution carried `cf_clearance`); unknown when absent. */
  challenge?: boolean;
  /** The solver of the list that answered; absent for a client that has only one, so no other is left to try. */
  solver?: SolverReference;
}
