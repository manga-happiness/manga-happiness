import { isDeepStrictEqual } from 'node:util';
import { randomUUID } from 'node:crypto';
import type {
  BrowserCapability,
  BrowserRequest,
  BrowserTask,
  Clock,
  JsonObject,
  JsonValue,
  OperationOptions,
  RecoveryCapability,
} from '@manga-happiness/extractor-sdk';
import { assertJson, SourceError, systemClock } from '@manga-happiness/extractor-sdk';
import type { OperationWait } from '../models/operation-wait.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import type { RuntimeBrowser } from '../ports/runtime-browser.js';
import type { BrowserController } from '../ports/browser-controller.js';
import type { InterventionState } from '../../domain/models/intervention/intervention-state.js';
import type { InterventionSnapshot } from '../../domain/models/intervention/intervention-snapshot.js';
import type { InterventionEndReason } from '../../domain/models/intervention/intervention-end-reason.js';
import type { RetainedOperationResult } from '../models/retained-operation-result.js';
import type { BrowserAdmission } from '../../domain/models/browser/browser-admission.js';
import { AutomaticRecovery } from './automatic-recovery.js';
import type { SessionStatus } from '../../domain/models/session/session-status.js';
import type { SolverWaitClass } from '../../domain/models/solver/solver-wait-class.js';
import type { AddressFamily } from '../../domain/models/session/address-family.js';
import { AddressFamilyTrial } from '../../domain/models/session/address-family-trial.js';
import type { PageDelivery } from '../../domain/models/session/page-delivery.js';
import type { SiteCheckBrowser } from '../ports/site-check-browser.js';
import type { SiteCheckBrowsers } from '../ports/site-check-browsers.js';
import { SolverAttemptError } from '../../domain/models/solver/solver-attempt-error.js';
import type { SolverReference } from '../../domain/models/solver/solver-reference.js';
import type { SolverReport } from '../../domain/models/solver/solver-report.js';
import type { SolverSkip } from '../../domain/models/solver/solver-skip.js';

interface Waiter {
  id: string;
  operation: (signal: AbortSignal) => Promise<unknown>;
  resolve(value: unknown): void;
  reject(error: unknown): void;
  dispose(): void;
  signal?: AbortSignal;
  browserRequest?: BrowserRequest;
  wait: OperationWait;
}

interface RecoveryEntry {
  id: string;
  session: RuntimeSession;
  url: string;
  controller: AbortController;
  waiters: Map<string, Waiter>;
  done: Promise<void>;
  snapshot: InterventionSnapshot;
  humanAvailable: boolean;
  generation: number;
  browser?: RuntimeBrowser;
  timeoutMs: number;
  sessionValidated: boolean;
  /** Automatic resolution (queue or solver) runs before any human phase. */
  automatic: boolean;
  /** Why the verification is ending, set by whoever ends it first. */
  endReason?: InterventionEndReason;
  /** Nothing it does from now on serves an operation: one that comes while it closes waits and starts another. */
  finished: boolean;
  /** The IP families the replays are trying now. */
  families?: AddressFamilyTrial;
  /** An operation of the entry asked a solver for its page in vain, so a person is its last resort. */
  deliveryFailed: boolean;
}

/** What the solvers came to when the site refused the server with the solution of every one of them. */
interface Refusal {
  /** The solvers that opened the site, in order. */
  solvers: SolverReference[];
  opened: boolean;
  /** Whether a solver that opened the site met a challenge there; a person would then have one to solve. */
  challenged: boolean;
  status?: number;
}

interface BrowserWaiter {
  grant(): void;
  reject(error: unknown): void;
}

async function discard(value: unknown): Promise<void> {
  if (value instanceof Response) {
    await value.body?.cancel().catch(() => {});

    return;
  }

  if (typeof value === 'object' && value !== null && 'cancel' in value && typeof value.cancel === 'function') {
    await value.cancel().catch(() => {});
  }
}

const terminal = (state: InterventionState) => ['RESOLVED', 'EXPIRED', 'CANCELLED', 'BROWSER_LOST'].includes(state);

/** How long a source that blocks the server opens no verification after one ended for that reason. */
const SERVER_BLOCKED_PAUSE_MS = 20 * 60 * 1000;
/** Validations in a row that must stay challenged, with no challenge on the page, before the server counts as blocked. */
const SERVER_BLOCKED_CHECKS = 3;

const challenged = (error: unknown): error is SourceError => error instanceof SourceError && error.code === 'CHALLENGE';
const deliveryFailed = (error: SourceError) => error.details.pageDelivery === 'FAILED';
const browserUnavailable = () => new SourceError('BROWSER_UNAVAILABLE', 'This host cannot offer a manual browser verification');

/** The reason of an end nobody named: the error that stopped the verification. */
function endReasonOf(reason: unknown): InterventionEndReason {
  if (!(reason instanceof SourceError)) {
    return reason instanceof Error && reason.name === 'AbortError' ? 'CANCELLED' : 'BROWSER_FAILED';
  }

  switch (reason.code) {
    case 'INTERVENTION_EXPIRED':
      return 'EXPIRED';
    case 'BROWSER_LOST':
      return 'BROWSER_LOST';
    case 'SERVER_BLOCKED':
      return 'SERVER_BLOCKED';
    case 'CANCELLED':
    case 'STALE_SESSION':
      return 'CANCELLED';
    // The operation ended with the site's own answer; no browser failed.
    case 'SOURCE_LIMITED':
      return 'NO_LONGER_NEEDED';
    default:
      return 'BROWSER_FAILED';
  }
}

/** Shared intervention registry: standalone callers wait; adapters can observe/cancel by ID. */
export class StandaloneRecovery {
  private entries = new Map<string, RecoveryEntry>();
  private results = new Map<string, RetainedOperationResult>();
  private snapshots = new Map<string, InterventionSnapshot>();
  private listeners = new Set<(snapshot: InterventionSnapshot) => void>();
  private activeBrowsers = 0;
  private browserQueue: BrowserWaiter[] = [];
  private clock: Clock;
  private timeoutMs: number;
  private pollIntervalMs: number;
  private capacity: number;
  private sharedAdmission: BrowserAdmission | undefined;
  private waitOf: (operationId: string) => OperationWait | undefined;
  private addressFamilies: () => readonly AddressFamily[];
  private language: string | undefined;
  /** Sessions whose site blocks the server, while they open no verification; only for the generation that saw it. */
  private paused = new Map<string, { generation: number; until: number; delivers: boolean }>();
  private delivery: PageDelivery | undefined;
  private report: (report: SolverReport) => void;
  private skipped: (skip: SolverSkip) => void;
  private siteChecks: SiteCheckBrowsers | undefined;

