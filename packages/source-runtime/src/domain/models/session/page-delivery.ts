import type { SolverReference } from '../solver/solver-reference.js';

interface DeliveryWindow {
  /** The solvers that opened the site, in order; the first one left delivers its pages. */
  solvers: SolverReference[];
  until: number;
  generation: number;
  challenged: boolean;
}

/** How long a solver delivers the pages of a site that refuses the server before the solvers are tried again. */
const WINDOW_MS = 20 * 60 * 1000;

/**
 * Which sites of a session refused the server with the solution of every solver, and the solver that delivers
 * their pages meanwhile. Each site (origin) has its own window, which ends with the identity that saw the refusal
 * and whenever the source is no longer [allowed] to receive pages. Only in memory: a restarted runner tries the
 * solvers again.
 */
export class PageDelivery {
  private windows = new Map<string, DeliveryWindow>();
  private suspended = new Map<string, number>();
  /** Pages being requested now. */
  pending = 0;

  constructor(
    private readonly session: { readonly generation: number },
    private readonly isAllowed: () => boolean,
    private readonly now: () => number,
  ) {}

  get allowed(): boolean {
    return this.isAllowed();
  }

  /** The solver that delivers the pages of [origin] now. */
  solver(origin: string): SolverReference | undefined {
    return this.suspended.get(origin) ? undefined : this.window(origin)?.solvers[0];
  }

  /** Whether every solver was already refused by [origin], and whether any of them met a challenge there. */
  refused(origin: string): { challenged: boolean } | undefined {
    const window = this.window(origin);

    return window && { challenged: window.challenged };
  }

  start(origin: string, solvers: readonly SolverReference[], challenged: boolean): void {
    this.windows.set(origin, { solvers: [...solvers], challenged, generation: this.session.generation, until: this.now() + WINDOW_MS });
  }

  /** [solver] left the list or is not used for pages: the next one that opened [origin] delivers them, if any. */
  withdraw(origin: string, solver: string): void {
    const window = this.window(origin);

    if (window) {
      window.solvers = window.solvers.filter(({ id }) => id !== solver);

      if (!window.solvers.length) {
        this.windows.delete(origin);
      }
    }
  }

  /** Ends the delivery of [origin], or of every site without it. */
  end(origin?: string): void {
    if (origin === undefined) {
      this.windows.clear();
    } else {
      this.windows.delete(origin);
    }
  }

  /** Asks no page of [origin] until the returned function runs, while a person solves what the solver could not. */
  suspend(origin: string): () => void {
    this.suspended.set(origin, (this.suspended.get(origin) ?? 0) + 1);

    return () => {
      const left = this.suspended.get(origin)! - 1;

      if (left) {
        this.suspended.set(origin, left);
      } else {
        this.suspended.delete(origin);
      }
    };
  }

  /** The delivery to show for the source: the one that lasts longest. */
  current(): { solver: SolverReference; until: number } | undefined {
    const live = [...this.windows.keys()].flatMap((origin) => this.window(origin) ?? []).sort((left, right) => right.until - left.until);

    return live[0] && { solver: live[0].solvers[0]!, until: live[0].until };
  }

  private window(origin: string): DeliveryWindow | undefined {
    const window = this.windows.get(origin);

    if (!window) {
      return undefined;
    }

    if (window.until <= this.now() || window.generation !== this.session.generation || !this.isAllowed()) {
      this.windows.delete(origin);

      return undefined;
    }

    return window;
  }
}
