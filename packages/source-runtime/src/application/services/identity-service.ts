import { SourceError } from '@manga-happiness/extractor-sdk';
import type { SessionIdentity } from '@manga-happiness/extractor-sdk';
import type { IdentityUpdate } from '../../domain/models/identity/identity-update.js';
import type { SolverIdentityResult } from '../../domain/models/identity/solver-identity-result.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import type { BrowserIdentityBinding } from '../ports/browser-identity-binding.js';
import { isClearanceCookie } from '../../domain/services/solver-cookies.js';

export class IdentityService {
  private updates = new Map<string, Promise<unknown>>();

  constructor(private browser?: BrowserIdentityBinding) {}

  private async serialize<T>(id: string, operation: () => Promise<T>): Promise<T> {
    const previous = this.updates.get(id) ?? Promise.resolve();
    const next = previous.catch(() => {}).then(operation);

    this.updates.set(id, next);

    try {
      return await next;
    } finally {
      if (this.updates.get(id) === next) {
        this.updates.delete(id);
      }
    }
  }

  async update(session: RuntimeSession, command: IdentityUpdate): Promise<void> {
    return this.serialize(session.id, async () => {
      if (command.expectedGeneration !== session.generation) {
        throw new SourceError('STALE_SESSION', 'Identity update generation does not match');
      }

      const current = session.identity;
      const identity: SessionIdentity = {
        userAgent: command.userAgent ?? current.userAgent,
        policy: command.policy ?? current.policy,
      };
      const proxy = command.proxy === undefined ? current.proxy : command.proxy;

      if (proxy) {
        identity.proxy = proxy;
      }

      const changed = identity.userAgent !== current.userAgent || identity.proxy !== current.proxy;
      const preserveCookies = !changed && command.replaceCookies !== true;

      session.validateConfiguration(identity, command.cookies ?? [], preserveCookies);
      await this.browser?.invalidate(session.id);

      if (command.expectedGeneration !== session.generation) {
        throw new SourceError('STALE_SESSION', 'Identity changed while invalidating browser');
      }

      session.status = 'UNVALIDATED';
      await session.installConfiguration(identity, command.cookies ?? [], {
        preserveCookies,
        advanceGeneration: true,
      });
    });
  }

  async applySolverResult(session: RuntimeSession, result: SolverIdentityResult): Promise<{ applied: boolean; reason?: string }> {
    return this.serialize(session.id, async () => {
      if (result.generation !== session.generation) {
        throw new SourceError('STALE_SESSION', 'Solver result belongs to an old identity');
      }

      const current = session.identity;

      if (result.proxy !== current.proxy || result.networkKey !== session.scope.networkKey) {
        return { applied: false, reason: 'NETWORK_IDENTITY_MISMATCH' };
      }

      if (result.userAgent !== current.userAgent && current.policy === 'fixed') {
        return { applied: false, reason: 'USER_AGENT_MISMATCH' };
      }

      const changed = result.userAgent !== current.userAgent;

      session.validateConfiguration({ ...current, userAgent: result.userAgent }, result.cookies, !changed);

      if (changed) {
        await this.browser?.invalidate(session.id);
      }

      if (result.generation !== session.generation) {
        throw new SourceError('STALE_SESSION', 'Identity changed while applying solver result');
      }

      await session.adoptSolution(result.userAgent, result.cookies);

      return { applied: true };
    });
  }

  /** Returns a session that uses a solver's solution to the User-Agent of its browser; nothing changes for others. */
  async leaveSolution(session: RuntimeSession): Promise<void> {
    return this.serialize(session.id, async () => {
      if (session.userAgentOrigin === 'SOLVER') {
        await this.browser?.invalidate(session.id);
        await session.leaveSolution(isClearanceCookie);
      }
    });
  }
}