  constructor(
    private browser: BrowserController,
    private automatic = new AutomaticRecovery(),
    options: {
      clock?: Clock;
      pollIntervalMs?: number;
      timeoutMs?: number;
      browserCapacity?: number;
      browserAdmission?: BrowserAdmission;
      /** Resolves the wait class of an operation; unknown operations are interactive. */
      waitOf?: (operationId: string) => OperationWait | undefined;
      /** The IP families the host can reach sites by; without them every replay leaves by the one in use. */
      addressFamilies?: () => readonly AddressFamily[];
      /** Language tag every browser opens in: the one of the source. */
      language?: string;
      /** The pages of the source a solver may deliver, when its session and host allow it. */
      delivery?: PageDelivery;
      /** Receives the outcome of every solver of the list a verification tried. */
      onSolver?: (report: SolverReport) => void;
      /** Receives why a verification asked no solver. */
      onSolversSkipped?: (skip: SolverSkip) => void;
      /** The automatic browsers in which a source passes a check of its site, tried before a person. */
      siteChecks?: SiteCheckBrowsers;
    } = {},
  ) {
    this.clock = options.clock ?? systemClock;
    this.timeoutMs = options.timeoutMs ?? 120000;
    this.pollIntervalMs = options.pollIntervalMs ?? 2000;
    this.capacity = options.browserCapacity ?? 1;
    this.sharedAdmission = options.browserAdmission;
    this.waitOf = options.waitOf ?? (() => undefined);
    this.addressFamilies = options.addressFamilies ?? (() => []);
    this.language = options.language;
    this.delivery = options.delivery;
    this.report = options.onSolver ?? (() => {});
    this.skipped = options.onSolversSkipped ?? (() => {});
    this.siteChecks = options.siteChecks;

    if (![this.timeoutMs, this.pollIntervalMs, this.capacity].every((n) => Number.isSafeInteger(n) && n > 0)) {
      throw new RangeError('Intervention timeout, polling and capacity must be positive integers');
    }
  }

  capability(session: RuntimeSession): RecoveryCapability {
    return {
      recover: (error, operation, options) => this.recover(session, error, operation, options),
    };
  }

  browserCapability(session: RuntimeSession): BrowserCapability {
    return {
      resolve: (request) => this.collect(session, request),
      ...(this.browser.openAutomatic ? { run: <T extends JsonValue>(task: BrowserTask<T>) => this.runTask(session, task) } : {}),
      getResult: async <T extends JsonValue>(operationId: string, reference: JsonObject) =>
        this.operationResult(operationId, {
          sessionId: session.id,
          generation: session.generation,
          reference,
        }) as T | undefined,
    };
  }

  operationResult(operationId: string, expected: { sessionId: string; generation: number; reference?: JsonObject }): JsonValue | undefined {
    const stored = this.results.get(operationId);

    if (!stored) {
      return undefined;
    }

    if (stored.expiresAt <= this.clock.now()) {
      throw new SourceError('OPERATION_RESULT_EXPIRED', 'Browser operation result expired');
    }

    if (
      stored.sessionId !== expected.sessionId ||
      stored.generation !== expected.generation ||
      (expected.reference && !isDeepStrictEqual(stored.reference, expected.reference))
    ) {
      throw new SourceError('STALE_SESSION', 'Browser result does not match this operation/session/reference');
    }

    return structuredClone(stored.result);
  }

  async collect<T extends JsonValue>(session: RuntimeSession, request: BrowserRequest<T>): Promise<T> {
    if (new URL(request.url).origin !== request.origin) {
      throw new SourceError('INVALID_RESPONSE', 'Browser verification origin does not match its URL');
    }

    if (request.operationId) {
      const result = this.operationResult(request.operationId, {
        sessionId: session.id,
        generation: session.generation,
        reference: request.reference,
      });

      if (result !== undefined) {
        if (!(await request.validate(result as T))) {
          throw new SourceError('OPERATION_RESULT_EXPIRED', 'Retained browser data no longer validates');
        }

        return result as T;
      }
    }

    return this.register(
      session,
      new SourceError('READER_VERIFICATION_REQUIRED', request.reason, { url: request.url }),
      async () => {
        throw new SourceError('INVALID_RESPONSE', 'Browser collection requires its managed page');
      },
      request,
      request,
    ) as Promise<T>;
  }

