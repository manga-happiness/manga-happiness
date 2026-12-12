import type { SessionCookieInput } from '@manga-happiness/extractor-sdk';

export interface SolverIdentityResult {
  generation: number;
  userAgent: string;
  proxy?: string;
  networkKey: string;
  cookies: SessionCookieInput[];
}
