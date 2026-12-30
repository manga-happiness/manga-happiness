import type { SiteCheckBrowser } from './site-check-browser.js';
import type { SiteCheckOpening } from '../models/site-check-opening.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import type { SolverReference } from '../../domain/models/solver/solver-reference.js';

/** Opens the browsers of the challenge solvers that pass the checks of a site. */
export interface SiteCheckBrowsers {
  /** False while the host cannot open one at all, such as with an older backend. */
  readonly available: boolean;
  /**
   * Opens a browser with the cookies and network route of [session] in the first solver in order that
   * `opening.exclude` does not name. Fails with a `SolverAttemptError` that names the solver, or none when no other is
   * left, and with `CHALLENGE_SOLVER_TIMEOUT` when whoever waits on screen ran out of time.
   */
  open(
    session: RuntimeSession,
    opening: SiteCheckOpening,
    signal: AbortSignal,
  ): Promise<{ solver: SolverReference; browser: SiteCheckBrowser }>;
}
