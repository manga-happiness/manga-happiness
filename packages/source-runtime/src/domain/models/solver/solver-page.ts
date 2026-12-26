import type { SessionCookieInput } from '@manga-happiness/extractor-sdk';

/** A page a solver requested: the text the site answered, after the solver's browser opened it. */
export interface SolverPage {
  /** Address the page ended at, after any redirect. */
  url: string;
  status: number;
  contentType: string;
  body: string;
  cookies: SessionCookieInput[];
}
