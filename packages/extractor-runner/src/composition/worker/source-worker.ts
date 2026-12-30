import { AsyncLocalStorage } from 'node:async_hooks';
import { format } from 'node:util';
import { parentPort, workerData } from 'node:worker_threads';
import {
  assertJson,
  createDefaultContext,
  imageRelay,
  parseSourceManifest,
  systemClock,
  UnsupportedCapabilityError,
} from '@manga-happiness/extractor-sdk';
import type {
  AcquisitionReferences,
  Chapter,
  ImageResponse,
  JsonValue,
  LocalWork,
  Manga,
  MangaUpdateInput,
  OperationOptions,
  Page,
  SearchInput,
  Source,
  SourceFactory,
  SourceLogger,
  UpstreamWork,
} from '@manga-happiness/extractor-sdk';
import type { LogLevel } from '@manga-happiness/runtime-protocol';
import { importPackageFactory, provideHostSdk } from '@manga-happiness/source-packages';
import type { ExecutionRequest } from '../../application/models/execution-request.js';
import type { ExecutionImage } from '../../application/models/execution-image.js';
import type { UpstreamIdentityInput } from '../../application/models/upstream-identity-input.js';
import type { WorkerBinding } from '../../application/models/worker-binding.js';
import { RpcPort } from '../../infrastructure/workers/rpc-port.js';
import { Transfer } from '../../infrastructure/workers/transfer.js';
import { WorkerCallbacks } from '../../infrastructure/workers/worker-callbacks.js';
import { ProxyHttpTransport } from '../../infrastructure/workers/proxy-http-transport.js';
import { ProxyHttpPolicies } from '../../infrastructure/workers/proxy-http-policies.js';
import { ProxyBrowserCapability } from '../../infrastructure/workers/proxy-browser-capability.js';
import { ProxyRecovery } from '../../infrastructure/workers/proxy-recovery.js';
import { RecordingReferences } from '../../infrastructure/workers/recording-references.js';
import { createOfflineContext } from '../../infrastructure/sources/offline-context.js';
import { CONSOLE_LEVELS } from '../../infrastructure/logging/console-levels.js';

/*
 * Worker thread of the runner pool: the only place source code runs. It owns no session, cookie,
 * request gate or browser; every capability of the source context is a proxy to the main thread.
 */
if (!parentPort) {
  throw new Error('The source worker must run as a worker thread');
}

const options = workerData as { packagesRoot: string };

provideHostSdk(options.packagesRoot);
const rpc = new RpcPort(parentPort);
const callbacks = new WorkerCallbacks();
/** The operation in progress: its references and the runtime context of its log records. */
const operations = new AsyncLocalStorage<{
  references: RecordingReferences;
  interactive: boolean;
  ctx: { source: string; op: string; wait: 'interactive' | 'background' };
}>();
const factories = new Map<string, Promise<SourceFactory>>();
const instances = new Map<string, { preferencesVersion: number; source: Source; session: { id: string; generation: number } }>();
const streams = new Map<number, ReadableStreamDefaultReader<Uint8Array>>();
let nextStream = 1;

/** References of the operation in progress, so concurrent operations never mix them. */
const references: AcquisitionReferences = {
  put: (value, ttlMs, id) => current().put(value, ttlMs, id),
  get: (id) => current().get(id),
  update: (id, value) => current().update(id, value),
  clear: () => current().clear(),
};

/**
 * Sends one record to the main thread, which adds the worker and writes it. The context comes only
 * from the operation in progress; a source chooses its message and tags, never the context.
 */
function emit(level: LogLevel, message: unknown, tags?: Readonly<Record<string, string>>): void {
  const store = operations.getStore();
  const strings = Object.entries(tags ?? {}).filter((entry): entry is [string, string] => typeof entry[1] === 'string');

  rpc.notify('log', {
    level,
    message: String(message),
    ...(store ? { ctx: { ...store.ctx } } : {}),
    ...(strings.length > 0 ? { tags: Object.fromEntries(strings) } : {}),
  });
}

