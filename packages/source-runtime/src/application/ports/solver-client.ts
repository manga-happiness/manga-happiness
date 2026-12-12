import type { SolverIdentityResult } from '../../domain/models/identity/solver-identity-result.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import type { SolverRequest } from '../../domain/models/solver/solver-request.js';

export interface SolverClient {
  solve(session: RuntimeSession, request: SolverRequest): Promise<SolverIdentityResult>;
}
