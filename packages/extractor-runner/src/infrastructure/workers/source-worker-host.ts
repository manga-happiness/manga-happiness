import { SourceError, UnsupportedCapabilityError } from '@manga-happiness/extractor-sdk';
import type { AutomaticCheckPage, BrowserPage, FetchDestination, JsonObject, JsonValue, SiteCheck } from '@manga-happiness/extractor-sdk';
import { RunnerError } from '../../domain/models/runtime/runner-error.js';
import { fromThreadError } from '../../domain/services/wire-errors.js';
import type { ThreadError } from '../../domain/models/runtime/thread-error.js';
import type { ReferenceChanges } from '../../application/models/reference-changes.js';
import type { SourceBinding } from '../../application/models/source-binding.js';
import type { ProxiedResponse } from '../../application/models/proxied-response.js';
import type { ProcessLog } from '../../application/ports/process-log.js';
import type { RpcPort } from './rpc-port.js';
import { Transfer } from './transfer.js';
import type { WorkerHost } from './worker-host.js';

interface OpenBody {
  worker: number;
  reader: ReadableStreamDefaultReader<Uint8Array>;
  usedAt: number;
}

/**
 * A page a worker drives. The one of a site check is told apart by how it was opened, never by its methods: the pages of
 * a relayed browser have those of both.
 */
type OpenPage = { worker: number; observers: Map<string, () => void> } & (
  { check: false; page: BrowserPage & { decide?(decision: string, abort: boolean): void } } | { check: true; page: AutomaticCheckPage }
);

/** Bodies nobody reads for this long are cancelled, so an abandoned response never holds a socket. */
const BODY_IDLE_MS = 120000;

/**
 * The main-thread side of every worker proxy: HTTP through the binding's own transport and request
 * gates, response bodies read on demand, browser verification, challenge recovery and pages.
 */
export class SourceWorkerHost implements WorkerHost {
  private ports = new Map<number, RpcPort>();
  private bodies = new Map<number, OpenBody>();
  private pages = new Map<number, OpenPage>();
  private nextBody = 1;
  /** Response chunks handed to workers; a relayed image does not add to it. */
  chunksToWorkers = 0;
  private nextPage = 1;
  private sweeper: ReturnType<typeof setInterval>;

  constructor(
    private readonly bindings: (key: string) => SourceBinding | undefined,
    private readonly log: ProcessLog,
    private readonly now: () => number = Date.now,
  ) {
    this.sweeper = setInterval(() => this.sweep(), 30000);
    this.sweeper.unref();
  }

  attach(worker: number, rpc: RpcPort): void {
    this.ports.set(worker, rpc);
    rpc.handle('http.request', (value, signal) => this.request(worker, value, signal));
    rpc.handle('body.read', (value) => this.read((value as { body: number }).body));
    rpc.handle('body.cancel', (value) => this.cancel((value as { body: number }).body));
    rpc.handle('browser.resolve', (value, signal) => this.resolve(worker, rpc, value, signal));
    rpc.handle('browser.run', (value, signal) => this.run(worker, rpc, value, signal));
    rpc.handle('browser.result', (value) => this.result(value));
    rpc.handle('recovery.recover', (value, signal) => this.recover(rpc, value, signal));
    rpc.handle('page.call', (value, signal) => this.pageCall(worker, rpc, value, signal));
    rpc.handle('references', (value) => {
      const { binding, changes } = value as { binding: string; changes: ReferenceChanges };

      this.binding(binding).references.apply(changes);
    });
    rpc.handle('page.decision', (value) => {
      const { page, decision, abort } = value as { page: number; decision: string; abort: boolean };

      const open = this.pages.get(page);

      if (open && !open.check) {
        open.page.decide?.(decision, abort);
      }
    });
  }

  detach(worker: number): void {
    this.ports.delete(worker);

    for (const [id, body] of this.bodies) {
      if (body.worker === worker) {
        void this.cancel(id);
      }
    }

    for (const [id, page] of this.pages) {
      if (page.worker === worker) {
        this.releasePage(id);
      }
    }
  }

  /** Takes a body over for direct streaming; the worker can no longer read it. */
  claim(body: number): ReadableStreamDefaultReader<Uint8Array> | undefined {
    const open = this.bodies.get(body);

    this.bodies.delete(body);

    return open?.reader;
  }

  close(): void {
    clearInterval(this.sweeper);

    for (const id of [...this.bodies.keys()]) {
      void this.cancel(id);
    }
  }

  private binding(key: string): SourceBinding {
    const binding = this.bindings(key);

    if (!binding) {
      throw new RunnerError('SOURCE_NOT_LOADED', 409, 'Source revision is not loaded');
    }

    return binding;
  }

