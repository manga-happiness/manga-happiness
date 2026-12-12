import { MemorySession, systemClock } from '@manga-happiness/extractor-sdk';
import type { Clock, SessionIdentity } from '@manga-happiness/extractor-sdk';
import type { SessionScope } from './session-scope.js';
import type { SessionStatus } from './session-status.js';
import type { SessionWriter } from './session-writer.js';
import type { StoredSession } from './stored-session.js';

export class RuntimeSession extends MemorySession {
  status: SessionStatus;
  private pending: Promise<void> = Promise.resolve();

  constructor(
    readonly id: string,
    readonly scope: SessionScope,
    private store: SessionWriter,
    identity?: SessionIdentity,
    restored?: StoredSession,
    private clock: Clock = systemClock,
    private readonly managedNetwork?: { proxy?: string },
  ) {
    const restoredIdentity = restored?.state.identity;
    const networkChanged =
      managedNetwork && restored && (restored.scope.networkKey !== scope.networkKey || restoredIdentity?.proxy !== undefined);
    const selected = restoredIdentity ?? identity ?? { userAgent: 'MangaHappiness/0.1', policy: 'fixed' };
    const effectiveIdentity: SessionIdentity = managedNetwork
      ? {
          userAgent: selected.userAgent,
          policy: selected.policy,
          ...(managedNetwork.proxy ? { proxy: managedNetwork.proxy } : {}),
        }
      : selected;

    super(effectiveIdentity, restored && !networkChanged ? { ...restored.state, identity: effectiveIdentity } : undefined);

    if (networkChanged) this.generation = restored.state.generation + 1;
    // A restarted process has no proof that its stored cookies still grant access.
    this.status =
      restored && !networkChanged && ['AUTO_SOLVING', 'VALIDATING', 'WAITING_FOR_BROWSER', 'WAITING_FOR_HUMAN'].includes(restored.status)
        ? 'BROWSER_LOST'
        : 'UNVALIDATED';
  }

  snapshot(): StoredSession {
    const state = this.serialize();

    if (this.managedNetwork) delete state.identity.proxy;

    return {
      version: 1,
      id: this.id,
      scope: structuredClone(this.scope),
      state,
      status: this.status,
      updatedAt: this.clock.now(),
    };
  }

  protected override async changed(): Promise<void> {
    await this.persist();
  }

  async persist(): Promise<void> {
    const snapshot = this.snapshot();
    const next = this.pending.catch(() => {}).then(() => this.store.write(snapshot));

    this.pending = next;
    await next;
  }

  async setStatus(status: SessionStatus): Promise<void> {
    this.status = status;
    await this.persist();
  }

  publicSnapshot(): {
    id: string;
    scope: SessionScope;
    generation: number;
    revision: number;
    status: SessionStatus;
  } {
    return {
      id: this.id,
      scope: structuredClone(this.scope),
      generation: this.generation,
      revision: this.revision,
      status: this.status,
    };
  }
}
