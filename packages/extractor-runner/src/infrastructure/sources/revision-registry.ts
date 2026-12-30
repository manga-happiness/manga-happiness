import { createHash } from 'node:crypto';
import { lstat, readFile, realpath, rm } from 'node:fs/promises';
import { relative, resolve, sep } from 'node:path';
import {
  AtomicFileSessionStore,
  BrowserAdmission,
  createStandaloneContext,
  SOLVER_QUEUE_MAX_LIMIT,
  SolverQueue,
} from '@manga-happiness/source-runtime';
import type { StandaloneContext } from '@manga-happiness/source-runtime';
import { declaresManifest, packageDeclarationPath, SourceRevisionLeases } from '@manga-happiness/source-packages';
import { parseSourceManifest, sourceContractSupport } from '@manga-happiness/extractor-sdk';
import type { JsonObject } from '@manga-happiness/extractor-sdk';
import type { RevisionLoad, SourceInfo, SourceNetworkRoute } from '@manga-happiness/runtime-protocol';
import { proxyUrl } from '../relay/proxy-identity.js';
import { solverRecord, solverSkipRecord } from '../logging/solver-records.js';
import type { RegistryOptions } from './registry-options.js';
import { BindingReferences } from './binding-references.js';
import type { SourceBindings } from '../../application/ports/source-bindings.js';
import type { SourceBinding } from '../../application/models/source-binding.js';
import type { WorkerBinding } from '../../application/models/worker-binding.js';
import { RunnerError } from '../../domain/models/runtime/runner-error.js';

const HASH = /^[a-f0-9]{64}$/;
const HTTP_METHODS = new Set(['GET', 'HEAD', 'POST', 'PUT', 'PATCH', 'DELETE', 'OPTIONS', 'CONNECT', 'TRACE']);

interface LoadedRevision {
  load: RevisionLoad;
  directory: string;
  preferences: JsonObject;
  preferencesVersion: number;
}

/**
 * Revisions the backend loaded in this generation, read from the immutable package store, and
 * the main-thread binding of each. Source code itself is imported only by workers.
 */
export class RevisionRegistry implements SourceBindings {
  private readonly browserAdmission = new BrowserAdmission(1);
  /** The backend owns the solver queue; locally every resolution just goes to it. */
  readonly solverQueue = new SolverQueue(SOLVER_QUEUE_MAX_LIMIT);
  private loaded = new Map<string, LoadedRevision>();
  private bindings = new Map<string, Promise<SourceBinding>>();
  private settled = new Map<string, SourceBinding>();
  private changing = new Set<string>();
  private routes = new Map<string, SourceNetworkRoute>();
  private updatingNetwork = Promise.resolve();
  private closed = false;
  private sharedUserAgent: string | undefined;
  /** Sources whose pages a solver may deliver; read at each use, so a change applies to open sessions. */
  private pageDeliverySources: ReadonlySet<string>;

  constructor(private readonly options: RegistryOptions) {
    this.sharedUserAgent = options.userAgent;
    this.pageDeliverySources = new Set(options.pageDeliverySources);
  }

  configurePageDelivery(sources: readonly string[]): void {
    this.pageDeliverySources = new Set(sources);
  }

  /** The User-Agent of the challenge browser, shared by sessions without one of their own or of a solver. */
  get userAgent(): string | undefined {
    return this.sharedUserAgent;
  }

  /**
   * Applies a new shared User-Agent: open sessions that follow it change their identity in place (a new
   * generation without cookies, which only worked with the old one); sessions with their own or a solver's keep it.
   */
  async configureUserAgent(userAgent: string): Promise<void> {
    if (userAgent === this.sharedUserAgent) {
      return;
    }

    this.sharedUserAgent = userAgent;

    for (const binding of [...this.settled.values()]) {
      const session = binding.context.session;

      if (session.userAgentOrigin === 'SOLVER') {
        await session.rebase(userAgent);
        continue;
      }

      if (session.identity.policy === 'fixed' || session.identity.userAgent === userAgent) {
        continue;
      }

      try {
        await binding.context.controls.configure({
          expectedGeneration: session.generation,
          userAgent,
          policy: 'allow-joint-update',
          replaceCookies: true,
        });
        binding.references.clear();
      } catch {
        // A session changing its identity right now takes the shared User-Agent when it opens again.
      }
    }
  }

