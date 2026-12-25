import { createHash } from 'node:crypto';
import { createDefaultContext, DefaultHttpTransport, SourceError } from '@manga-happiness/extractor-sdk';
import type { Clock, HttpTransportOptions, HttpWire, JsonValue, SessionIdentity } from '@manga-happiness/extractor-sdk';
import type { StandaloneContext } from './standalone-context.js';
import type { SessionStore } from '../application/stores/session-store.js';
import { SessionManager } from '../application/services/session-manager.js';
import { PlaywrightBrowserController } from '../infrastructure/browser/playwright-browser-controller.js';
import type { BrowserAdmission } from '../domain/models/browser/browser-admission.js';
import type { BrowserController } from '../application/ports/browser-controller.js';
import type { BrowserIdentityBinding } from '../application/ports/browser-identity-binding.js';
import type { SolverClient } from '../application/ports/solver-client.js';
import type { SolverQueue } from '../domain/models/solver/solver-queue.js';
import type { OperationWait } from '../application/models/operation-wait.js';
import { InMemorySessionStore } from '../infrastructure/sessions/in-memory-session-store.js';
import { IdentityService } from '../application/services/identity-service.js';
import { StandaloneRecovery } from '../application/services/standalone-recovery.js';
import { AutomaticRecovery } from '../application/services/automatic-recovery.js';
import { ChallengeAwareTransport } from '../infrastructure/http/challenge-aware-transport.js';
import { ChromeWire } from '../infrastructure/http/chrome-wire.js';
import { browserLanguage, requestLanguage } from '../domain/services/browser-languages.js';
import { hostAddressFamilies } from '../infrastructure/http/host-address-families.js';
import { loadImpit } from '../infrastructure/http/impit-loader.js';

export const networkKeyForProxy = (proxy?: string): string =>
  proxy ? `proxy:${createHash('sha256').update(proxy).digest('hex').slice(0, 24)}` : 'direct';

/**
 * The Chrome-like network client of source traffic, for standalone tools that build their own transport. It fails
 * with a typed error when impit cannot load; there is no other client.
 */
export async function loadChromeWire(): Promise<HttpWire> {
  return new ChromeWire(await loadImpit());
}

