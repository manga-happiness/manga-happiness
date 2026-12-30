/**
 * Why a verification went on without asking any solver: only a person gets through the check the source needs
 * (`NEEDS_PERSON`), no solver passes checks of a site (`NO_SITE_CHECK_SOLVER`), or the source has a User-Agent of its
 * own, which no solver works with (`OWN_USER_AGENT`).
 */
export interface SolverSkip {
  sourceId: string;
  reason: 'NEEDS_PERSON' | 'NO_SITE_CHECK_SOLVER' | 'OWN_USER_AGENT';
}
