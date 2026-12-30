import { resolvePreferences } from '@manga-happiness/extractor-sdk';
import type { JsonObject, PreferenceDefinition } from '@manga-happiness/extractor-sdk';
import { CONTRACT_LEVELS, LEVEL_1_2, LEVEL_1_4, levelAtLeast } from '@manga-happiness/runtime-protocol';
import type { JsonValue, OperationSnapshot, RunnerRequest, SourceInfo } from '@manga-happiness/runtime-protocol';
import type { RunnerOptions } from './runner-options.js';
import type { ProcessLog } from '../application/ports/process-log.js';
import { RevisionRegistry } from '../infrastructure/sources/revision-registry.js';
import { DeliveryFiles } from '../infrastructure/deliveries/delivery-files.js';
import { RelayBrowserController } from '../infrastructure/relay/relay-browser-controller.js';
import { RelaySiteCheckBrowsers } from '../infrastructure/relay/relay-site-check-browsers.js';
import { RelaySolverClient } from '../infrastructure/relay/relay-solver-client.js';
import { UnavailableBrowserController } from '../infrastructure/relay/unavailable-browser-controller.js';
import { WorkerPool } from '../infrastructure/workers/worker-pool.js';
import { SourceLogBudget } from '../infrastructure/logging/source-log-budget.js';
import { SourceWorkerHost } from '../infrastructure/workers/source-worker-host.js';
import { SourceOperationService } from '../application/services/source-operation-service.js';
import { SessionService } from '../application/services/session-service.js';
import { RunnerError } from '../domain/models/runtime/runner-error.js';

/**
 * One generation of the runner: loaded revisions, the worker pool, operations and session
 * projections. The stdio host is its only caller.
 */
export class Runner {
  private readonly registry: RevisionRegistry;
  private readonly pool: WorkerPool;
  private readonly host: SourceWorkerHost;
  private readonly operations: SourceOperationService;
  private readonly sessions: SessionService;
  private readonly polling: ReturnType<typeof setInterval>;
  private readonly budget: SourceLogBudget;
  private closed = false;

  constructor(private readonly options: RunnerOptions) {
    const now = options.now ?? Date.now;
    const deliveries = new DeliveryFiles(options.runtimeDirectory);
    const log: ProcessLog = options.records ?? { write: (record) => options.log(record.message) };

    this.host = new SourceWorkerHost((key) => this.registry.binding(key), log, now);
    this.budget = new SourceLogBudget(log, now);
    this.pool = new WorkerPool({
      script: options.workerScript ?? new URL('./worker/source-worker.js', import.meta.url),
      packagesRoot: options.packagesRoot,
      host: this.host,
      workers: options.workers,
      resourceLimits: { maxOldGenerationSizeMb: 512 },
      log: this.budget,
    });
    this.registry = new RevisionRegistry({
      packagesRoot: options.packagesRoot,
      runtimeDirectory: options.runtimeDirectory,
      executor: this.pool,
      log,
      browser: options.relay ? new RelayBrowserController(options.relay, deliveries) : new UnavailableBrowserController(),
      ...(options.relay
        ? {
            solver: new RelaySolverClient(options.relay, deliveries, now),
            siteChecks: new RelaySiteCheckBrowsers(options.relay, deliveries, now),
          }
        : {}),
      ...(options.openContext ? { openContext: options.openContext } : {}),
      waitOf: (operationId) => this.operations.waitOf(operationId),
      ...(options.userAgent ? { userAgent: options.userAgent } : {}),
      ...(options.pageDeliverySources ? { pageDeliverySources: options.pageDeliverySources } : {}),
      onBinding: (binding) => this.sessions.track(binding),
      onClosed: (binding) => this.sessions.forget(binding),
      onRevoking: (sourceId, revision) => this.operations.revoke(sourceId, revision),
    });
    this.operations = new SourceOperationService({
      bindings: this.registry,
      executor: this.pool,
      events: options.events,
      images: options.images,
      claimBody: (body) => this.host.claim(body),
      onSettled: () => this.sessions.refresh(),
      onUnexpected: (method, origin) => options.log(`Operation ${method} failed outside the typed errors: ${origin}`),
      now,
      retention: options.retentionMs ?? 300000,
      maximum: options.maxOperations ?? 256,
      ...(options.defaultTimeoutMs !== undefined ? { defaultTimeoutMs: options.defaultTimeoutMs } : {}),
      ...(options.level ? { level: options.level } : {}),
    });
    this.sessions = new SessionService(
      options.events,
      (snapshot) => this.operations.applyIntervention(snapshot),
      now,
      300000,
      levelAtLeast(options.level ?? CONTRACT_LEVELS[CONTRACT_LEVELS.length - 1]!, LEVEL_1_4),
    );
    this.polling = setInterval(() => {
      this.budget.flush();
      this.sessions.refresh();
      this.sessions.prune();
      this.operations.prune();
    }, 250);
    this.polling.unref();
  }