  configureNetwork(routes: SourceNetworkRoute[], invalidate: (sourceId: string) => void): Promise<void> {
    const next = new Map(routes.map((route) => [route.sourceId, route]));

    if (next.size !== routes.length) {
      throw new RunnerError('INVALID_ARGUMENT', 400, 'Duplicate source routes');
    }

    const update = this.updatingNetwork
      .catch(() => {})
      .then(async () => {
        const previous = this.routes;

        this.routes = next;

        for (const [sourceId, loaded] of this.loaded) {
          if (previous.get(sourceId)?.routeId !== next.get(sourceId)?.routeId) {
            const route = next.get(sourceId);
            const revision = loaded.load.revision;
            const wasOpen = this.bindings.has(this.key(sourceId, revision));

            invalidate(sourceId);
            await this.release(sourceId, revision);

            if (wasOpen && route && this.loaded.get(sourceId) === loaded && !this.changing.has(sourceId)) {
              await this.openBinding(sourceId, revision, loaded, route);
            }
          }
        }
      });

    this.updatingNetwork = update;

    return update;
  }

  sources(): SourceInfo[] {
    return [...this.loaded.values()].map(({ load }) => ({
      id: load.manifest.id,
      name: load.manifest.name,
      language: load.manifest.language,
      version: load.manifest.version,
      capabilities: { ...load.manifest.capabilities },
      sourceRevision: load.revision,
    }));
  }

  /**
   * Loads a revision from `<root>/<hash>/files`: confinement, no links, declaration and manifest,
   * then a worker imports it and checks its exports. A different loaded revision of the same
   * source is drained and replaced.
   */
  async load(command: RevisionLoad): Promise<SourceInfo> {
    this.assertOpen();
    const manifest = parseSourceManifest(command.manifest);

    if (manifest.id !== command.sourceId) {
      throw new RunnerError('IDENTITY_CONFLICT', 409, 'Manifest belongs to another source');
    }

    if (!sourceContractSupport.manifestVersions.includes(manifest.manifestVersion)) {
      throw new RunnerError('INCOMPATIBLE_SOURCE_CONTRACT', 422, 'Unsupported source manifest version');
    }

    const current = this.loaded.get(command.sourceId);

    if (current?.load.revision === command.revision && current.load.hash === command.hash) {
      return this.sources().find((source) => source.id === command.sourceId)!;
    }

    if (this.changing.has(command.sourceId)) {
      throw new RunnerError('SOURCE_OPERATION_CONFLICT', 409, 'A source operation is in progress');
    }

    this.changing.add(command.sourceId);

    try {
      const directory = await this.directory(command.hash);
      const declaration: unknown = JSON.parse(await readFile(resolve(directory, packageDeclarationPath(command.packageVersion)), 'utf8'));

      if (!declaresManifest(command.packageVersion, declaration, manifest)) {
        throw new RunnerError('INVALID_SOURCE_PACKAGE', 422, 'Stored package does not declare this manifest');
      }

      const loaded: LoadedRevision = {
        load: structuredClone(command),
        directory,
        preferences: structuredClone(command.preferences ?? {}),
        preferencesVersion: 1,
      };

      await this.options.executor.verify(this.workerBinding('verify', loaded, { id: 'verify', generation: 1 }));

      if (current) {
        await this.release(command.sourceId, current.load.revision);
      }

      this.loaded.set(command.sourceId, loaded);

      return this.sources().find((source) => source.id === command.sourceId)!;
    } finally {
      this.changing.delete(command.sourceId);
    }
  }

  /** Cancels, drains and closes a revision; uninstalling also deletes the source's runtime state. */
  async revoke(sourceId: string, revision: string, uninstall: boolean, signal?: AbortSignal): Promise<void> {
    const current = this.loaded.get(sourceId);

    if (current && current.load.revision !== revision) {
      throw new RunnerError('STALE_SOURCE_REVISION', 409, 'Another revision of the source is loaded');
    }

    if (this.changing.has(sourceId)) {
      throw new RunnerError('SOURCE_OPERATION_CONFLICT', 409, 'A source operation is in progress');
    }

    this.changing.add(sourceId);

    try {
      this.options.onRevoking?.(sourceId, revision);
      await this.release(sourceId, revision, signal);
      this.loaded.delete(sourceId);

      if (uninstall) {
        await this.purge(sourceId);
      }
    } finally {
      this.changing.delete(sourceId);
    }
  }

  /** Current preferences of a loaded revision; a change makes workers rebuild their instance. */
  preferences(sourceId: string, revision: string): JsonObject {
    return structuredClone(this.revision(sourceId, revision).preferences);
  }

