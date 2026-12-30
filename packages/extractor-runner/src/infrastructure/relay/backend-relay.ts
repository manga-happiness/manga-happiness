import { randomUUID } from 'node:crypto';
import { SourceError } from '@manga-happiness/extractor-sdk';
import { CONTRACT_LEVELS, LEVEL_1_4, levelAtLeast } from '@manga-happiness/runtime-protocol';
import { SolverAttemptError } from '@manga-happiness/source-runtime';
import type {
  AutomaticBrowserRequest,
  BrowserCall,
  BrowserCallResult,
  ContractLevel,
  InterventionBrowserRequest,
  PageRequest,
  RunnerDownMessage,
  RunnerUpMessage,
  SiteCheckBrowserRequest,
  SolverIdentity,
  SolverReference,
  WaitClass,
  WireError,
} from '@manga-happiness/runtime-protocol';

import type { RelayedBrowserEvents } from './relayed-browser-events.js';

/** A solver's solution, with the solver that found it since level 1.4. */
interface SolverGrant {
  userAgent: string;
  delivery: string;
  challenge?: boolean;
  solver?: SolverReference;
}

/** An open browser; the one of a site check names its solver and how it presents itself (since level 1.5). */
interface OpenedBrowser {
  browser: string;
  solver?: SolverReference;
  userAgent?: string;
}

type Deferred<T> = { resolve: (value: T) => void; reject: (error: Error) => void };

/**
 * The runner's half of the solver bridge: challenge resolutions and browsers live in solver
 * processes that only the backend reaches, so every request and event goes through it.
 */
export class BackendRelay {
  private solves = new Map<string, Deferred<SolverGrant>>();
  /** Pages asked of a solver, answered with the names of their one-use files. */
  private pages = new Map<string, Deferred<{ page: string; delivery: string }>>();
  private opening = new Map<string, Deferred<Omit<OpenedBrowser, 'browser'>>>();
  /** Openings of a site check, whose failure names its solver. */
  private checking = new Set<string>();
  private browsers = new Map<string, RelayedBrowserEvents>();
  private calls = new Map<string, Deferred<BrowserCallResult>>();
  /** The level agreed in the handshake; until then the newest. */
  level: ContractLevel = CONTRACT_LEVELS[CONTRACT_LEVELS.length - 1]!;

  constructor(private readonly send: (message: RunnerUpMessage) => void) {}

  /** Whether the agreed level declares what [minimum] added (automatic browsers, `evaluate`). */
  supports(minimum: ContractLevel): boolean {
    return levelAtLeast(this.level, minimum);
  }

  /** Waits in the backend's solver queue and resolves with the solver's result file. */
  needSolver(
    request: {
      sourceId: string;
      sessionId: string;
      sessionGeneration: number;
      interventionId: string;
      url: string;
      identity: SolverIdentity;
      wait: WaitClass;
      deadline?: number;
      seed?: string;
      /** Only from level 1.4. */
      exclude?: string[];
    },
    signal?: AbortSignal,
  ): Promise<SolverGrant> {
    const id = randomUUID();

    return this.pending(
      this.solves,
      id,
      signal,
      () => this.send({ t: 'need-solver', request: id, ...request }),
      () => {
        this.send({ t: 'release-solver', request: id });
      },
    );
  }

  /**
   * Opens a browser in a solver process: one of an intervention, or (since level 1.2) the browser of an
   * automatic task, which waits for its slot by `wait` and closes with the reason when none comes in time. The one
   * of a site check (since level 1.5) waits the same way and fails with a `SolverAttemptError`.
   */
  async openBrowser(
    request:
      | Omit<InterventionBrowserRequest, 'browser'>
      | (Omit<AutomaticBrowserRequest, 'browser'> & { wait: WaitClass; deadline?: number })
      | (Omit<SiteCheckBrowserRequest, 'browser'> & { wait: WaitClass; deadline?: number }),
    events: RelayedBrowserEvents,
    signal?: AbortSignal,
  ): Promise<OpenedBrowser> {
    const browser = randomUUID();

    this.browsers.set(browser, events);

    if ('siteCheck' in request) {
      this.checking.add(browser);
    }

    try {
      const opened = await this.pending(
        this.opening,
        browser,
        signal,
        () => this.send({ t: 'open-browser', browser, ...request }),
        () => {
          this.send({ t: 'close-browser', browser });
        },
      );

      return { browser, ...opened };
    } catch (error) {
      this.browsers.delete(browser);

      throw error;
    } finally {
      this.checking.delete(browser);
    }
  }

  /** Since level 1.4: asks a solver for a page, in the same queue, and resolves with its one-use files. */
  needPage(
    request: {
      sourceId: string;
      sessionId: string;
      sessionGeneration: number;
      identity: SolverIdentity;
      solver: string;
      wait: WaitClass;
      seed?: string;
    },
    page: PageRequest,
    signal?: AbortSignal,
  ): Promise<{ page: string; delivery: string }> {
    const id = randomUUID();

    return this.pending(
      this.pages,
      id,
      signal,
      () => this.send({ t: 'need-page', request: id, ...request, ...page }),
      () => {
        this.send({ t: 'release-solver', request: id });
      },
    );
  }

