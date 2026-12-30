import type { SolverIdentityResult } from '../../domain/models/identity/solver-identity-result.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import { SolverAttemptError } from '../../domain/models/solver/solver-attempt-error.js';
import type { SolverPage } from '../../domain/models/solver/solver-page.js';
import type { SolverPageRequest } from '../../domain/models/solver/solver-page-request.js';
import type { SolverReference } from '../../domain/models/solver/solver-reference.js';
import type { SolverRequest } from '../../domain/models/solver/solver-request.js';
import type { SolverClient } from '../../application/ports/solver-client.js';
import type { FlareSolverrClient } from './flare-solverr-client.js';

/** A solver of a standalone tool; one with [pages] off only solves challenges. */
interface ChainedSolver {
  solver: SolverReference;
  client: FlareSolverrClient;
  pages?: boolean;
}

/** The solvers of a standalone tool, in the order they are tried. In the application the backend owns this list. */
export class SolverChain implements SolverClient {
  constructor(private readonly solvers: readonly ChainedSolver[]) {}

  async solve(session: RuntimeSession, request: SolverRequest): Promise<SolverIdentityResult> {
    const left = this.solvers.filter(({ solver }) => !request.exclude?.includes(solver.id));
    const next = left[0];

    if (!next) {
      throw new SolverAttemptError(undefined);
    }

    try {
      const solution = await next.client.solve(session, {
        ...request,
        // Whoever waits on screen shares what is left of the deadline among the solvers still to try.
        ...(request.timeoutMs !== undefined ? { timeoutMs: Math.max(1, Math.floor(request.timeoutMs / left.length)) } : {}),
      });

      return { ...solution, solver: next.solver };
    } catch (error) {
      request.signal?.throwIfAborted();

      throw new SolverAttemptError(next.solver, error);
    }
  }

  async deliver(session: RuntimeSession, request: SolverPageRequest): Promise<SolverPage> {
    const entry = this.solvers.find(({ solver, pages }) => solver.id === request.solver && pages !== false);

    if (!entry) {
      throw new SolverAttemptError(undefined);
    }

    try {
      return await entry.client.page(session, request, request.signal ? { signal: request.signal } : {});
    } catch (error) {
      request.signal?.throwIfAborted();

      throw new SolverAttemptError(entry.solver, error);
    }
  }
}
