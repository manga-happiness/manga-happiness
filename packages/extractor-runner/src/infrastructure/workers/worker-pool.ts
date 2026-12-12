import { Worker } from 'node:worker_threads';
import type { ResourceLimits } from 'node:worker_threads';
import { RunnerError } from '../../domain/models/runtime/runner-error.js';
import type { ExecutionRequest } from '../../application/models/execution-request.js';
import type { ExecutionResult } from '../../application/models/execution-result.js';
import type { WorkerBinding } from '../../application/models/worker-binding.js';
import type { SourceExecutor } from '../../application/ports/source-executor.js';
import type { ProcessLog } from '../../application/ports/process-log.js';
import type { ProcessLogRecord } from '../../application/models/process-log-record.js';
import { isLogLevel } from '../logging/process-log-lines.js';
import { RpcPort } from './rpc-port.js';
import type { WorkerHost } from './worker-host.js';

interface PoolWorker {
  id: number;
  worker: Worker;
  rpc: RpcPort;
  reserved: boolean;
  draining: boolean;
  /** Missed a deadline and is being pinged: gets no new work while that lasts. */
  suspect: boolean;
  running: Set<number>;
}

/** How long a worker may take to answer a ping before its event loop counts as blocked. */
const PING_TIMEOUT_MS = 1000;
/** Context keys a worker sets from its operation; the pool adds `worker` itself. */
const WORKER_CONTEXT = ['source', 'op', 'wait'] as const;
/** Longest raw output line of a worker kept in the log. */
const RAW_LINE_MAX = 4000;

/**
 * The record a worker sent by RPC, with only the fields and context keys a worker may set and
 * the worker number added by the pool; undefined when it is not a record.
 */
function workerRecord(worker: number, value: unknown): ProcessLogRecord | undefined {
  if (!value || typeof value !== 'object') {
    return undefined;
  }

  const { level, message, ctx, tags } = value as Record<string, unknown>;

  if (!isLogLevel(level) || typeof message !== 'string') {
    return undefined;
  }

  const context: Record<string, string> = {};

  for (const key of WORKER_CONTEXT) {
    const entry = ctx && typeof ctx === 'object' ? (ctx as Record<string, unknown>)[key] : undefined;

    if (typeof entry === 'string') {
      context[key] = entry;
    }
  }

  context.worker = String(worker);
  const record: ProcessLogRecord = { level, message, ctx: context };

  if (tags && typeof tags === 'object') {
    record.tags = Object.fromEntries(Object.entries(tags).filter((entry): entry is [string, string] => typeof entry[1] === 'string'));
  }

  return record;
}

/**
 * Fixed pool of worker threads shared by every source. Any worker runs any source; with two or
 * more workers the first only takes interactive work, and interactive work goes to the least busy
 * worker, reserved or not. A worker whose synchronous code outlives an
 * operation deadline is terminated and replaced; only its own operations fail.
 */
export class WorkerPool implements SourceExecutor {
  private workers: PoolWorker[] = [];
  private nextWorker = 1;
  private nextCall = 1;
  private wanted: number;
  private closed = false;

  constructor(
    private readonly options: {
      script: URL;
      packagesRoot: string;
      host: WorkerHost;
      workers: number;
      resourceLimits?: ResourceLimits;
      /**
       * Where worker records go: those sent by RPC keep their level, operation context and tags;
       * raw stdout and stderr text of a worker is never parsed and goes as `info` with only `worker`.
       */
      log: ProcessLog;
    },
  ) {
    this.wanted = Math.max(1, options.workers);
    this.adjust();
  }

  get size(): number {
    return this.workers.filter((worker) => !worker.draining).length;
  }

  resize(workers: number): void {
    if (!Number.isSafeInteger(workers) || workers < 1) {
      throw new RunnerError('INVALID_ARGUMENT', 400, 'Invalid worker count');
    }

    this.wanted = workers;
    this.adjust();
  }

  async execute(request: ExecutionRequest, signal: AbortSignal): Promise<ExecutionResult> {
    const worker = this.pick(request.interactive);
    const call = this.nextCall++;

    worker.running.add(call);
    const watchdog = this.watchdog(worker, request.deadline);

    try {
      const result = await worker.rpc.call<ExecutionResult>('run', request, signal);

      if (result.image && 'stream' in result.image.body) {
        result.image.body.owner = worker.id;
      }

      return result;
    } finally {
      clearTimeout(watchdog);
      worker.running.delete(call);
      this.retire(worker);
    }
  }

  async verify(binding: WorkerBinding): Promise<void> {
    const worker = this.pick(false);
    const call = this.nextCall++;

    // A load counts as work, so a resize never retires its worker before it answers.
    worker.running.add(call);

    try {
      await worker.rpc.call('load', { binding });
    } finally {
      worker.running.delete(call);
      this.retire(worker);
    }
  }

  async forget(sourceId: string, revision: string): Promise<void> {
    await Promise.allSettled(this.workers.map((worker) => worker.rpc.call('forget', { sourceId, revision })));
  }

  async readStream(owner: number, stream: number): Promise<Uint8Array | undefined> {
    const worker = this.byId(owner);
    const chunk = await worker.rpc.call<{ done: boolean; chunk?: ArrayBuffer }>('stream.read', { stream });

    return chunk.done || !chunk.chunk ? undefined : new Uint8Array(chunk.chunk);
  }

