import { randomUUID } from 'node:crypto';
import { SourceError, systemClock } from '@manga-happiness/extractor-sdk';
import type { Clock, SessionIdentity } from '@manga-happiness/extractor-sdk';
import { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import { sessionScopeKey } from '../../domain/services/sessions.js';
import type { SessionScope } from '../../domain/models/session/session-scope.js';
import type { SessionStore } from '../stores/session-store.js';

export class SessionManager {
  private sessions = new Map<string, RuntimeSession>();
  private opening = new Map<string, Promise<RuntimeSession>>();

  constructor(
    readonly store: SessionStore,
    private clock: Clock = systemClock,
  ) {}

  async open(
    scope: SessionScope,
    options: { id?: string; identity?: SessionIdentity; managedNetwork?: { proxy?: string }; managedUserAgent?: string } = {},
  ): Promise<RuntimeSession> {
    if (!scope.sourceId || !scope.accountId || !scope.networkKey) {
      throw new SourceError('INVALID_RESPONSE', 'Session scope requires source, account and network key');
    }

    if (!/^[A-Za-z0-9_.:-]{1,128}$/.test(scope.networkKey)) {
      throw new SourceError('IDENTITY_CONFLICT', 'Network scope must use an opaque label');
    }

    const scopeKey = sessionScopeKey(scope);
    const pending = this.opening.get(scopeKey);

    if (pending) {
      const session = await pending;

      this.assertIdentity(session, options);

      return session;
    }

    const opening = (async () => {
      const stored = options.id
        ? await this.store.read(options.id)
        : (await this.store.list())
            .filter((record) =>
              options.managedNetwork
                ? record.scope.sourceId === scope.sourceId && record.scope.accountId === scope.accountId
                : sessionScopeKey(record.scope) === scopeKey,
            )
            .sort((left, right) => right.updatedAt - left.updatedAt)[0];

      if (options.id && !stored && !this.sessions.has(options.id)) {
        throw new SourceError('INVALID_RESPONSE', 'Unknown session identifier');
      }

      const loaded = options.id
        ? this.sessions.get(options.id)
        : [...this.sessions.values()].find((session) => sessionScopeKey(session.scope) === scopeKey);

      if (loaded) {
        this.assertIdentity(loaded, options);

        return loaded;
      }

      if (stored && !options.managedNetwork && sessionScopeKey(stored.scope) !== scopeKey) {
        throw new SourceError('IDENTITY_CONFLICT', 'Session belongs to another source/account/network scope');
      }

      const session = new RuntimeSession(
        stored?.id ?? randomUUID(),
        structuredClone(scope),
        this.store,
        options.identity,
        stored,
        this.clock,
        options.managedNetwork,
        options.managedUserAgent,
      );

      this.assertIdentity(session, options);
      await session.persist();
      this.sessions.set(session.id, session);

      return session;
    })();

    this.opening.set(scopeKey, opening);

    try {
      return await opening;
    } finally {
      if (this.opening.get(scopeKey) === opening) {
        this.opening.delete(scopeKey);
      }
    }
  }

  private assertIdentity(session: RuntimeSession, options: { id?: string; identity?: SessionIdentity }): void {
    if (options.id && session.id !== options.id) {
      throw new SourceError('IDENTITY_CONFLICT', 'Session scope is already associated with another identifier');
    }

    if (
      options.identity &&
      (session.identity.userAgent !== options.identity.userAgent ||
        session.identity.proxy !== options.identity.proxy ||
        session.identity.policy !== options.identity.policy)
    ) {
      throw new SourceError('IDENTITY_CONFLICT', 'Existing session identity requires an explicit update');
    }
  }
}
