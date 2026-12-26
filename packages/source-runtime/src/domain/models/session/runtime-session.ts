import { DEFAULT_USER_AGENT, MemorySession, systemClock } from '@manga-happiness/extractor-sdk';
import type { Clock, SessionCookieInput, SessionIdentity } from '@manga-happiness/extractor-sdk';
import type { AddressFamily } from './address-family.js';
import type { SessionScope } from './session-scope.js';
import type { SessionStatus } from './session-status.js';
import type { SessionWriter } from './session-writer.js';
import type { StoredSession } from './stored-session.js';
import type { UserAgentOrigin } from './user-agent-origin.js';

/** The User-Agent sessions had before they shared one with the challenge solver; a stored one follows the shared User-Agent. */
const RETIRED_DEFAULT_USER_AGENT = 'MangaHappiness/0.1';

export class RuntimeSession extends MemorySession {
  status: SessionStatus;
  /**
   * The IP family direct requests prefer, once a site accepted the session's challenge cookies only from it. The
   * system chooses while it is undefined.
   */
  addressFamily: AddressFamily | undefined;
  /** While the User-Agent is that of a solver's solution, the one to return to. */
  private replacedUserAgent: string | undefined;
  /** How many generations only a solution started or ended. */
  private solutionGenerations = 0;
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
     * The User-Agent the host shares with its challenge browser. A session follows it unless it has a User-Agent of
     * its own (policy `fixed`) or uses the solution of a solver, whose cookies only work with the solver's.
     */
    managedUserAgent?: string,
  ) {
    const restoredIdentity = restored?.state.identity;
    const retired = restoredIdentity?.userAgent === RETIRED_DEFAULT_USER_AGENT;
    const networkChanged =
      managedNetwork && restored && (restored.scope.networkKey !== scope.networkKey || restoredIdentity?.proxy !== undefined);
    const stored = retired ? undefined : restoredIdentity;
    const base = stored ?? identity ?? { userAgent: DEFAULT_USER_AGENT, policy: 'allow-joint-update' };
    const replaced = stored && base.policy !== 'fixed' ? restored?.replacedUserAgent : undefined;
    // A solution was obtained through the route it was asked by: another one starts from the shared User-Agent.
    const solved = replaced !== undefined && !networkChanged;
    const shared = managedUserAgent ?? replaced;
    const selected: SessionIdentity =
      shared && !solved && base.policy !== 'fixed' ? { ...base, userAgent: shared, policy: 'allow-joint-update' } : base;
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

    this.replacedUserAgent = solved && shared !== selected.userAgent ? shared : undefined;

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

  get userAgentOrigin(): UserAgentOrigin {
    return this.ownUserAgent ? 'OWN' : this.replacedUserAgent === undefined ? 'SHARED' : 'SOLVER';
  }

  /**
   * The User-Agent of the session without a solver's solution, which its browsers present. Never a solver's, whose
   * engine may be another: a Chromium that claims to be a Firefox fails the verification it is opened for.
   */
  get baseUserAgent(): string {
    return this.replacedUserAgent ?? this.identity.userAgent;
  }

  /**
   * The generation without the changes solutions made. Work of the source goes on through those, repeated by the
   * recovery that made them; only a change of this one means that someone configured the session meanwhile.
   */
  get configuredGeneration(): number {
    return this.generation - this.solutionGenerations;
  }

  /** Any identity but a solver's is the source's own or the shared one again. */
  override async installConfiguration(
    identity: SessionIdentity,
    cookies: SessionCookieInput[],
    options: { preserveCookies: boolean; advanceGeneration: boolean },
  ): Promise<void> {
    if (identity.policy === 'fixed' || identity.userAgent !== this.identity.userAgent) {
      this.replacedUserAgent = undefined;
    }

    await super.installConfiguration(identity, cookies, options);
  }

  /** Takes the User-Agent and cookies of a solver's solution, and keeps the User-Agent to return to. */
  async adoptSolution(userAgent: string, cookies: SessionCookieInput[]): Promise<void> {
    const changed = userAgent !== this.identity.userAgent;
    const base = this.baseUserAgent;

    this.replacedUserAgent = userAgent === base ? undefined : base;
    await this.installSolution(userAgent, cookies, { preserveCookies: !changed, advanceGeneration: changed });
  }

  /**
   * Leaves the solution of a solver: back to the User-Agent it replaced, without the cookies [bound] to the solver's and
   * with every other one. False when the session uses none.
   */
  async leaveSolution(bound: (name: string) => boolean): Promise<boolean> {
    const userAgent = this.replacedUserAgent;

    if (userAgent === undefined) {
      return false;
    }

    for (const cookie of await this.jar.store.getAllCookies()) {
      if (cookie.domain && cookie.path && bound(cookie.key)) {
        await this.jar.store.removeCookie(cookie.domain, cookie.path, cookie.key);
      }
    }

    this.replacedUserAgent = undefined;
    await this.installSolution(userAgent, [], { preserveCookies: true, advanceGeneration: true });

    return true;
  }

  private async installSolution(
    userAgent: string,
    cookies: SessionCookieInput[],
    options: { preserveCookies: boolean; advanceGeneration: boolean },
  ): Promise<void> {
    const generation = this.generation;
    const installed = super.installConfiguration({ ...this.identity, userAgent }, cookies, options);

    // The generation changes before anything waits, so nobody sees one count without the other.
    this.solutionGenerations += this.generation - generation;
    await installed;
  }

  /** The host shares another User-Agent now: a session with a solver's keeps it and returns to the new one. */
  async rebase(userAgent: string): Promise<void> {
    if (this.replacedUserAgent !== undefined) {
      this.replacedUserAgent = userAgent;
      await this.persist();
    }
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
      ...(this.replacedUserAgent !== undefined ? { replacedUserAgent: this.replacedUserAgent } : {}),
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
    userAgentOrigin: UserAgentOrigin;
  } {
    return {
      id: this.id,
      scope: structuredClone(this.scope),
      generation: this.generation,
      revision: this.revision,
      status: this.status,
      ownUserAgent: this.ownUserAgent,
      userAgentOrigin: this.userAgentOrigin,
    };
  }
}
