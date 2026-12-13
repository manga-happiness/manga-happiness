import type { SessionCookieInput } from '@manga-happiness/extractor-sdk';

export interface SolverIdentityResult {
  generation: number;
  userAgent: string;
  proxy?: string;
  networkKey: string;
  cookies: SessionCookieInput[];
  /** Whether the solver met a challenge on the page (FlareSolverr's solution carried `cf_clearance`); unknown when absent. */
  challenge?: boolean;
}