  /**
   * Runs an automatic browser task of [session]'s source. It opens no verification and publishes no snapshot:
   * the browser waits for its slot by the wait class of the task's operation (in the backend's solver queue
   * for a relayed browser, otherwise in this recovery's own browser queue), starts with the session's identity
   * and cookies and closes without handing them back. It ends with [task]'s result, `BROWSER_FAILED` (reason
   * `TIMEOUT`) past `timeoutMs`, or the task's cancellation, and always closes the browser and frees its slot.
   */
  async runTask<T extends JsonValue>(session: RuntimeSession, task: BrowserTask<T>): Promise<T> {
    task.signal?.throwIfAborted();
    const url = URL.parse(task.url);

    if (!url || (url.protocol !== 'https:' && url.protocol !== 'http:') || url.origin !== task.origin) {
      throw new SourceError('INVALID_ARGUMENT', 'Browser task origin does not match its URL');
    }

    if (!Number.isSafeInteger(task.timeoutMs) || task.timeoutMs < 1000 || task.timeoutMs > 3600000) {
      throw new SourceError('INVALID_ARGUMENT', 'Browser task timeout must be between 1 and 3600 seconds');
    }

    const open = this.browser.openAutomatic?.bind(this.browser);

    if (!open) {
      throw new SourceError('BROWSER_UNAVAILABLE', 'This host cannot run automatic browser tasks');
    }

    const wait = (task.operationId ? this.waitOf(task.operationId) : undefined) ?? { wait: 'interactive' as const };
    const controller = new AbortController();
    const signal = task.signal ? AbortSignal.any([task.signal, controller.signal]) : controller.signal;
    const timer = setTimeout(
      () => controller.abort(new SourceError('BROWSER_FAILED', 'The browser task did not finish in time', { reason: 'TIMEOUT' })),
      task.timeoutMs,
    );
    let release: (() => void) | undefined;
    let browser: RuntimeBrowser | undefined;

    try {
      if (!this.browser.queuesAutomatic) {
        release = await this.acquireSlot(signal);
      }

      try {
        browser = await open(session, signal, {
          url: url.href,
          timeoutMs: task.timeoutMs,
          wait,
          ...(this.language ? { language: this.language } : {}),
        });
      } catch (error) {
        signal.throwIfAborted();

        if (
          error instanceof SourceError &&
          ['BROWSER_LOST', 'BROWSER_UNAVAILABLE', 'CHALLENGE_SOLVER_TIMEOUT', 'CANCELLED'].includes(error.code)
        ) {
          throw error;
        }

        throw new SourceError('BROWSER_UNAVAILABLE', 'Could not start the task browser', {}, { cause: error });
      }

      const lost = new Promise<never>((_, reject) => {
        browser!.onLost(() => reject(new SourceError('BROWSER_LOST', 'The task browser was lost')));
      });
      const aborted = new Promise<never>((_, reject) => {
        signal.addEventListener('abort', () => reject(signal.reason), { once: true });
      });

      lost.catch(() => {});
      aborted.catch(() => {});
      const result = await Promise.race([task.run(browser.page, signal), lost, aborted]);

      signal.throwIfAborted();

      try {
        assertJson(result);
      } catch {
        throw new SourceError('BROWSER_FAILED', 'The browser task did not return JSON', { reason: 'NOT_JSON' });
      }

      return structuredClone(result);
    } catch (error) {
      throw signal.aborted ? signal.reason : error;
    } finally {
      clearTimeout(timer);

      try {
        await browser?.close();
      } finally {
        release?.();
      }
    }
  }

  snapshot(id?: string): InterventionSnapshot[] {
    for (const [key, record] of this.snapshots) {
      if (terminal(record.state) && record.updatedAt + 300000 < this.clock.now()) {
        this.snapshots.delete(key);
      }
    }

    return [...this.snapshots.values()].filter((record) => !id || record.id === id).map((record) => structuredClone(record));
  }

  subscribe(listener: (snapshot: InterventionSnapshot) => void): () => void {
    this.listeners.add(listener);

    return () => this.listeners.delete(listener);
  }

  private publish(entry: RecoveryEntry, update: Partial<InterventionSnapshot>): void {
    const record = entry.snapshot;

    Object.assign(record, update, { updatedAt: this.clock.now(), revision: record.revision + 1 });

    if (!entry.humanAvailable) {
      return;
    }

    for (const listener of this.listeners) {
      try {
        listener(structuredClone(record));
      } catch {
        /* An observer cannot cancel source recovery. */
      }
    }
  }

  private async transition(entry: RecoveryEntry, state: SessionStatus, endReason?: InterventionEndReason): Promise<void> {
    this.publish(entry, {
      state: state === 'ACTIVE' ? 'RESOLVED' : state === 'UNVALIDATED' ? 'WAITING_FOR_BROWSER' : state,
      generation: entry.session.generation,
      ...(state === 'WAITING_FOR_HUMAN' ? { browserAvailable: true } : {}),
      ...(state === 'ACTIVE' ? { endReason: 'RESOLVED' as const } : endReason ? { endReason } : {}),
    });
    const other = [...this.entries.values()].find(
      (candidate) => candidate !== entry && candidate.session.id === entry.session.id && !terminal(candidate.snapshot.state),
    );
    const status = state === 'ACTIVE' && other ? (other.snapshot.state as SessionStatus) : state;

    await entry.session.setStatus(status);
  }

  cancel(id: string): boolean {
    const entry = [...this.entries.values()].find((entry) => entry.id === id);

    if (!entry) {
      return false;
    }

    this.end(entry, 'CANCELLED', new SourceError('CANCELLED', 'Intervention was cancelled'));

    return true;
  }

  /** Ends [entry] with [reason] unless something else already ended it. */
  private end(entry: RecoveryEntry, reason: InterventionEndReason, error: SourceError): void {
    if (!entry.controller.signal.aborted) {
      entry.endReason ??= reason;
      entry.controller.abort(error);
    }
  }

  /** True while the operation waits for, or is part of, an automatic challenge resolution or a page of a solver. */
  waitingForSolver(id: string): boolean {
    if (this.delivery?.pending) {
      return true;
    }

    for (const entry of this.entries.values()) {
      if (entry.automatic && entry.waiters.has(id)) {
        return true;
      }
    }

    return false;
  }

  /**
   * True while the operation waits for the human phase of an intervention. That phase has its own
   * deadline (armed when the automatic phase ends), so the operation must not end it sooner.
   */
  waitingForHuman(id: string): boolean {
    for (const entry of this.entries.values()) {
      if (entry.snapshot.browserAvailable && !entry.automatic && !entry.controller.signal.aborted && entry.waiters.has(id)) {
        return true;
      }
    }

    return false;
  }

  cancelOperation(id: string): void {
    for (const entry of this.entries.values()) {
      const waiter = entry.waiters.get(id);

      if (!waiter) {
        continue;
      }

      entry.waiters.delete(id);
      waiter.dispose();
      waiter.reject(new SourceError('CANCELLED', 'Operation was cancelled'));

      if (!entry.waiters.size) {
        this.end(entry, 'NO_LONGER_NEEDED', new SourceError('CANCELLED', 'No admitted work remains'));
      }
    }
  }

  async recover<T>(
    session: RuntimeSession,
    error: SourceError,
    operation: (signal: AbortSignal) => Promise<T>,
    options: OperationOptions = {},
  ): Promise<T> {
    if (error.code !== 'CHALLENGE' && error.code !== 'READER_VERIFICATION_REQUIRED') {
      throw error;
    }

    return this.register(session, error, operation, options);
  }

