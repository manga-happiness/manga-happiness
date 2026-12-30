import { SourceError } from '@manga-happiness/extractor-sdk';
import type { SiteCheckOpening } from '../../application/models/site-check-opening.js';
import type { SiteCheckBrowser } from '../../application/ports/site-check-browser.js';
import type { SiteCheckBrowsers } from '../../application/ports/site-check-browsers.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import { SolverAttemptError } from '../../domain/models/solver/solver-attempt-error.js';
import type { SolverQueue } from '../../domain/models/solver/solver-queue.js';
import type { SolverReference } from '../../domain/models/solver/solver-reference.js';
import type { TrawlClient } from './trawl-client.js';

/** A trawl a standalone tool uses for the checks of a site, and the longest one of its browsers stays open. */
interface SiteCheckSolver {
  solver: SolverReference;
  client: Pick<TrawlClient, 'open'>;
  timeoutMs: number;
}

/**
 * The browsers of a standalone tool for the checks of a site, in the order they are tried. A browser holds a slot of the
 * [queue] until it closes. In the application the backend owns this list and its queue.
 */
export class SiteCheckChain implements SiteCheckBrowsers {
  constructor(
    private readonly solvers: readonly SiteCheckSolver[],
    private readonly queue: SolverQueue,
    private readonly now: () => number = Date.now,
  ) {}

  get available(): boolean {
    return this.solvers.length > 0;
  }

  async open(
    session: RuntimeSession,
    opening: SiteCheckOpening,
    signal: AbortSignal,
  ): Promise<{ solver: SolverReference; browser: SiteCheckBrowser }> {
    const left = this.solvers.filter(({ solver }) => !opening.exclude.includes(solver.id));
    const next = left[0];

    if (!next) {
      throw new SolverAttemptError(undefined);
    }

    const release = await this.queue.acquire({ priority: () => opening.wait.wait, signal });
    let opened = false;

    try {
      const { deadline } = opening.wait;
      // Whoever waits on screen shares what is left of the deadline among the solvers still to try.
      const share =
        opening.wait.wait === 'interactive' && deadline !== undefined ? Math.floor((deadline - this.now()) / left.length) : Infinity;

      if (share < 1) {
        throw new SourceError('CHALLENGE_SOLVER_TIMEOUT', 'No time is left for the check of the site');
      }

      const browser = await next.client
        .open(session, { url: opening.url, timeoutMs: Math.min(opening.timeoutMs, next.timeoutMs, share), signal })
        .catch((error: unknown) => {
          signal.throwIfAborted();

          throw new SolverAttemptError(next.solver, error);
        });

      opened = true;

      return {
        solver: next.solver,
        browser: {
          userAgent: browser.userAgent,
          page: browser.page,
          cookies: () => browser.cookies(),
          onLost: (listener) => browser.onLost(listener),
          close: () => browser.close().finally(release),
        },
      };
    } finally {
      if (!opened) {
        release();
      }
    }
  }
}