  setPreferences(sourceId: string, revision: string, values: JsonObject): void {
    const loaded = this.revision(sourceId, revision);

    if (JSON.stringify(loaded.preferences) === JSON.stringify(values)) {
      return;
    }

    loaded.preferences = structuredClone(values);
    loaded.preferencesVersion++;
    const binding = this.settled.get(this.key(sourceId, revision));

    if (binding) {
      binding.worker = this.workerBinding(binding.key, loaded, binding.worker.session);
      binding.context.preferences = structuredClone(values);
    }
  }

  async open(sourceId: string, revision: string): Promise<SourceBinding> {
    this.assertOpen();
    await this.updatingNetwork;
    const route = this.routes.get(sourceId);

    if (!route) {
      throw new RunnerError('RUNTIME_UNAVAILABLE', 503, 'Source network route is unavailable');
    }

    if (!this.sharedUserAgent) {
      throw new RunnerError('RUNTIME_UNAVAILABLE', 503, 'Shared User-Agent is unavailable');
    }

    if (this.changing.has(sourceId)) {
      throw new RunnerError('SOURCE_UPDATE_IN_PROGRESS', 409, 'Source revision is changing');
    }

    const loaded = this.revision(sourceId, revision);

    return this.openBinding(sourceId, revision, loaded, route);
  }

  private openBinding(sourceId: string, revision: string, loaded: LoadedRevision, route: SourceNetworkRoute): Promise<SourceBinding> {
    const key = this.key(sourceId, revision);
    const existing = this.bindings.get(key);

    if (existing) {
      return existing.then((binding) => this.refresh(binding, loaded));
    }

    const opening = (async () => {
      const context = await this.context(sourceId, loaded.load.manifest.language, route);

      if (this.routes.get(sourceId)?.routeId !== route.routeId) {
        await context.close();

        throw new RunnerError('SESSION_INVALIDATED', 503, 'Source network route changed');
      }

      const binding: SourceBinding = {
        key,
        sourceId,
        revision,
        context,
        leases: new SourceRevisionLeases(),
        references: new BindingReferences(),
        worker: this.workerBinding(key, loaded, { id: context.session.id, generation: context.session.generation }),
      };

      this.settled.set(key, binding);
      this.options.onBinding?.(binding);

      return binding;
    })();

    this.bindings.set(key, opening);
    opening.catch(() => {
      if (this.bindings.get(key) === opening) {
        this.bindings.delete(key);
      }
    });

    return opening;
  }

  binding(key: string): SourceBinding | undefined {
    return this.settled.get(key);
  }

  async usage() {
    return [...this.settled.values()].map((binding) => ({
      sourceId: binding.sourceId,
      sourceRevision: binding.revision,
      activeLeases: binding.leases.active,
      draining: this.changing.has(binding.sourceId),
    }));
  }

  async close(): Promise<void> {
    if (this.closed) {
      return;
    }

    this.closed = true;
    const results = await Promise.allSettled(
      [...this.settled.values()].map(async (binding) => {
        binding.leases.stopAdmissions();
        binding.leases.revoke();
        await binding.context.close();
        this.options.onClosed?.(binding);
      }),
    );

    this.settled.clear();
    this.bindings.clear();

    if (results.some((result) => result.status === 'rejected')) {
      throw new Error('A source context did not close cleanly');
    }
  }

  private refresh(binding: SourceBinding, loaded: LoadedRevision): SourceBinding {
    const session = binding.context.session;

    binding.worker = this.workerBinding(binding.key, loaded, { id: session.id, generation: session.generation });

    return binding;
  }

  private workerBinding(key: string, loaded: LoadedRevision, session: { id: string; generation: number }): WorkerBinding {
    return {
      key,
      sourceId: loaded.load.sourceId,
      revision: loaded.load.revision,
      directory: loaded.directory,
      manifest: loaded.load.manifest,
      packageVersion: loaded.load.packageVersion,
      preferences: structuredClone(loaded.preferences),
      preferencesVersion: loaded.preferencesVersion,
      session,
      browser: true,
      recovery: true,
    };
  }

  private revision(sourceId: string, revision: string): LoadedRevision {
    const loaded = this.loaded.get(sourceId);

    if (!loaded) {
      throw new RunnerError('SOURCE_NOT_LOADED', 409, 'Source revision is not loaded');
    }

    if (loaded.load.revision !== revision) {
      throw new RunnerError('STALE_SOURCE_REVISION', 409, 'Loaded source revision changed');
    }

    return loaded;
  }