  private async register<T>(
    session: RuntimeSession,
    error: SourceError,
    operation: (signal: AbortSignal) => Promise<T>,
    options: OperationOptions = {},
    browserRequest?: BrowserRequest,
  ): Promise<T> {
    options.signal?.throwIfAborted();
    const humanAvailable = this.browser.humanAvailable !== false;
    const skip = error.code === 'CHALLENGE' ? undefined : this.checkSkip(session, browserRequest);
    const automatic = error.code === 'CHALLENGE' ? this.automatic.canAttempt(session) : !skip;

    if (!humanAvailable && !automatic) {
      if (skip) {
        this.skipped({ sourceId: session.scope.sourceId, reason: skip });
      }

      throw browserUnavailable();
    }

    const url = typeof error.details.url === 'string' ? URL.parse(error.details.url) : null;

    if (!url || (url.protocol !== 'https:' && url.protocol !== 'http:')) {
      throw new SourceError('BROWSER_FAILED', 'Source did not provide a valid verification URL');
    }

    if (error.code === 'CHALLENGE' && !browserRequest) {
      const pause = this.paused.get(session.id);

      // Allowing a solver to deliver the source's pages gives the site another chance at once.
      const delivers = this.delivery?.allowed ?? false;

      if (pause && pause.generation === session.generation && pause.until > this.clock.now() && (pause.delivers || !delivers)) {
        throw this.serverBlocked(pause.until);
      }

      this.paused.delete(session.id);
    }

    const key = session.id + ':' + url.origin;
    let entry = this.entries.get(key);

    while (entry?.finished) {
      await entry.done;
      options.signal?.throwIfAborted();
      entry = this.entries.get(key);
    }

    let start = false;

    if (!entry) {
      const timeoutMs = Math.min(this.timeoutMs, browserRequest?.timeoutMs ?? this.timeoutMs);

      if (!Number.isSafeInteger(timeoutMs) || timeoutMs <= 0) {
        throw new RangeError('Browser timeout must be positive');
      }

      const id = randomUUID();
      const now = this.clock.now();
      const snapshot: InterventionSnapshot = {
        id,
        sessionId: session.id,
        sourceId: session.scope.sourceId,
        origin: url.origin,
        reason: error.code,
        generation: session.generation,
        operationIds: [],
        state: 'AUTO_SOLVING',
        revision: 0,
        createdAt: now,
        updatedAt: now,
        expiresAt: now + timeoutMs,
        browserAvailable: false,
      };

      entry = {
        id,
        session,
        url: url.href,
        controller: new AbortController(),
        waiters: new Map(),
        done: Promise.resolve(),
        snapshot,
        humanAvailable,
        generation: session.generation,
        timeoutMs,
        sessionValidated: false,
        automatic: true,
        finished: false,
        deliveryFailed: false,
      };
      this.entries.set(key, entry);
      start = true;

      // An automatic-only attempt never appears as a verification the user can open.
      if (humanAvailable) {
        this.snapshots.set(entry.id, snapshot);
      }
    }

    const target = entry;

    target.deliveryFailed ||= deliveryFailed(error);
    const result = new Promise<T>((resolve, reject) => {
      const id = options.operationId ?? randomUUID();

      if (target.waiters.has(id)) {
        reject(new SourceError('INVALID_RESPONSE', 'Operation already waits in this intervention'));

        return;
      }

      const abort = () => {
        target.waiters.delete(id);
        reject(options.signal?.reason);

        if (!target.waiters.size) {
          this.end(target, 'NO_LONGER_NEEDED', new SourceError('CANCELLED', 'No operation still requires this intervention'));
        }
      };
      const waiter: Waiter = {
        id,
        operation,
        resolve: (value) => resolve(value as T),
        reject,
        dispose: () => options.signal?.removeEventListener('abort', abort),
        wait: this.waitOf(id) ?? { wait: 'interactive' },
        ...(options.signal ? { signal: options.signal } : {}),
        ...(browserRequest ? { browserRequest } : {}),
      };

      target.waiters.set(id, waiter);
      this.publish(target, {
        operationIds: [...new Set([...target.snapshot.operationIds, id])],
      });
      options.signal?.addEventListener('abort', abort, { once: true });

      if (options.signal?.aborted) {
        abort();
      }
    });

    if (start) {
      target.done = this.run(target).finally(() => {
        if (this.entries.get(key) === target) {
          this.entries.delete(key);
        }
      });
    }

    return result;
  }

  private acquireBrowser(entry: RecoveryEntry): Promise<() => void> {
    return this.acquireSlot(entry.controller.signal);
  }

  /** One of this host's browser slots: the shared admission, or this recovery's own FIFO queue. */
  private acquireSlot(signal: AbortSignal): Promise<() => void> {
    if (this.sharedAdmission) {
      return this.sharedAdmission.acquire(signal);
    }

    signal.throwIfAborted();
    let released = false;
    const release = () => {
      if (released) {
        return;
      }

      released = true;
      const next = this.browserQueue.shift();

      if (next) {
        next.grant();
      } else {
        this.activeBrowsers--;
      }
    };

    if (this.activeBrowsers < this.capacity) {
      this.activeBrowsers++;

      return Promise.resolve(release);
    }

    return new Promise((resolve, reject) => {
      const waiter: BrowserWaiter = {
        grant: () => {
          signal.removeEventListener('abort', abort);
          resolve(release);
        },
        reject,
      };
      const abort = () => {
        this.browserQueue = this.browserQueue.filter((candidate) => candidate !== waiter);
        reject(signal.reason);
      };

      this.browserQueue.push(waiter);
      signal.addEventListener('abort', abort, { once: true });
    });
  }

  private async validate(entry: RecoveryEntry): Promise<boolean> {
    const snapshot = entry.snapshot;

    for (const candidate of entry.waiters.values()) {
      if (candidate.browserRequest && !snapshot.browserAvailable) {
        return false;
      }

      try {
        return await this.validateCandidate(entry, candidate);
      } catch (error) {
        entry.controller.signal.throwIfAborted();

        if (entry.generation !== entry.session.generation || (error instanceof SourceError && error.code === 'STALE_SESSION')) {
          throw new SourceError('STALE_SESSION', 'Identity changed during validation');
        }

        if (!entry.waiters.has(candidate.id)) {
          continue;
        }

        if (candidate.browserRequest || (error instanceof SourceError && error.code === snapshot.reason)) {
          throw error;
        }

        const lastError = error instanceof SourceError ? error.code : 'VALIDATION_FAILED';

        // This operation now fails for a different reason. Other operations still need their own result.
        if (entry.waiters.size === 1) {
          entry.endReason ??= 'NO_LONGER_NEEDED';
          this.publish(entry, { lastError });

          throw error;
        }

        entry.waiters.delete(candidate.id);
        candidate.dispose();
        this.publish(entry, { lastError, operationIds: snapshot.operationIds.filter((id) => id !== candidate.id) });
        candidate.reject(error);
      }
    }

    this.end(entry, 'NO_LONGER_NEEDED', new SourceError('CANCELLED', 'Intervention no longer has waiting work'));

    return false;
  }

