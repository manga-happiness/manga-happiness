import type { SolverReference } from './solver-reference.js';

/**
 * A solver of the list did not answer with a solution or a page. [solver] is the one that failed; without it the
 * list has none left to try, or no longer has the one asked for.
 */
export class SolverAttemptError extends Error {
  constructor(
    readonly solver: SolverReference | undefined,
    cause?: unknown,
  ) {
    super(solver ? 'The challenge solver failed' : 'No challenge solver is left to try', { cause });
    this.name = 'SolverAttemptError';
  }
}