  async cancelStream(owner: number, stream: number): Promise<void> {
    const worker = this.workers.find((candidate) => candidate.id === owner);

    await worker?.rpc.call('stream.cancel', { stream }).catch(() => {});
  }

  async close(): Promise<void> {
    this.closed = true;
    const workers = this.workers;

    this.workers = [];
    await Promise.allSettled(workers.map((worker) => this.stop(worker, new RunnerError('UNAVAILABLE', 503, 'Runner is closing'))));
  }

  private pick(interactive: boolean): PoolWorker {
    if (this.closed) {
      throw new RunnerError('UNAVAILABLE', 503, 'Runner is closing');
    }

    const all = this.workers.filter((worker) => !worker.draining);
    const healthy = all.filter((worker) => !worker.suspect);
    const active = healthy.length > 0 ? healthy : all;
    const general = active.filter((worker) => !worker.reserved);
    // Interactive work takes the least busy worker, the reserved one included (first on a tie);
    // background work never takes the reserved one.
    const candidates = interactive || general.length === 0 ? active : general;
    const chosen = candidates.reduce<PoolWorker | undefined>(
      (best, worker) => (!best || worker.running.size < best.running.size ? worker : best),
      undefined,
    );

    if (!chosen) {
      throw new RunnerError('UNAVAILABLE', 503, 'No source worker is available');
    }

    return chosen;
  }

  private byId(id: number): PoolWorker {
    const worker = this.workers.find((candidate) => candidate.id === id);

    if (!worker) {
      throw new RunnerError('STREAM_INTERRUPTED', 503, 'The worker of this stream has ended');
    }

    return worker;
  }

  /** Creates missing workers and drains surplus ones; the first active worker is the reserved one. */
  private adjust(): void {
    if (this.closed) {
      return;
    }

    let active = this.workers.filter((worker) => !worker.draining);

    while (active.length < this.wanted) {
      this.workers.push(this.spawn());
      active = this.workers.filter((worker) => !worker.draining);
    }

    for (const surplus of active.slice(this.wanted)) {
      surplus.draining = true;
      this.retire(surplus);
    }

    active = this.workers.filter((worker) => !worker.draining);
    active.forEach((worker, index) => {
      worker.reserved = active.length >= 2 && index === 0;
    });
  }

  private spawn(): PoolWorker {
    const id = this.nextWorker++;
    const worker = new Worker(this.options.script, {
      workerData: { packagesRoot: this.options.packagesRoot },
      stdout: true,
      stderr: true,
      ...(this.options.resourceLimits ? { resourceLimits: this.options.resourceLimits } : {}),
    });
    const rpc = new RpcPort(worker);
    const entry: PoolWorker = { id, worker, rpc, reserved: false, draining: false, suspect: false, running: new Set() };

    for (const stream of [worker.stdout, worker.stderr]) {
      stream.setEncoding('utf8');
      stream.on('data', (text: string) => {
        for (const line of text.split('\n')) {
          if (line.trim()) {
            this.options.log.write({ level: 'info', message: line.slice(0, RAW_LINE_MAX), ctx: { worker: String(id) } });
          }
        }
      });
    }

    rpc.handle('log', (value) => {
      const record = workerRecord(id, value);

      if (record) {
        this.options.log.write(record);
      }

      return null;
    });

    worker.on('error', () => this.lost(entry));
    worker.on('exit', () => this.lost(entry));
    worker.unref();
    this.options.host.attach(id, rpc);

    return entry;
  }

  /** A worker that ended unexpectedly fails its own operations and is replaced. */
  private lost(worker: PoolWorker): void {
    if (!this.workers.includes(worker)) {
      return;
    }

    this.workers = this.workers.filter((candidate) => candidate !== worker);
    worker.rpc.close(new RunnerError('WORKER_TERMINATED', 503, 'The source worker ended'));
    this.options.host.detach(worker.id);
    this.adjust();
  }

  private retire(worker: PoolWorker): void {
    if (worker.draining && worker.running.size === 0 && this.workers.includes(worker)) {
      this.workers = this.workers.filter((candidate) => candidate !== worker);
      void this.stop(worker, new RunnerError('UNAVAILABLE', 503, 'The source worker was drained'));
    }
  }

  private async stop(worker: PoolWorker, error: Error): Promise<void> {
    worker.rpc.close(error);
    this.options.host.detach(worker.id);
    await worker.worker.terminate();
  }

  /**
   * At the deadline, a worker that cannot even answer a ping is stuck in synchronous source code:
   * it is terminated, so its operations fail and a fresh worker takes its place.
   */
  private watchdog(worker: PoolWorker, deadline: number): ReturnType<typeof setTimeout> {
    const timer = setTimeout(
      () => {
        const ping = new AbortController();

        worker.suspect = true;
        const blocked = setTimeout(() => {
          ping.abort();

          if (this.workers.includes(worker)) {
            this.workers = this.workers.filter((candidate) => candidate !== worker);
            void this.stop(worker, new RunnerError('WORKER_TERMINATED', 503, 'Source code exceeded its deadline'));
            this.adjust();
          }
        }, PING_TIMEOUT_MS);

        void worker.rpc
          .call('ping', null, ping.signal)
          .then(() => {
            clearTimeout(blocked);
            worker.suspect = false;
          })
          .catch(() => {});
      },
      Math.max(0, deadline - Date.now()),
    );

    timer.unref();

    return timer;
  }
}
