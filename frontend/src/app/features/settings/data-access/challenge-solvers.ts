import { RUNNER_LIMITS, type ChallengeSolver } from '../../../core/api/runner.models.js';

/** One solver being edited; [key] identifies its row, saved or not. */
export interface ChallengeSolverDraft extends ChallengeSolver {
  key: string;
}

export const solverDrafts = (solvers: readonly ChallengeSolver[]): ChallengeSolverDraft[] =>
  solvers.map((solver, index) => ({ ...solver, key: solver.id ?? `solver-${index}` }));

/** The solvers to save, in the order shown. */
export const solversToSave = (drafts: readonly ChallengeSolverDraft[]): ChallengeSolver[] =>
  drafts.map(({ id, name, url, enabled, timeoutSeconds }) => ({ id, name: name.trim(), url: url.trim(), enabled, timeoutSeconds }));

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

  for (const [index, { name, url, timeoutSeconds }] of solvers.entries()) {
    const server = serverOf(url);
    const error = !name
      ? 'INVALID_SOLVER_NAME'
      : !server
        ? 'INVALID_SOLVER_URL'
        : !Number.isInteger(timeoutSeconds) || timeoutSeconds < min || timeoutSeconds > max
          ? 'INVALID_SOLVER_TIMEOUT'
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