/** `SourceContext.log` of every instance of this worker. */
const log: SourceLogger = {
  trace: (message, tags) => emit('trace', message, tags),
  debug: (message, tags) => emit('debug', message, tags),
  info: (message, tags) => emit('info', message, tags),
  warn: (message, tags) => emit('warn', message, tags),
  error: (message, tags) => emit('error', message, tags),
};

// Source code that uses the console logs with the method's severity and the operation's context.
for (const method of Object.keys(CONSOLE_LEVELS) as (keyof typeof CONSOLE_LEVELS)[]) {
  const level = CONSOLE_LEVELS[method];

  console[method] = (...values: unknown[]) => emit(level, format(...values));
}

function current(): RecordingReferences {
  const store = operations.getStore();

  if (!store) {
    throw new UnsupportedCapabilityError('references');
  }

  return store.references;
}

function factory(binding: WorkerBinding): Promise<SourceFactory> {
  const key = JSON.stringify([binding.sourceId, binding.revision]);
  let loading = factories.get(key);

  if (!loading) {
    loading = importPackageFactory(
      {
        directory: binding.directory,
        manifest: parseSourceManifest(binding.manifest),
        packageVersion: binding.packageVersion,
      },
      binding.revision,
    );
    factories.set(key, loading);
    loading.catch(() => factories.delete(key));
  }

  return loading;
}

async function instance(binding: WorkerBinding): Promise<Source> {
  const known = instances.get(binding.key);

  if (known && known.preferencesVersion === binding.preferencesVersion) {
    known.session.id = binding.session.id;
    known.session.generation = binding.session.generation;

    return known.source;
  }

  const create = await factory(binding);
  const session = { ...binding.session };
  const http = new ProxyHttpTransport(rpc, binding.key, () => {
    const store = operations.getStore();

    return store ? (store.interactive ? 'interactive' : 'background') : undefined;
  });
  const source = create(
    createDefaultContext({
      sourceId: binding.sourceId,
      http,
      preferences: binding.preferences,
      references,
      httpPolicies: new ProxyHttpPolicies(),
      sessionScope: session,
      log,
      ...(binding.browser ? { browser: new ProxyBrowserCapability(rpc, callbacks, binding.key) } : {}),
      ...(binding.recovery ? { recovery: new ProxyRecovery(rpc, callbacks, binding.key) } : {}),
    }),
  );

  if (source.manifest.id !== binding.sourceId) {
    throw new UnsupportedCapabilityError('identity');
  }

  instances.set(binding.key, { preferencesVersion: binding.preferencesVersion, source, session });

  return source;
}

async function invoke(source: Source, request: ExecutionRequest, options: OperationOptions): Promise<unknown> {
  const input = request.input;

  switch (request.method) {
    case 'getSearchManga':
      return source.getSearchManga(input as unknown as SearchInput, options);
    case 'getPopularManga':
      return source.getPopularManga(input.page as number, options);
    case 'getLatestUpdates':
      return source.getLatestUpdates(input.page as number, options);
    case 'getMangaUpdate':
      return source.getMangaUpdate(input as unknown as MangaUpdateInput, options);
    case 'getPageList':
      return source.getPageList(input.chapter as unknown as Chapter, options);
    case 'getImage':
      return source.getImage(input.page as unknown as Page, options);
    case 'getCover':
      return source.getCover(input.manga as unknown as Manga, options);
    case 'getChapterThumbnail':
      return source.getChapterThumbnail(input.chapter as unknown as Chapter, options);
    case 'getFilters':
      return source.getFilters(options);
    case 'getPreferences':
      return source.getPreferences();
    case 'upstream-identity': {
      const identity = source.upstreamIdentity;
      const value = input as unknown as UpstreamIdentityInput;

      if (!identity) {
        throw new UnsupportedCapabilityError('upstreamIdentity');
      }

      return value.direction === 'toLocal'
        ? (
            await identity.toLocal(
              {
                works: value.works as unknown as UpstreamWork[],
                ...(value.upstreamSourceId === undefined ? {} : { upstreamSourceId: value.upstreamSourceId }),
              },
              options,
            )
          ).works
        : (await identity.toUpstream({ works: value.works as unknown as LocalWork[] }, options)).works;
    }
  }
}

async function offlineInstance(binding: WorkerBinding): Promise<Source> {
  return (await factory(binding))(createOfflineContext(binding.sourceId, binding.preferences, log));
}

