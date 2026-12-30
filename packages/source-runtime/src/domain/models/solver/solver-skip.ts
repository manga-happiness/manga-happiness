/**
 * Why a verification went on without asking any solver: the source needs its own check passed in the verification
 * browser, such as a Turnstile of the site's reader (`BROWSER_CHECK`), or it has a User-Agent of its own, which no
 * solution works with (`OWN_USER_AGENT`).
 */
export interface SolverSkip {
  sourceId: string;
  reason: 'BROWSER_CHECK' | 'OWN_USER_AGENT';
}
