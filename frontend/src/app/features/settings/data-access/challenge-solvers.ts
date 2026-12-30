import {
  RUNNER_LIMITS,
  SOLVER_SCOPES,
  type ChallengeSolver,
  type SolverScope,
  type SolverService,
} from '../../../core/api/runner.models.js';

/** One solver being edited; [key] identifies its row, saved or not. */
export interface ChallengeSolverDraft extends ChallengeSolver {
  key: string;
}

export const solverDrafts = (solvers: readonly ChallengeSolver[]): ChallengeSolverDraft[] =>
  solvers.map((solver, index) => ({ ...solver, key: solver.id ?? `solver-${index}` }));

/** The solvers to save, in the order shown. */
export const solversToSave = (drafts: readonly ChallengeSolverDraft[]): ChallengeSolver[] =>
  drafts.map(({ id, name, url, enabled, timeoutSeconds, service, scopes }) => ({
    id,
    name: name.trim(),
    url: url.trim(),
    enabled,
    timeoutSeconds,
    service,
    scopes,
  }));

/** What changes with the type of a solver: it gains or loses the checks of a site, and keeps the uses both types have. */
export const withService = ({ scopes }: ChallengeSolver, service: SolverService): Pick<ChallengeSolver, 'service' | 'scopes'> => ({
  service,
  scopes: SOLVER_SCOPES[service].filter((scope) => scope === 'SITE_CHECKS' || scopes.includes(scope)),
});

/** The uses of a solver with [scope] turned on or off. Its pages come from whoever solved the challenge, so they go with it. */
export const withScope = ({ service, scopes }: ChallengeSolver, scope: SolverScope, used: boolean): SolverScope[] =>
  SOLVER_SCOPES[service].filter((one) => {
    if (one === scope) return used;

    return scopes.includes(one) && !(one === 'PAGES' && scope === 'CHALLENGES' && !used);
  });

const validScopes = ({ service, scopes }: ChallengeSolver): boolean =>
  scopes.length > 0 &&
  scopes.every((scope) => SOLVER_SCOPES[service].includes(scope)) &&
  (scopes.includes('CHALLENGES') || !scopes.includes('PAGES'));

/** Scheme, host and port: the server refuses two entries that reach the same solver. */
function serverOf(url: string): string | null {
  if (!/^https?:\/\/[^\s/@]+/i.test(url) || !URL.canParse(url)) {
    return null;
  }

  const { protocol, host, username, password, hash } = new URL(url);

  return username || password || hash ? null : `${protocol}//${host}`;
}

/** The first refused entry with its translated reason, as the server would refuse it, or null. */
export function refusedSolver(solvers: readonly ChallengeSolver[]): { index: number; error: string } | null {
  const names = new Set<string>();
  const servers = new Set<string>();
  const { min, max } = RUNNER_LIMITS.solverTimeoutSeconds;

  for (const [index, solver] of solvers.entries()) {
    const { name, url, timeoutSeconds } = solver;
    const server = serverOf(url);
    const error = !name
      ? 'INVALID_SOLVER_NAME'
      : !server
        ? 'INVALID_SOLVER_URL'
        : !Number.isInteger(timeoutSeconds) || timeoutSeconds < min || timeoutSeconds > max
          ? 'INVALID_SOLVER_TIMEOUT'
          : !validScopes(solver)
            ? 'INVALID_SOLVER_SCOPE'
            : names.has(name.toLowerCase()) || servers.has(server)
              ? 'DUPLICATE_SOLVER'
              : null;

    if (error) {
      return { index, error: `runner.errors.${error}` };
    }

    names.add(name.toLowerCase());
    servers.add(server!);
  }

  return null;
}