  /** Validates from each IP family of the host until one gets through; fails with the challenge when none does. */
  private async validateFromEachFamily(entry: RecoveryEntry, families: AddressFamilyTrial): Promise<boolean> {
    for (;;) {
      try {
        return await this.validate(entry);
      } catch (error) {
        entry.controller.signal.throwIfAborted();

        if (!challenged(error) || !families.next()) {
          throw error;
        }
      }
    }
  }

  private async validateCandidate(entry: RecoveryEntry, candidate: Waiter): Promise<boolean> {
    const candidateSignal = candidate.signal ? AbortSignal.any([candidate.signal, entry.controller.signal]) : entry.controller.signal;
    const request = candidate.browserRequest;
    const result = request ? await request.collect(entry.browser!.page, candidateSignal) : await candidate.operation(candidateSignal);

    if (entry.generation !== entry.session.generation || entry.controller.signal.aborted) {
      await discard(result);

      throw entry.controller.signal.reason ?? new SourceError('STALE_SESSION', 'Identity changed during validation');
    }

    if (!entry.waiters.has(candidate.id)) {
      await discard(result);

      return false;
    }

    if (request) {
      assertJson(result);

      if (!(await request.validate(result))) {
        throw new SourceError('INVALID_RESPONSE', 'Source browser data did not satisfy its validation criterion');
      }

      // Verification can finish while collect() is waiting; transfer its final cookies
      // before closing the browser and handing references to the HTTP acquisition path.
      await entry.browser!.syncCookies();
      candidateSignal.throwIfAborted();

      if (entry.generation !== entry.session.generation) {
        throw new SourceError('STALE_SESSION', 'Identity changed while completing browser validation');
      }

      this.retain(entry, candidate.id, request, result);
    } else {
      entry.sessionValidated = true;
    }

    entry.waiters.delete(candidate.id);
    candidate.dispose();

    this.repeatOperations(entry);
    const completed = !entry.waiters.size;

    if (completed) {
      entry.finished = true;

      if (entry.sessionValidated) {
        await this.transition(entry, 'ACTIVE');
      } else {
        this.publish(entry, { state: 'RESOLVED', sessionValidated: false, endReason: 'RESOLVED' });
        await entry.session.setStatus('UNVALIDATED');
      }
    }

    candidate.resolve(result);

    return completed;
  }

  /** Keeps the result of a browser verification for the operation that asked for it, in the session as it is now. */
  private retain(entry: RecoveryEntry, operationId: string, request: BrowserRequest, result: JsonValue): void {
    for (const [id, retained] of this.results) {
      if (retained.expiresAt <= this.clock.now()) {
        this.results.delete(id);
      }
    }

    if (this.results.size >= 1000) {
      this.results.delete(this.results.keys().next().value!);
    }

    this.results.set(operationId, {
      operationId,
      sessionId: entry.session.id,
      generation: entry.session.generation,
      interventionId: entry.id,
      reference: structuredClone(request.reference),
      result: structuredClone(result),
      expiresAt: this.clock.now() + 300000,
    });
    this.publish(entry, { resultAvailable: true });
  }

  /** Repeats, with the session as it is now, the operations that waited for this verification without a browser of their own. */
  private repeatOperations(entry: RecoveryEntry): void {
    for (const waiter of entry.waiters.values()) {
      if (waiter.browserRequest) {
        continue;
      }

      entry.waiters.delete(waiter.id);
      waiter.dispose();
      const signal = waiter.signal ? AbortSignal.any([waiter.signal, entry.controller.signal]) : entry.controller.signal;

      void waiter.operation(signal).then(waiter.resolve, waiter.reject);
    }
  }