export async function createStandaloneContext(options: {
  sourceId: string;
  /** The language of the source, which both its requests and its browsers ask sites for. */
  language?: string;
  accountId?: string;
  networkKey?: string;
  sessionId?: string;
  identity?: SessionIdentity;
  managedNetwork?: { proxy?: string };
  /**
   * The User-Agent the host shares with its challenge solver and browser; the session follows it unless it has
   * one of its own.
   */
  managedUserAgent?: string;
  store?: SessionStore;
  manager?: SessionManager;
  preferences?: Record<string, JsonValue>;
  clock?: Clock;
  /** Defaults to a local Playwright browser; the runner relays to its solver process instead. */
  browser?: BrowserController & BrowserIdentityBinding;
  browserAdmission?: BrowserAdmission;
  solver?: SolverClient;
  /** Process-wide queue shared by every source; a private queue of one slot otherwise. */
  solverQueue?: SolverQueue;
  waitOf?: (operationId: string) => OperationWait | undefined;
  pollIntervalMs?: number;
  timeoutMs?: number;
  requestsPerSecond?: number;
  maxConcurrent?: number;
  /**
   * Network client of the source traffic. Defaults to the Chrome-like impit client, loaded from
   * `MANGA_IMPIT_ENTRY` or the installed package; when it cannot load, the context does not open and no other
   * client takes its place.
   */
  wire?: HttpWire;
  onHttpResponse?: Exclude<HttpTransportOptions['onResponse'], undefined>;
}): Promise<StandaloneContext> {
  const wire =
    options.wire ??
    new ChromeWire(await loadImpit(), () => session.addressFamily, options.language ? requestLanguage(options.language) : undefined);
  const manager = options.manager ?? new SessionManager(options.store ?? new InMemorySessionStore(), options.clock);
  const session = await manager.open(
    {
      sourceId: options.sourceId,
      accountId: options.accountId ?? 'default',
      networkKey: options.networkKey ?? networkKeyForProxy(options.identity?.proxy),
    },
    {
      ...(options.sessionId ? { id: options.sessionId } : {}),
      ...(options.identity ? { identity: options.identity } : {}),
      ...(options.managedNetwork ? { managedNetwork: options.managedNetwork } : {}),
      ...(options.managedUserAgent ? { managedUserAgent: options.managedUserAgent } : {}),
    },
  );
  const browser = options.browser ?? new PlaywrightBrowserController();
  const identity = new IdentityService(browser);
  const language = options.language ? browserLanguage(options.language) : undefined;
  const recovery = new StandaloneRecovery(browser, new AutomaticRecovery(options.solver, identity, options.clock, options.solverQueue), {
    ...(options.waitOf ? { waitOf: options.waitOf } : {}),
    ...(options.clock ? { clock: options.clock } : {}),
    ...(options.pollIntervalMs !== undefined ? { pollIntervalMs: options.pollIntervalMs } : {}),
    ...(options.timeoutMs !== undefined ? { timeoutMs: options.timeoutMs } : {}),
    ...(options.browserAdmission ? { browserAdmission: options.browserAdmission } : {}),
    addressFamilies: hostAddressFamilies,
    ...(language ? { language } : {}),
  });
  const http = new DefaultHttpTransport({
    session,
    wire,
    ...(options.onHttpResponse ? { onResponse: options.onHttpResponse } : {}),
    ...(options.clock ? { clock: options.clock } : {}),
    ...(options.requestsPerSecond !== undefined ? { requestsPerSecond: options.requestsPerSecond } : {}),
    ...(options.maxConcurrent !== undefined ? { maxConcurrent: options.maxConcurrent } : {}),
  });
  const context = createDefaultContext({
    sessionScope: {
      get id() {
        return session.id;
      },
      get generation() {
        return session.generation;
      },
    },
    sourceId: options.sourceId,
    http: new ChallengeAwareTransport(http),
    preferences: options.preferences ?? {},
    recovery: recovery.capability(session),
    browser: recovery.browserCapability(session),
    ...(options.clock ? { clock: options.clock } : {}),
  });
  let closed = false;
  const assertOpen = () => {
    if (closed) {
      throw new SourceError('CANCELLED', 'Source runtime context is closed');
    }
  };

  return {
    ...context,
    session,
    controls: {
      snapshot: () => recovery.snapshot().filter((snapshot) => snapshot.sessionId === session.id),
      subscribe(listener) {
        assertOpen();

        return recovery.subscribe((snapshot) => {
          if (snapshot.sessionId === session.id) {
            listener(snapshot);
          }
        });
      },
      cancelOperation(operationId) {
        recovery.cancelOperation(operationId);
      },
      cancelIntervention(id) {
        return recovery.cancel(id);
      },
      waitingForSolver(operationId) {
        return recovery.waitingForSolver(operationId);
      },
      waitingForHuman(operationId) {
        return recovery.waitingForHuman(operationId);
      },
      async configure(command) {
        assertOpen();
        await identity.update(session, command);
        await recovery.close(session.id, 'CANCELLED');
        context.references?.clear();
      },
      async retrySession(expectedGeneration) {
        assertOpen();
        const checkGeneration = () => {
          if (session.generation !== expectedGeneration) {
            throw new SourceError('STALE_SESSION', 'Session retry generation does not match');
          }
        };

        checkGeneration();

        if (!['EXPIRED', 'CANCELLED', 'BROWSER_LOST'].includes(session.status)) {
          return;
        }

        await recovery.close(session.id, 'CANCELLED');
        await browser.invalidate(session.id);
        checkGeneration();
        context.references?.clear();
        await session.setStatus('UNVALIDATED');
      },
    },
    async close() {
      closed = true;

      try {
        await recovery.close(session.id);
      } finally {
        try {
          await browser.invalidate(session.id);
        } finally {
          try {
            await http.close();
          } finally {
            context.references?.clear();
          }
        }
      }
    },
  };
}