  /** Operations that have not settled. */
  get activeOperations(): number {
    return this.operations.active;
  }

  get workers(): number {
    return this.pool.size;
  }

  /** Counters for diagnostics and tests; never payload values. */
  diagnostics(): { bodyChunksToWorkers: number } {
    return { bodyChunksToWorkers: this.host.chunksToWorkers };
  }

  resize(workers: number): void {
    this.pool.resize(workers);
  }

  sources(): SourceInfo[] {
    return this.registry.sources();
  }

  submit(value: unknown): Promise<OperationSnapshot> {
    this.assertOpen();

    return this.operations.submit(value);
  }

  cancel(operationId: string): void {
    this.operations.cancel(operationId);
  }

  cancelIntervention(id: string): void {
    this.sessions.cancelIntervention(id);
  }

  /** Answers one backend request with the data of its `reply`. */
  async request(request: RunnerRequest): Promise<JsonValue> {
    this.assertOpen();

    switch (request.of) {
      case 'preferences':
        return this.preferences(request.sourceId, request.revision);
      case 'save-preferences':
        return this.preferences(request.sourceId, request.revision, request.values);
      case 'configure-session': {
        // Following the shared User-Agent again takes the one the runner has, whatever the request carries.
        const shared = request.identity.policy === 'allow-joint-update' ? this.registry.userAgent : undefined;
        const command = shared ? { ...request, identity: { ...request.identity, userAgent: shared } } : request;

        return (await this.sessions.configure(command)) as unknown as JsonValue;
      }
      case 'retry-session':
        return (await this.sessions.retry(request)) as unknown as JsonValue;
      case 'retry-source': {
        // A generation opens a session only when its source runs; a retry may come first.
        const binding = await this.registry.open(request.sourceId, request.revision);
        const session = binding.context.session;

        return (await this.sessions.retry({
          t: 'request',
          rid: request.rid,
          of: 'retry-session',
          sessionId: session.id,
          expectedGeneration: session.generation,
        })) as unknown as JsonValue;
      }
      case 'load-revision': {
        const source = this.forLevel(await this.registry.load(request));

        return { sourceId: source.id, revision: source.sourceRevision, source } as unknown as JsonValue;
      }
      case 'revoke-revision':
        await this.registry.revoke(request.sourceId, request.revision, request.uninstall);

        return { sourceId: request.sourceId, revision: request.revision };
      case 'usage':
        return { revisions: await this.registry.usage() };
      case 'configure':
        this.pool.resize(request.settings.workers);
        this.registry.configurePageDelivery(request.settings.pageDeliverySources ?? []);

        if (request.settings.userAgent) {
          await this.registry.configureUserAgent(request.settings.userAgent);
          this.sessions.refresh();
        }

        return request.settings as unknown as JsonValue;
      case 'configure-network':
        await this.registry.configureNetwork(request.routes, (sourceId) => this.operations.invalidateNetwork(sourceId));

        return {};
    }
  }

  async close(): Promise<void> {
    if (this.closed) {
      return;
    }

    this.closed = true;
    clearInterval(this.polling);
    this.operations.abortAll();
    this.sessions.unsubscribeAll();

    try {
      await this.registry.close();
    } finally {
      this.host.close();
      await this.pool.close();
      this.operations.clear();
      this.sessions.clear();
    }
  }

  /** Definitions come from the source (in a worker); values are resolved and kept here. */
  private async preferences(sourceId: string, revision: string, values?: JsonObject): Promise<JsonValue> {
    const binding = await this.registry.open(sourceId, revision);
    const definitions = binding.worker.manifest.capabilities.preferences
      ? ((
          await this.pool.execute(
            {
              operationId: `preferences:${sourceId}`,
              method: 'getPreferences',
              input: {},
              binding: binding.worker,
              interactive: true,
              offline: false,
              references: [],
              deadline: Date.now() + 30000,
            },
            AbortSignal.timeout(30000),
          )
        ).value as unknown as PreferenceDefinition[])
      : [];
    const current = values ?? this.registry.preferences(sourceId, revision);
    const resolved = resolvePreferences(definitions, current) as JsonObject;

    if (values !== undefined) {
      this.registry.setPreferences(sourceId, revision, resolved);
    }

    return { sourceId, values: resolved, definitions } as unknown as JsonValue;
  }

  /** [source] as the agreed level knows it: before 1.2 no source declares `browserAutomation`. */
  private forLevel(source: SourceInfo): SourceInfo {
    if (levelAtLeast(this.options.level ?? CONTRACT_LEVELS[CONTRACT_LEVELS.length - 1]!, LEVEL_1_2)) {
      return source;
    }

    const capabilities = { ...source.capabilities };

    delete capabilities.browserAutomation;

    return { ...source, capabilities };
  }

  private assertOpen(): void {
    if (this.closed) {
      throw new RunnerError('UNAVAILABLE', 503, 'Runtime is shutting down');
    }
  }
}