  private async run(entry: RecoveryEntry): Promise<void> {
    const signal = entry.controller.signal;
    let timeout: ReturnType<typeof setTimeout> | undefined;
    let browser: RuntimeBrowser | undefined;
    let releaseBrowser: (() => void) | undefined;
    let removeLost: (() => void) | undefined;
    let resumeDelivery: (() => void) | undefined;
    const startDeadline = () => {
      clearTimeout(timeout);
      const error = entry.automatic
        ? new SourceError('CHALLENGE_SOLVER_TIMEOUT', 'Browser verification could not be confirmed in time')
        : new SourceError('INTERVENTION_EXPIRED', 'Human intervention timed out');

      timeout = setTimeout(() => this.end(entry, 'EXPIRED', error), entry.timeoutMs);
      this.publish(entry, { expiresAt: this.clock.now() + entry.timeoutMs });
    };
    const startHumanPhase = () => {
      entry.automatic = false;
      startDeadline();
    };

    try {
      this.publish(entry, { state: 'AUTO_SOLVING' });
      const reason = entry.snapshot.reason;
      const challenge = reason === 'CHALLENGE';

      entry.automatic = true;
      const refusal = challenge ? await this.trySolvers(entry, { start: startDeadline, stop: () => clearTimeout(timeout) }) : 'BROWSER';

      if (refusal === 'DONE' || (refusal === 'BROWSER' && (await this.trySiteChecks(entry)))) {
        return;
      }

      entry.automatic = challenge;

      // No solution got the server through, and the browser below presents its own User-Agent, never a solver's.
      await this.automatic.leaveSolution(entry.session);
      entry.generation = entry.session.generation;

      if (refusal !== 'BROWSER' && refusal.opened) {
        // The pages wait for the solver like its solutions do: each operation has its own deadline, if any.
        if (await this.startDelivery(entry, refusal)) {
          return;
        }

        // Every solver that opened the site saw it without a challenge and their cookies still do not get the server
        // through: a person would see the same site, so no human phase can help.
        if (!refusal.challenged) {
          throw this.blocked(entry);
        }

        if (!entry.humanAvailable) {
          throw new SourceError('CHALLENGE_REPLAY_BLOCKED', 'The source still challenges requests after automatic verification', {
            ...(refusal.status !== undefined ? { status: refusal.status } : {}),
          });
        }
      }

      startDeadline();
      entry.families = new AddressFamilyTrial(entry.session, this.addressFamilies());
      signal.throwIfAborted();

      if (!entry.humanAvailable) {
        throw browserUnavailable();
      }

      // Each check below repeats an operation whose page the solver could not deliver: it waits for the person instead.
      if (entry.deliveryFailed) {
        resumeDelivery = this.delivery?.suspend(entry.snapshot.origin);
      }

      releaseBrowser = await this.acquireBrowser(entry);
      signal.throwIfAborted();

      try {
        browser = await this.browser.open(entry.session, signal, {
          interventionId: entry.id,
          url: entry.url,
          timeoutMs: entry.timeoutMs,
          ...(this.language ? { language: this.language } : {}),
        });
      } catch (error) {
        signal.throwIfAborted();

        if (error instanceof SourceError && (error.code === 'BROWSER_LOST' || error.code === 'BROWSER_UNAVAILABLE')) {
          throw error;
        }

        throw new SourceError('BROWSER_FAILED', 'Could not start the verification browser', {}, { cause: error });
      }

      entry.browser = browser;
      removeLost = browser.onLost(() => this.end(entry, 'BROWSER_LOST', new SourceError('BROWSER_LOST', 'Intervention browser was lost')));

      if (!challenge) {
        await this.transition(entry, 'WAITING_FOR_HUMAN');
      }

      if (!entry.waiters.values().next().value?.browserRequest) {
        await this.openPage(entry, browser, signal);
      }

      let blockedChecks = 0;

      for (;;) {
        signal.throwIfAborted();
        await browser.syncCookies();
        const browserCriterion = entry.waiters.values().next().value?.browserRequest;

        if (browserCriterion && entry.automatic) {
          startHumanPhase();
          await this.transition(entry, 'WAITING_FOR_HUMAN');
        }

        await this.transition(entry, 'VALIDATING');

        try {
          if (await this.validate(entry)) {
            this.delivery?.end(entry.snapshot.origin);

            return;
          }

          blockedChecks = 0;
        } catch (error) {
          if (signal.aborted) {
            throw signal.reason;
          }

          if (error instanceof SourceError && error.code === 'STALE_SESSION') {
            throw error;
          }

          this.publish(entry, {
            lastError: error instanceof SourceError ? error.code : 'VALIDATION_FAILED',
          });

          // Collectors own their bounded polling. Repeating one navigates again
          // and can start another upstream verification in the same session.
          if (browserCriterion || !(error instanceof SourceError && error.code === reason)) {
            throw error;
          }

          // The browser shows the site without a challenge while the source's requests stay challenged.
          if (challenge) {
            const visible = await browser.showsChallenge();

            signal.throwIfAborted();
            blockedChecks = visible ? 0 : blockedChecks + 1;

            if (blockedChecks >= SERVER_BLOCKED_CHECKS) {
              throw this.blocked(entry);
            }

            if (visible) {
              if (entry.automatic) {
                startHumanPhase();
              }
            } else {
              // The browser got through, maybe from an address of the other IP family: the next check leaves by it.
              entry.families.next();
            }
          }
        }

        if (!entry.automatic) {
          await this.transition(entry, 'WAITING_FOR_HUMAN');
        }

        await this.clock.sleep(this.pollIntervalMs, signal);
      }
    } catch (error) {
      const reason = signal.aborted ? signal.reason : error;
      const ended = entry.endReason ?? endReasonOf(reason);

      entry.finished = true;

      // No replay got through from the family under trial, so it is not worth keeping.
      if (!entry.sessionValidated && (signal.aborted || ended === 'SERVER_BLOCKED')) {
        entry.families?.reset();
      }

      await this.transition(entry, ended === 'EXPIRED' ? 'EXPIRED' : ended === 'BROWSER_LOST' ? 'BROWSER_LOST' : 'CANCELLED', ended);

      for (const waiter of entry.waiters.values()) {
        waiter.dispose();
        waiter.reject(reason);
      }

      entry.waiters.clear();
    } finally {
      entry.automatic = false;
      clearTimeout(timeout);
      removeLost?.();
      resumeDelivery?.();
      this.publish(entry, { browserAvailable: false });

      try {
        await browser?.close();
      } finally {
        releaseBrowser?.();
      }
    }
  }

  /** Why a check of the site asked by [request] goes straight to a person, or nothing when a solver may pass it. */
  private checkSkip(session: RuntimeSession, request: BrowserRequest | undefined): SolverSkip['reason'] | undefined {
    if (!request?.automatic?.checks.length) {
      return 'NEEDS_PERSON';
    }

    if (session.identity.policy === 'fixed') {
      return 'OWN_USER_AGENT';
    }

    return this.siteChecks?.available ? undefined : 'NO_SITE_CHECK_SOLVER';
  }

  /**
   * Passes the checks the site itself asks for in the browsers of the solvers, one operation at a time and whoever waits
   * on screen first. True when no operation is left waiting; false when a person has to go on with the others.
   */
  private async trySiteChecks(entry: RecoveryEntry): Promise<boolean> {
    for (;;) {
      entry.controller.signal.throwIfAborted();
      const waiting = [...entry.waiters.values()].filter(({ browserRequest }) => browserRequest);
      const waiter = waiting.find(({ wait }) => wait.wait === 'interactive') ?? waiting[0];

      if (!waiter) {
        break;
      }

      const reason = this.checkSkip(entry.session, waiter.browserRequest);

      if (reason) {
        this.skipped({ sourceId: entry.session.scope.sourceId, reason });

        return false;
      }

      await this.transition(entry, 'AUTO_SOLVING');

      if (!(await this.trySiteCheck(entry, waiter))) {
        return false;
      }
    }

    this.repeatOperations(entry);
    entry.finished = true;
    this.publish(entry, { state: 'RESOLVED', sessionValidated: false, endReason: 'RESOLVED' });
    await entry.session.setStatus('UNVALIDATED');

    return true;
  }

