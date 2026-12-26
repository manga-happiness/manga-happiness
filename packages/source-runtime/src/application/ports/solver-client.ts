import type { SolverIdentityResult } from '../../domain/models/identity/solver-identity-result.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import type { SolverPage } from '../../domain/models/solver/solver-page.js';
import type { SolverPageRequest } from '../../domain/models/solver/solver-page-request.js';
import type { SolverRequest } from '../../domain/models/solver/solver-request.js';

export interface SolverClient {
  /**
   * Asks the first solver in order that `request.exclude` does not name. Fails with a `SolverAttemptError` that names
   * the solver, or none when the list has no other.
   */
  solve(session: RuntimeSession, request: SolverRequest): Promise<SolverIdentityResult>;
  /** Requests a page through one of the solvers. A client without it never delivers pages. */
  deliver?(session: RuntimeSession, request: SolverPageRequest): Promise<SolverPage>;
}