  call(browser: string, request: BrowserCall, signal?: AbortSignal): Promise<BrowserCallResult> {
    const call = randomUUID();

    return this.pending(this.calls, call, signal, () => this.send({ t: 'browser-call', call, browser, request }));
  }

  decide(browser: string, decision: string, abort: boolean): void {
    this.send({ t: 'browser-decision', browser, decision, abort });
  }

  close(browser: string): void {
    if (this.browsers.has(browser)) {
      this.send({ t: 'close-browser', browser });
    }
  }

  /** Routes one backend message of the solver bridge; returns false for other messages. */
  receive(message: RunnerDownMessage): boolean {
    switch (message.t) {
      case 'solver-granted':
        this.settle(this.solves, message.request, (call) =>
          call.resolve({
            userAgent: message.userAgent,
            delivery: message.delivery,
            ...(message.challenge !== undefined ? { challenge: message.challenge } : {}),
            ...(message.solver ? { solver: message.solver } : {}),
          }),
        );

        return true;
      case 'page-ready':
        this.settle(this.pages, message.request, (call) => call.resolve({ page: message.page, delivery: message.delivery }));

        return true;
      case 'solver-failed': {
        // Since level 1.4 the failure names its solver, or none when the list has no other to try.
        const error = this.supports(LEVEL_1_4) ? new SolverAttemptError(message.solver, failure(message.error)) : failure(message.error);

        this.settle(this.solves, message.request, (call) => call.reject(error));
        this.settle(this.pages, message.request, (call) => call.reject(error));

        return true;
      }
      case 'browser-opened':
        this.settle(this.opening, message.browser, (call) =>
          call.resolve({
            ...(message.solver ? { solver: message.solver } : {}),
            ...(message.userAgent ? { userAgent: message.userAgent } : {}),
          }),
        );

        return true;
      case 'browser-result':
        this.settle(this.calls, message.call, (call) => call.resolve(message.result));

        return true;
      case 'browser-error':
        this.settle(this.calls, message.call, (call) => call.reject(failure(message.error)));

        return true;
      case 'browser-observation':
        this.browsers.get(message.browser)?.observation(message.observer, message.observation, message.decision);

        return true;
      case 'browser-closed': {
        const reason = message.error ? openingFailure(message.error) : new SourceError('BROWSER_LOST', 'Browser could not be opened');
        // Whoever ran out of time in the queue tries no other solver; any other failure names its solver, or none left.
        const late = !message.solver && reason.code === 'CHALLENGE_SOLVER_TIMEOUT';
        const failed = this.checking.has(message.browser) && !late ? new SolverAttemptError(message.solver, reason) : reason;

        this.settle(this.opening, message.browser, (call) => call.reject(failed));
        const events = this.browsers.get(message.browser);

        this.browsers.delete(message.browser);
        events?.closed(message.lost, message.delivery, message.error ? reason : undefined);

        return true;
      }
      default:
        return false;
    }
  }

  /** The generation is ending: nothing relayed will answer anymore. */
  fail(): void {
    const lost = new SourceError('BROWSER_LOST', 'The solver bridge ended');

    for (const map of [this.solves, this.pages, this.opening, this.calls] as Map<string, Deferred<never>>[]) {
      for (const call of map.values()) {
        call.reject(lost);
      }

      map.clear();
    }

    for (const events of this.browsers.values()) {
      events.closed(true, null);
    }

    this.browsers.clear();
  }

  private pending<T>(
    map: Map<string, Deferred<T>>,
    id: string,
    signal: AbortSignal | undefined,
    start: () => void,
    cancel?: () => void,
  ): Promise<T> {
    signal?.throwIfAborted();

    return new Promise<T>((resolve, reject) => {
      const onAbort = () => {
        if (map.delete(id)) {
          cancel?.();
          reject(signal!.reason);
        }
      };

      signal?.addEventListener('abort', onAbort, { once: true });
      map.set(id, {
        resolve: (value) => {
          signal?.removeEventListener('abort', onAbort);
          resolve(value);
        },
        reject: (error) => {
          signal?.removeEventListener('abort', onAbort);
          reject(error);
        },
      });
      start();
    });
  }

  private settle<T>(map: Map<string, Deferred<T>>, id: string, action: (call: Deferred<T>) => void): void {
    const call = map.get(id);

    if (call) {
      map.delete(id);
      action(call);
    }
  }
}

/** Why an automatic browser never opened: no slot before the operation's deadline, or no solver or Chromium. */
function openingFailure(error: WireError): SourceError {
  return error.code === 'CHALLENGE_SOLVER_TIMEOUT'
    ? new SourceError('CHALLENGE_SOLVER_TIMEOUT', 'No browser slot came before the operation deadline')
    : new SourceError('BROWSER_UNAVAILABLE', 'The task browser could not be opened', { reason: error.code });
}

function failure(error: WireError): SourceError {
  const code = ['CHALLENGE_SOLVER_TIMEOUT', 'BROWSER_LOST', 'INTERVENTION_EXPIRED', 'CANCELLED'].includes(error.code)
    ? (error.code as 'CHALLENGE_SOLVER_TIMEOUT')
    : 'INTERVENTION_REQUIRED';

  return new SourceError(code, 'Solver bridge failed', { reason: error.code });
}