  /**
   * One operation's check, in the first solver that gets as far as beginning it: the site counts every check that begins
   * and does not end, so a second solver never repeats it. False when only a person is left to try.
   */
  private async trySiteCheck(entry: RecoveryEntry, waiter: Waiter): Promise<boolean> {
    const request = waiter.browserRequest!;
    const signal = waiter.signal ? AbortSignal.any([waiter.signal, entry.controller.signal]) : entry.controller.signal;
    const { sourceId } = entry.session.scope;
    const tried: string[] = [];

    for (;;) {
      const startedAt = this.clock.now();
      let opened: Awaited<ReturnType<SiteCheckBrowsers['open']>>;

      try {
        opened = await this.siteChecks!.open(
          entry.session,
          {
            url: request.url,
            timeoutMs: request.timeoutMs,
            wait: waiter.wait,
            exclude: tried,
            ...(this.language ? { language: this.language } : {}),
          },
          signal,
        );
      } catch (error) {
        entry.controller.signal.throwIfAborted();

        if (!entry.waiters.has(waiter.id)) {
          return true;
        }

        if (!(error instanceof SolverAttemptError)) {
          throw error;
        }

        if (!error.solver) {
          if (!tried.length) {
            this.skipped({ sourceId, reason: 'NO_SITE_CHECK_SOLVER' });
          }

          return false;
        }

        this.report({ sourceId, solver: error.solver, use: 'site-check', outcome: 'failed', durationMs: this.clock.now() - startedAt });
        tried.push(error.solver.id);
        continue;
      }

      const { solver, browser } = opened;
      const report = (outcome: SolverReport['outcome']) =>
        this.report({ sourceId, solver, use: 'site-check', outcome, durationMs: this.clock.now() - startedAt });
      let begun = false;

      try {
        const result = await this.collectAutomatically(request, browser, signal, () => (begun = true));

        // The identity moves before the source goes on, so what it authorizes next belongs to the session as it is then.
        await this.automatic.adoptCheck(entry.session, { userAgent: browser.userAgent, cookies: await browser.cookies() });
        signal.throwIfAborted();
        entry.generation = entry.session.generation;
        report('passed');
        this.retain(entry, waiter.id, request, result);
        entry.waiters.delete(waiter.id);
        waiter.dispose();
        waiter.resolve(result);

        return true;
      } catch (error) {
        entry.controller.signal.throwIfAborted();

        if (!entry.waiters.has(waiter.id)) {
          return true;
        }

        const code = error instanceof SourceError ? error.code : undefined;

        // The site makes this visitor wait, or refuses for a reason nobody could solve: that is the operation's answer.
        if (code === 'SOURCE_LIMITED' || code === 'HTTP_ERROR' || code === 'STALE_SESSION') {
          report(code === 'SOURCE_LIMITED' ? 'limited' : begun ? 'unpassed' : 'failed');

          if (code !== 'HTTP_ERROR' || entry.waiters.size === 1) {
            entry.endReason ??= code === 'STALE_SESSION' ? 'CANCELLED' : 'NO_LONGER_NEEDED';
            this.publish(entry, { lastError: code });

            throw error;
          }

          entry.waiters.delete(waiter.id);
          waiter.dispose();
          this.publish(entry, { lastError: code, operationIds: entry.snapshot.operationIds.filter((id) => id !== waiter.id) });
          waiter.reject(error);

          return true;
        }

        report(begun ? 'unpassed' : 'failed');
        this.publish(entry, { lastError: code ?? 'VALIDATION_FAILED' });

        if (begun) {
          return false;
        }

        tried.push(solver.id);
      } finally {
        await browser.close().catch(() => {});
      }
    }
  }

  /** The valid result of the source's automatic way in [browser]; [begin] runs when it asks to pass a check. */
  private async collectAutomatically(
    request: BrowserRequest,
    browser: SiteCheckBrowser,
    signal: AbortSignal,
    begin: () => void,
  ): Promise<JsonValue> {
    const { checks, collect } = request.automatic!;
    const lost = new AbortController();
    const stop = browser.onLost((reason) => lost.abort(reason));
    const collecting = AbortSignal.any([signal, lost.signal]);
    const ended = new Promise<never>((_, reject) => {
      const abort = () => reject(collecting.reason);

      collecting.addEventListener('abort', abort, { once: true });

      if (collecting.aborted) {
        abort();
      }
    });
    const { page } = browser;

    ended.catch(() => {});

    try {
      const result = await Promise.race([
        collect.call(
          request.automatic,
          {
            goto: (url, inner) => page.goto(url, inner),
            evaluate: (script, argument, inner) => page.evaluate(script, argument, inner),
            pass: async (check, inner) => {
              if (!checks.includes(check)) {
                throw new SourceError('INVALID_ARGUMENT', 'The source did not declare this check of the site');
              }

              begin();

              return page.pass(check, inner);
            },
          },
          collecting,
        ),
        ended,
      ]);

      assertJson(result);

      if (!(await request.validate(result))) {
        throw new SourceError('INVALID_RESPONSE', 'Source browser data did not satisfy its validation criterion');
      }

      return result;
    } finally {
      stop();
    }
  }

  /**
   * Tries the solvers in order until the operations get through with the solution of one: `DONE` when they all did,
   * `BROWSER` when only work that needs the verification browser is left, or what the solvers saw when the site refused
   * them all. A solver that sees no challenge does not end the search, because another browser may bring an identity
   * the site accepts. Sites that refused every solver a short while ago are not tried again.
   */
  private async trySolvers(entry: RecoveryEntry, deadline: { start(): void; stop(): void }): Promise<Refusal | 'DONE' | 'BROWSER'> {
    const signal = entry.controller.signal;
    const recent = this.delivery?.refused(entry.snapshot.origin);

    if (recent) {
      return { solvers: [], opened: true, challenged: recent.challenged };
    }

    const refusal: Refusal = { solvers: [], opened: false, challenged: false };
    const tried: string[] = [];

    for (;;) {
      const startedAt = this.clock.now();
      const attempt = await this.automatic.tryOnce(entry.session, {
        interventionId: entry.id,
        url: entry.url,
        signal,
        priority: () => this.priority(entry),
        remainingMs: () => this.remaining(entry),
        exclude: [...tried],
      });
      const durationMs = this.clock.now() - startedAt;
      const report = (outcome: SolverReport['outcome']) => {
        if (attempt.solver) {
          this.report({ sourceId: entry.session.scope.sourceId, solver: attempt.solver, use: 'challenge', outcome, durationMs });
        }
      };

      entry.generation = entry.session.generation;

      if (attempt.state === 'VALIDATION_REQUIRED') {
        refusal.opened = true;
        refusal.challenged ||= attempt.challenge !== false;

        if (attempt.solver) {
          refusal.solvers.push(attempt.solver);
        }

        deadline.start();
        await this.transition(entry, 'VALIDATING');
        entry.families = new AddressFamilyTrial(entry.session, this.addressFamilies());

        try {
          const done = await this.validateFromEachFamily(entry, entry.families);

          report('resolved');

          return done ? 'DONE' : 'BROWSER';
        } catch (error) {
          signal.throwIfAborted();

          if (!challenged(error)) {
            report('resolved');

            throw error;
          }

          report('refused');

          if (typeof error.details.status === 'number') {
            refusal.status = error.details.status;
          }
        }

        deadline.stop();
      } else {
        report('failed');
      }

      if (!attempt.solver) {
        if (attempt.state === 'INTERVENTION_REQUIRED' && attempt.reason === 'OWN_USER_AGENT') {
          this.skipped({ sourceId: entry.session.scope.sourceId, reason: 'OWN_USER_AGENT' });
        }

        return refusal;
      }

      tried.push(attempt.solver.id);
      await this.transition(entry, 'AUTO_SOLVING');
    }
  }