function describeImage(image: ImageResponse): { image: ExecutionImage; transfer: ArrayBuffer[] } {
  const relay = imageRelay(image);
  const body = relay ? ProxyHttpTransport.bodyOf(relay.response) : undefined;
  const base = {
    contentType: image.contentType,
    url: image.url,
    ...(image.contentLength !== undefined ? { contentLength: image.contentLength } : {}),
  };

  if (relay && body !== undefined) {
    // The source returned the response unchanged: the main thread streams it directly.
    const prefix = relay.prefix.map((chunk) => chunk.slice().buffer);

    return { image: { ...base, body: { relay: body, prefix, ended: relay.ended } }, transfer: prefix };
  }

  const stream = nextStream++;

  streams.set(stream, image.body.getReader());

  return { image: { ...base, body: { stream } }, transfer: [] };
}

rpc.handle('run', async (value, signal) => {
  const request = value as ExecutionRequest;
  const recording = new RecordingReferences(systemClock, request.references);

  const ctx = {
    source: request.binding.sourceId,
    op: request.operationId,
    wait: request.interactive ? ('interactive' as const) : ('background' as const),
  };

  return operations.run({ references: recording, interactive: request.interactive, ctx }, async () => {
    const source = request.offline ? await offlineInstance(request.binding) : await instance(request.binding);
    let result: unknown;

    try {
      result = await invoke(source, request, { signal, operationId: request.operationId });
    } catch (error) {
      // What the source already used up stays used, such as an address that works once.
      const changes = recording.changes();

      if (changes.cleared || changes.entries.length > 0) {
        rpc.notify('references', { binding: request.binding.key, changes });
      }

      throw error;
    }

    if (request.method === 'getImage' || request.method === 'getCover' || request.method === 'getChapterThumbnail') {
      const { image, transfer } = describeImage(result as ImageResponse);

      return new Transfer({ image, references: recording.changes() }, transfer);
    }

    assertJson(result);

    return { value: result as JsonValue, references: recording.changes() };
  });
});
rpc.handle('load', async (value) => {
  const binding = (value as { binding: WorkerBinding }).binding;

  await offlineInstance(binding);

  return { sourceId: binding.sourceId };
});
rpc.handle('forget', (value) => {
  const { sourceId, revision } = value as { sourceId: string; revision: string };

  factories.delete(JSON.stringify([sourceId, revision]));

  for (const [key, entry] of instances) {
    if (entry.source.manifest.id === sourceId && key.includes(JSON.stringify(revision))) {
      instances.delete(key);
    }
  }

  return null;
});
rpc.handle('stream.read', async (value) => {
  const id = (value as { stream: number }).stream;
  const reader = streams.get(id);

  if (!reader) {
    return { done: true };
  }

  const chunk = await reader.read();

  if (chunk.done) {
    streams.delete(id);

    return { done: true };
  }

  const buffer = chunk.value.slice().buffer;

  return new Transfer({ done: false, chunk: buffer }, [buffer]);
});
rpc.handle('stream.cancel', async (value) => {
  const id = (value as { stream: number }).stream;
  const reader = streams.get(id);

  streams.delete(id);
  await reader?.cancel().catch(() => {});

  return null;
});
rpc.handle('callback', (value, signal) => {
  const { id, args } = value as { id: number; args: unknown[] };

  return callbacks.invoke(id, args, signal);
});
// The session changed its identity during an operation of this worker: what the source reads of it follows.
rpc.handle('session', async (value) => {
  const { binding, id, generation } = value as { binding: string; id: string; generation: number };
  const known = instances.get(binding);

  if (known) {
    known.session.id = id;
    known.session.generation = generation;
  }
});

rpc.handle('observation', async (value) => {
  const { observer, observation, decision, page } = value as {
    observer: number;
    observation: unknown;
    decision?: string;
    page: number;
  };
  let abort = false;

  try {
    abort = (await callbacks.invoke(observer, [observation], new AbortController().signal)) === true;
  } finally {
    if (decision !== undefined) {
      rpc.notify('page.decision', { page, decision, abort });
    }
  }

  return null;
});
rpc.handle('ping', () => null);