  private async request(worker: number, value: unknown, signal: AbortSignal): Promise<ProxiedResponse> {
    const {
      binding: key,
      request,
      policy,
    } = value as {
      binding: string;
      request: {
        url: string;
        method?: string;
        headers?: Record<string, string>;
        body?: ArrayBuffer;
        timeoutMs?: number;
        redirect?: 'follow' | 'error';
        destination?: FetchDestination;
        initiator?: string;
        priority: 'interactive' | 'background';
      };
      policy?: { requestsPerSecond: number; hosts?: string[] };
    };
    const { context } = this.binding(key);
    const transport = policy && context.httpPolicies ? context.httpPolicies.limit(context.http, context.clock, policy) : context.http;
    const response = await transport.request({
      url: request.url,
      ...(request.method ? { method: request.method } : {}),
      ...(request.headers ? { headers: request.headers } : {}),
      ...(request.body ? { body: new Uint8Array(request.body) } : {}),
      ...(request.timeoutMs !== undefined ? { timeoutMs: request.timeoutMs } : {}),
      ...(request.redirect ? { redirect: request.redirect } : {}),
      // Only the destinations the SDK knows: the worker's values cross a thread boundary.
      ...(request.destination && ['document', 'empty', 'image'].includes(request.destination) ? { destination: request.destination } : {}),
      ...(typeof request.initiator === 'string' ? { initiator: request.initiator } : {}),
      priority: request.priority,
      signal,
    });
    let body: number | null = null;

    if (response.body) {
      body = this.nextBody++;
      this.bodies.set(body, { worker, reader: response.body.getReader(), usedAt: this.now() });
    }

    return {
      status: response.status,
      statusText: response.statusText,
      headers: [...response.headers],
      url: response.url || request.url,
      body,
    };
  }

  private async read(id: number): Promise<unknown> {
    const body = this.bodies.get(id);

    if (!body) {
      return { done: true };
    }

    body.usedAt = this.now();
    const chunk = await body.reader.read();

    if (chunk.done) {
      this.bodies.delete(id);

      return { done: true };
    }

    const buffer = chunk.value.slice().buffer;

    this.chunksToWorkers++;

    return new Transfer({ done: false, chunk: buffer }, [buffer]);
  }

  private async cancel(id: number): Promise<null> {
    const body = this.bodies.get(id);

    this.bodies.delete(id);
    await body?.reader.cancel().catch(() => {});

    return null;
  }

  private sweep(): void {
    const limit = this.now() - BODY_IDLE_MS;

    for (const [id, body] of this.bodies) {
      if (body.usedAt < limit) {
        void this.cancel(id);
      }
    }
  }

  private async resolve(worker: number, rpc: RpcPort, value: unknown, signal: AbortSignal): Promise<unknown> {
    const {
      binding: key,
      request,
      collect,
      validate,
      automatic,
    } = value as {
      binding: string;
      request: { url: string; origin: string; reason: string; reference: JsonObject; timeoutMs: number; operationId?: string };
      collect: number;
      validate: number;
      automatic?: { checks: SiteCheck[]; collect: number };
    };
    const binding = this.binding(key);
    const browser = binding.context.browser;

    if (!browser) {
      throw new UnsupportedCapabilityError('browser');
    }

    const collecting = async (callback: number, opened: Pick<OpenPage, 'check' | 'page'>, running: AbortSignal) => {
      const id = this.nextPage++;

      this.pages.set(id, { ...opened, worker, observers: new Map() } as OpenPage);

      try {
        return (await rpc.call('callback', { id: callback, args: [id] }, running)) as never;
      } finally {
        this.releasePage(id);
      }
    };

    try {
      return await browser.resolve({
        ...request,
        signal,
        collect: (page, running) => collecting(collect, { check: false, page }, running),
        validate: async (result) => (await rpc.call('callback', { id: validate, args: [result] })) === true,
        ...(automatic
          ? {
              automatic: {
                checks: automatic.checks,
                collect: (page, running) => collecting(automatic.collect, { check: true, page }, running),
              },
            }
          : {}),
      });
    } finally {
      this.announceSession(rpc, binding);
    }
  }

  /**
   * A verification may give the session another identity in the middle of an operation. The worker learns it before the
   * answer, so what the source authorizes next is bound to the session as it is now.
   */
  private announceSession(rpc: RpcPort, binding: SourceBinding): void {
    const { id, generation } = binding.context.session;

    rpc.notify('session', { binding: binding.key, id, generation });
  }

