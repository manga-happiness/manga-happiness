import { SourceError, systemClock } from '@manga-happiness/extractor-sdk';
import type { Clock, SessionCookieInput } from '@manga-happiness/extractor-sdk';
import type { AutomaticRecoveryResult } from '../models/automatic-recovery-result.js';
import type { SolverClient } from '../ports/solver-client.js';
import { IdentityService } from './identity-service.js';
import { SolverQueue } from '../../domain/models/solver/solver-queue.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import type { SolverRequest } from '../../domain/models/solver/solver-request.js';
import type { SolverPage } from '../../domain/models/solver/solver-page.js';
import type { SolverPageRequest } from '../../domain/models/solver/solver-page-request.js';
import { SolverAttemptError } from '../../domain/models/solver/solver-attempt-error.js';

export class AutomaticRecovery {
  private attempts = new Map<string, { expiresAt: number; result: Promise<AutomaticRecoveryResult> }>();

  constructor(
    private solver?: SolverClient,
    private identities = new IdentityService(),
    private clock: Clock = systemClock,
    private queue = new SolverQueue(),
  ) {}

  canAttempt(session: RuntimeSession): boolean {
    return this.solver !== undefined && session.identity.policy !== 'fixed';
  }

  /** Whether a solver can request pages for a source. */
  get delivers(): boolean {
    return this.solver?.deliver !== undefined;
  }

  /** Requests a page through a solver, in the same queue as the resolutions. */
  async deliver(session: RuntimeSession, request: SolverPageRequest): Promise<SolverPage> {
    if (!this.solver?.deliver) {
      throw new SolverAttemptError(undefined);
    }

    const release = await this.queue.acquire({
      priority: () => request.priority,
      ...(request.signal ? { signal: request.signal } : {}),
    });

    try {
      return await this.solver.deliver(session, request);
    } finally {
      release();
    }
  }

  /** Leaves the identity of a solver's solution, which the site refused or a browser cannot present. */
  async leaveSolution(session: RuntimeSession): Promise<void> {
    await this.identities.leaveSolution(session);
  }

  /**
   * Gives [session] the User-Agent and cookies of a solver's browser that passed a check of the site, together, as those
   * of a solution. Fails when someone configured the session meanwhile or its identity refuses them.
   */
  async adoptCheck(session: RuntimeSession, browser: { userAgent: string; cookies: SessionCookieInput[] }): Promise<void> {
    const { proxy } = session.identity;
    const { applied, reason } = await this.identities.applySolverResult(session, {
      generation: session.generation,
      ...browser,
      networkKey: session.scope.networkKey,
      ...(proxy ? { proxy } : {}),
    });

    if (!applied) {
      throw new SourceError('IDENTITY_CONFLICT', 'The session cannot use the identity of the solver', {
        reason: reason ?? 'INCOMPATIBLE_SOLUTION',
      });
    }
  }

  /** One attempt per verification and solver: the first solver in order that `request.exclude` does not name. */
  async tryOnce(session: RuntimeSession, request: SolverRequest): Promise<AutomaticRecoveryResult> {
    const key = [session.id, request.interventionId, ...(request.exclude ?? [])].join(':');
    const prior = this.attempts.get(key);

    if (prior) {
      return prior.result;
    }

    for (const [id, attempt] of this.attempts) {
      if (attempt.expiresAt < this.clock.now()) {
        this.attempts.delete(id);
      }
    }

    if (this.attempts.size >= 500) {
      return { state: 'INTERVENTION_REQUIRED', reason: 'AUTOMATIC_RECOVERY_CAPACITY' };
    }

    const result = (async (): Promise<AutomaticRecoveryResult> => {
      // The solver only answers with its own User-Agent, whose cookies never work with another one.
      if (session.identity.policy === 'fixed') {
        await session.setStatus('WAITING_FOR_BROWSER');

        return { state: 'INTERVENTION_REQUIRED', reason: 'OWN_USER_AGENT' };
      }

      if (!this.solver) {
        await session.setStatus('WAITING_FOR_BROWSER');

        return { state: 'INTERVENTION_REQUIRED', reason: 'SOLVER_DISABLED' };
      }

      await session.setStatus('AUTO_SOLVING');
      let release: (() => void) | undefined;

      try {
        release = await this.queue.acquire({
          priority: request.priority ?? (() => 'interactive'),
          ...(request.signal ? { signal: request.signal } : {}),
        });
        request.signal?.throwIfAborted();
        const remaining = request.remainingMs?.();
        const solution = await this.solver.solve(session, {
          ...request,
          ...(remaining !== undefined ? { timeoutMs: remaining } : {}),
        });
        const applied = await this.identities.applySolverResult(session, solution);
        const solver = solution.solver ? { solver: solution.solver } : {};

        if (!applied.applied) {
          await session.setStatus('WAITING_FOR_BROWSER');

          return {
            state: 'INTERVENTION_REQUIRED',
            reason: applied.reason ?? 'INCOMPATIBLE_SOLUTION',
            ...solver,
          };
        }

        await session.setStatus('VALIDATING');

        return { state: 'VALIDATION_REQUIRED', ...(solution.challenge !== undefined ? { challenge: solution.challenge } : {}), ...solver };
      } catch (thrown) {
        if (request.signal?.aborted) {
          await session.setStatus('CANCELLED');

          throw request.signal.reason;
        }

        await session.setStatus('WAITING_FOR_BROWSER');
        const attempt = thrown instanceof SolverAttemptError ? thrown : undefined;
        const error = attempt ? attempt.cause : thrown;

        return {
          state: 'INTERVENTION_REQUIRED',
          reason: error instanceof SourceError ? error.code : 'SOLVER_UNAVAILABLE',
          ...(attempt?.solver ? { solver: attempt.solver } : {}),
        };
      } finally {
        release?.();
      }
    })();

    this.attempts.set(key, { result, expiresAt: this.clock.now() + 5 * 60 * 1000 });

    return result;
  }
}
