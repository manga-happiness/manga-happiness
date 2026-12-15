import { DEFAULT_USER_AGENT, MemorySession, systemClock } from '@manga-happiness/extractor-sdk';
import type { Clock, SessionIdentity } from '@manga-happiness/extractor-sdk';
import type { AddressFamily } from './address-family.js';
import type { SessionScope } from './session-scope.js';
import type { SessionStatus } from './session-status.js';
import type { SessionWriter } from './session-writer.js';
import type { StoredSession } from './stored-session.js';

/** The User-Agent sessions had before they shared one with the challenge solver; a stored one follows the shared User-Agent. */
const RETIRED_DEFAULT_USER_AGENT = 'MangaHappiness/0.1';

export class RuntimeSession extends MemorySession {
  status: SessionStatus;
  /**
   * The IP family direct requests prefer, once a site accepted the session's challenge cookies only from it. The
   * system chooses while it is undefined.
   */
  addressFamily: AddressFamily | undefined;
  private pending: Promise<void> = Promise.resolve();

  constructor(
    readonly id: string,
    readonly scope: SessionScope,
    private store: SessionWriter,
    identity?: SessionIdentity,
    restored?: StoredSession,
    private clock: Clock = systemClock,
    private readonly managedNetwork?: { proxy?: string },
    /**
     * The User-Agent the host shares with its challenge solver and browser. A session follows it unless it has a
     * User-Agent of its own (policy `fixed`).
     */
    managedUserAgent?: string,
  ) {
    const restoredIdentity = restored?.state.identity;
    const retired = restoredIdentity?.userAgent === RETIRED_DEFAULT_USER_AGENT;
    const networkChanged =
      managedNetwork && restored && (restored.scope.networkKey !== scope.networkKey || restoredIdentity?.proxy !== undefined);
    const stored = retired ? undefined : restoredIdentity;
    const base = stored ?? identity ?? { userAgent: DEFAULT_USER_AGENT, policy: 'allow-joint-update' };
    const selected: SessionIdentity =
      managedUserAgent && base.policy !== 'fixed' ? { ...base, userAgent: managedUserAgent, policy: 'allow-joint-update' } : base;
    // A challenge cookie only works with the User-Agent it was issued to: another one starts without cookies.
    const userAgentChanged = restoredIdentity !== undefined && restoredIdentity.userAgent !== selected.userAgent;
    const identityChanged = Boolean(networkChanged) || userAgentChanged;
    const effectiveIdentity: SessionIdentity = managedNetwork
      ? {
          userAgent: selected.userAgent,
          policy: selected.policy,
          ...(managedNetwork.proxy ? { proxy: managedNetwork.proxy } : {}),
        }
      : selected;

    super(effectiveIdentity, restored && !identityChanged ? { ...restored.state, identity: effectiveIdentity } : undefined);

    if (restored && identityChanged) this.generation = restored.state.generation + 1;
    // It belongs to the network route, not to the User-Agent: only another route has to learn it again.
    this.addressFamily =
      !networkChanged && (restored?.addressFamily === 4 || restored?.addressFamily === 6) ? restored.addressFamily : undefined;
    // A restarted process has no proof that its stored cookies still grant access.
    this.status =
      restored && !identityChanged && ['AUTO_SOLVING', 'VALIDATING', 'WAITING_FOR_BROWSER', 'WAITING_FOR_HUMAN'].includes(restored.status)
        ? 'BROWSER_LOST'
        : 'UNVALIDATED';
  }

  /** The session uses a User-Agent of its own instead of the shared one, so the automatic solver cannot help it. */
  get ownUserAgent(): boolean {
    return this.identity.policy === 'fixed';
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
      ...(this.addressFamily ? { addressFamily: this.addressFamily } : {}),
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
    ownUserAgent: boolean;
  } {
    return {
      id: this.id,
      scope: structuredClone(this.scope),
      generation: this.generation,
      revision: this.revision,
      status: this.status,
      ownUserAgent: this.ownUserAgent,
    };
  }
}
