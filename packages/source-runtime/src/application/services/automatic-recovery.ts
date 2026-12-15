import { SourceError, systemClock } from '@manga-happiness/extractor-sdk';
import type { Clock } from '@manga-happiness/extractor-sdk';
import type { AutomaticRecoveryResult } from '../models/automatic-recovery-result.js';
import type { SolverClient } from '../ports/solver-client.js';
import { IdentityService } from './identity-service.js';
import { SolverQueue } from '../../domain/models/solver/solver-queue.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import type { SolverRequest } from '../../domain/models/solver/solver-request.js';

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

  async tryOnce(session: RuntimeSession, request: SolverRequest): Promise<AutomaticRecoveryResult> {
    const key = `${session.id}:${request.interventionId}`;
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

        if (!applied.applied) {
          await session.setStatus('WAITING_FOR_BROWSER');

          return {
            state: 'INTERVENTION_REQUIRED',
            reason: applied.reason ?? 'INCOMPATIBLE_SOLUTION',
          };
        }

        await session.setStatus('VALIDATING');

        return { state: 'VALIDATION_REQUIRED', ...(solution.challenge !== undefined ? { challenge: solution.challenge } : {}) };
      } catch (error) {
        if (request.signal?.aborted) {
          await session.setStatus('CANCELLED');

          throw request.signal.reason;
        }

        await session.setStatus('WAITING_FOR_BROWSER');

        return {
          state: 'INTERVENTION_REQUIRED',
          reason: error instanceof SourceError ? error.code : 'SOLVER_UNAVAILABLE',
        };
      } finally {
        release?.();
      }
    })();

    this.attempts.set(key, { result, expiresAt: this.clock.now() + 5 * 60 * 1000 });

    return result;
  }
}
