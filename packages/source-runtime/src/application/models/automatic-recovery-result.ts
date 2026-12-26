import type { SolverReference } from '../../domain/models/solver/solver-reference.js';

/**
 * `challenge`: whether the solver met a challenge; `false` means it saw the site without one. `solver` is the one
 * that answered or failed; without it no other is left to try.
 */
export type AutomaticRecoveryResult =
  | { state: 'VALIDATION_REQUIRED'; challenge?: boolean; solver?: SolverReference }
  | { state: 'INTERVENTION_REQUIRED'; reason: string; solver?: SolverReference };