  /**
   * Lets the solvers that opened the site deliver its pages, when the source allows it, and repeats the operations that
   * wait. True when none is left: those the solver cannot help, such as an image, go on with the verification.
   */
  private async startDelivery(entry: RecoveryEntry, refusal: Refusal): Promise<boolean> {
    if (!refusal.solvers.length || !this.delivery?.allowed) {
      return false;
    }

    this.delivery.start(entry.snapshot.origin, refusal.solvers, refusal.challenged);
    await this.transition(entry, 'VALIDATING');
    const repeated = new Set<string>();

    for (;;) {
      const waiters = [...entry.waiters.values()].filter((waiter) => !waiter.browserRequest && !repeated.has(waiter.id));

      if (!waiters.length) {
        break;
      }

      await Promise.all(waiters.map((waiter) => this.repeatDelivered(entry, waiter)));
      waiters.forEach((waiter) => repeated.add(waiter.id));
      entry.controller.signal.throwIfAborted();
    }

    if (entry.waiters.size) {
      return false;
    }

    entry.finished = true;
    // The session itself still has no access, so nothing declares it ready.
    this.publish(entry, { state: 'RESOLVED', sessionValidated: false, endReason: 'PAGES_DELIVERED' });
    await entry.session.setStatus('UNVALIDATED');

    return true;
  }

  private async repeatDelivered(entry: RecoveryEntry, waiter: Waiter): Promise<void> {
    const signal = waiter.signal ? AbortSignal.any([waiter.signal, entry.controller.signal]) : entry.controller.signal;
    let settle: () => void;

    try {
      const result = await waiter.operation(signal);

      if (!entry.waiters.has(waiter.id)) {
        await discard(result);

        return;
      }

      settle = () => waiter.resolve(result);
    } catch (error) {
      if (challenged(error)) {
        entry.deliveryFailed ||= deliveryFailed(error);

        return;
      }

      settle = () => waiter.reject(error);
    }

    if (entry.waiters.delete(waiter.id)) {
      waiter.dispose();
      settle();
    }
  }

  /**
   * Ends a verification whose site blocks the server and pauses the session's verifications. The browser saw the
   * site without a challenge while the source's requests stayed challenged, so solving one would not help.
   */
  private blocked(entry: RecoveryEntry): SourceError {
    const until = this.clock.now() + SERVER_BLOCKED_PAUSE_MS;

    this.paused.set(entry.session.id, { generation: entry.session.generation, until, delivers: this.delivery?.allowed ?? false });
    entry.endReason = 'SERVER_BLOCKED';

    return this.serverBlocked(until);
  }

  private serverBlocked(pausedUntil: number): SourceError {
    return new SourceError('SERVER_BLOCKED', "The site lets a browser in but refuses the server's requests", { pausedUntil });
  }

  /**
   * Shows the person the address where the challenge appeared. A source's API address often fails to open as a page
   * (an error status or a download), so the site's root page opens instead; the person can still browse from either.
   * When neither opens, the browser cannot show the site and the verification ends.
   */
  private async openPage(entry: RecoveryEntry, browser: RuntimeBrowser, signal: AbortSignal): Promise<void> {
    const root = `${new URL(entry.url).origin}/`;

    for (const address of root === entry.url ? [root] : [entry.url, root]) {
      try {
        await browser.page.goto(address, signal);

        return;
      } catch (error) {
        signal.throwIfAborted();

        if (error instanceof SourceError && error.code === 'BROWSER_LOST') {
          throw error;
        }
      }
    }

    entry.endReason ??= 'BROWSER_FAILED';

    throw new SourceError('BROWSER_FAILED', 'The verification browser could not open the site');
  }

  /** Interactive callers are served first; one is enough to promote a shared attempt. */
  private priority(entry: RecoveryEntry): SolverWaitClass {
    for (const waiter of entry.waiters.values()) {
      if (waiter.wait.wait === 'interactive') {
        return 'interactive';
      }
    }

    return 'background';
  }

  /** Time the attempt is still useful when every caller is bounded; otherwise unbounded. */
  private remaining(entry: RecoveryEntry): number | undefined {
    let latest = 0;

    for (const waiter of entry.waiters.values()) {
      if (waiter.wait.wait !== 'interactive' || waiter.wait.deadline === undefined) {
        return undefined;
      }

      latest = Math.max(latest, waiter.wait.deadline);
    }

    return entry.waiters.size ? Math.max(1, latest - this.clock.now()) : undefined;
  }

  /**
   * Ends the verifications of [sessionId] (all of them without it): the context closes when the runner stops or
   * reloads the source ([reason] `RUNNER_STOPPED`), or the session changes identity (`CANCELLED`).
   */
  async close(sessionId?: string, reason: InterventionEndReason = 'RUNNER_STOPPED'): Promise<void> {
    const entries = [...this.entries.values()].filter((entry) => !sessionId || entry.session.id === sessionId);

    for (const entry of entries) {
      this.end(entry, reason, new SourceError('CANCELLED', 'Recovery context was closed'));
    }

    await Promise.all(entries.map((entry) => entry.done));

    for (const [id, result] of this.results) {
      if (!sessionId || result.sessionId === sessionId) {
        this.results.delete(id);
      }
    }
  }
}