  /**
   * An automatic browser task of a source that declares `browserAutomation`: the session's browser
   * capability queues and opens the browser, and the worker runs the source's function with its page.
   */
  private async run(worker: number, rpc: RpcPort, value: unknown, signal: AbortSignal): Promise<unknown> {
    const {
      binding: key,
      task,
      run,
    } = value as {
      binding: string;
      task: { url: string; origin: string; reason: string; timeoutMs: number; operationId?: string };
      run: number;
    };
    const binding = this.binding(key);

    if (binding.worker.manifest.capabilities.browserAutomation !== true) {
      throw new UnsupportedCapabilityError('browserAutomation');
    }

    const browser = binding.context.browser;

    if (!browser?.run) {
      throw new SourceError('BROWSER_UNAVAILABLE', 'This runner cannot open automatic browsers');
    }

    return browser.run({
      ...task,
      signal,
      run: async (page, running) => {
        const id = this.nextPage++;

        this.pages.set(id, { check: false, worker, page, observers: new Map() });

        try {
          return (await rpc.call('callback', { id: run, args: [id] }, running)) as JsonValue;
        } finally {
          this.releasePage(id);
        }
      },
    });
  }

  private async result(value: unknown): Promise<unknown> {
    const { binding: key, operationId, reference } = value as { binding: string; operationId: string; reference: JsonObject };

    return (await this.binding(key).context.browser?.getResult?.(operationId, reference)) ?? null;
  }

  private async recover(rpc: RpcPort, value: unknown, signal: AbortSignal): Promise<unknown> {
    const {
      binding: key,
      error,
      retry,
      operationId,
    } = value as {
      binding: string;
      error: ThreadError;
      retry: number;
      operationId?: string;
    };
    const binding = this.binding(key);
    const recovery = binding.context.recovery;
    const failure = fromThreadError(error);

    if (!recovery || !(failure instanceof SourceError)) {
      throw failure;
    }

    if (failure.code === 'CHALLENGE') {
      const { challengeSignal, status } = failure.details;
      const evidence = challengeSignal === 'cf-mitigated' || challengeSignal === 'interstitial' ? challengeSignal : 'source';

      if (evidence === 'source' && typeof status === 'number' && Number.isInteger(status) && status >= 400 && status < 600) {
        throw new SourceError('HTTP_ERROR', 'Source HTTP request failed without evidence of a challenge', failure.details);
      }

      this.log.write({
        level: 'warn',
        message: `Source requested challenge recovery (${evidence})`,
        ctx: { source: binding.sourceId, ...(operationId ? { op: operationId } : {}) },
        tags: {
          evidence,
          ...(typeof status === 'number' && Number.isInteger(status) && status >= 100 && status < 600 ? { status: String(status) } : {}),
        },
      });
    }

    try {
      return await recovery.recover(failure, (retrying) => rpc.call('callback', { id: retry, args: [] }, retrying), {
        signal,
        ...(operationId ? { operationId } : {}),
      });
    } finally {
      this.announceSession(rpc, binding);
    }
  }

  private async pageCall(worker: number, rpc: RpcPort, value: unknown, signal: AbortSignal): Promise<unknown> {
    const { page: id, call } = value as {
      page: number;
      call: {
        action: string;
        url?: string;
        script?: string;
        argument?: JsonValue;
        check?: SiteCheck;
        observer?: string;
        filter?: { urlPrefix: string; maxBodyBytes?: number; maxResponses?: number };
      };
    };
    const open = this.pages.get(id);

    if (!open || open.worker !== worker) {
      throw new RunnerError('BROWSER_LOST', 409, 'The browser page is no longer available');
    }

    const { page } = open;

    switch (call.action) {
      case 'goto':
        await page.goto(call.url!, signal);

        return {};
      case 'evaluate':
        if (!page.evaluate || typeof call.script !== 'string') {
          throw new UnsupportedCapabilityError('evaluate');
        }

        return { value: await page.evaluate(call.script, call.argument, signal) };
      case 'pass':
        if (!open.check || !call.check) {
          throw new UnsupportedCapabilityError('siteChecks');
        }

        return { passed: await open.page.pass(call.check, signal) };
    }

    // The browser of a site check observes nothing: a source records what it needs with its own script.
    if (open.check) {
      throw new UnsupportedCapabilityError(call.action);
    }

    switch (call.action) {
      case 'imageUrls':
        return { urls: await open.page.imageUrls() };
      case 'observeResources':
        open.observers.set(
          call.observer!,
          open.page.observeResources((observation) => {
            rpc.notify('observation', { observer: Number(call.observer), observation, page: id });
          }),
        );

        return {};
      case 'observeResponses':
        if (!open.page.observeResponses) {
          throw new UnsupportedCapabilityError('observeResponses');
        }

        open.observers.set(
          call.observer!,
          open.page.observeResponses(call.filter!, (observation) => {
            rpc.notify('observation', { observer: Number(call.observer), observation, page: id });
          }),
        );

        return {};
      case 'unobserve':
        open.observers.get(call.observer!)?.();
        open.observers.delete(call.observer!);

        return {};
      default:
        throw new RunnerError('INVALID_ARGUMENT', 400, 'Unknown page call');
    }
  }

  private releasePage(id: number): void {
    const page = this.pages.get(id);

    this.pages.delete(id);

    for (const stop of page?.observers.values() ?? []) {
      stop();
    }
  }
}