  private key(sourceId: string, revision: string): string {
    return JSON.stringify([sourceId, revision]);
  }

  /** `<root>/<hash>/files`, refusing links and anything that resolves outside the root. */
  private async directory(hash: string): Promise<string> {
    if (!HASH.test(hash)) {
      throw new RunnerError('INVALID_SOURCE_PACKAGE', 422, 'Invalid package hash');
    }

    const root = await realpath(this.options.packagesRoot);
    const directory = resolve(root, hash, 'files');

    for (const path of [resolve(root, hash), directory]) {
      const info = await lstat(path).catch(() => undefined);

      if (!info?.isDirectory() || info.isSymbolicLink()) {
        throw new RunnerError('PACKAGE_CONTENT_MISSING', 422, 'Stored package is unavailable');
      }
    }

    const actual = await realpath(directory);
    const inside = relative(root, actual);

    if (!inside || inside.startsWith('..') || inside.split(sep)[0] !== hash) {
      throw new RunnerError('INVALID_SOURCE_PACKAGE', 422, 'Package path escapes the packages root');
    }

    return actual;
  }

  private stateDirectory(sourceId: string): string {
    return resolve(this.options.runtimeDirectory, 'sources', createHash('sha256').update(sourceId).digest('hex'));
  }

  private async context(sourceId: string, language: string, route: SourceNetworkRoute): Promise<StandaloneContext> {
    const directory = this.stateDirectory(sourceId);

    if (this.options.openContext) {
      return this.options.openContext(sourceId, directory);
    }

    return createStandaloneContext({
      sourceId,
      language,
      onHttpResponse: (status, method, origin) => {
        if (status < 200 || status >= 600) {
          return;
        }

        const verb = method.toUpperCase();
        const safeMethod = HTTP_METHODS.has(verb) ? verb : 'OTHER';

        this.options.log.write({
          level: status < 300 ? 'trace' : status < 400 ? 'warn' : 'error',
          message: `Source HTTP ${status} ${safeMethod} ${origin}`,
          ctx: { source: sourceId },
          tags: { method: safeMethod, status: String(status) },
        });
      },
      networkKey: route.routeId,
      managedNetwork: { ...(route.proxy ? { proxy: proxyUrl(route.proxy) } : {}) },
      ...(this.sharedUserAgent ? { managedUserAgent: this.sharedUserAgent } : {}),
      browserAdmission: this.browserAdmission,
      solverQueue: this.solverQueue,
      ...(this.options.waitOf ? { waitOf: this.options.waitOf } : {}),
      ...(this.options.solver ? { solver: this.options.solver } : {}),
      ...(this.options.siteChecks ? { siteChecks: this.options.siteChecks } : {}),
      pageDelivery: () => this.pageDeliverySources.has(sourceId),
      onSolver: (report) => this.options.log.write(solverRecord(report)),
      onSolversSkipped: (skip) => this.options.log.write(solverSkipRecord(skip)),
      store: new AtomicFileSessionStore(resolve(directory, 'sessions')),
      browser: this.options.browser,
    });
  }

  private async release(sourceId: string, revision: string, signal?: AbortSignal): Promise<void> {
    const key = this.key(sourceId, revision);
    const pending = this.bindings.get(key);
    const binding = pending ? await pending.catch(() => undefined) : undefined;

    if (binding) {
      binding.leases.stopAdmissions();
      await binding.leases.drain(signal);
      binding.leases.revoke();
      await binding.context.close();
      this.options.onClosed?.(binding);
    }

    this.bindings.delete(key);
    this.settled.delete(key);
    await this.options.executor.forget(sourceId, revision);
  }

  private async purge(sourceId: string): Promise<void> {
    const root = resolve(this.options.runtimeDirectory, 'sources');
    const directory = this.stateDirectory(sourceId);
    const info = await lstat(directory).catch(() => undefined);

    if (!info) {
      return;
    }

    if (info.isSymbolicLink() || !relative(root, directory) || relative(root, directory).includes('..')) {
      throw new RunnerError('INVALID_ARGUMENT', 400, 'Unsafe source state directory');
    }

    await rm(directory, { recursive: true, force: true });
  }

  private assertOpen(): void {
    if (this.closed) {
      throw new RunnerError('UNAVAILABLE', 503, 'Registry is closed');
    }
  }
}
