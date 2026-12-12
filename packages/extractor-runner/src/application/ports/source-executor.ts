import type { ExecutionRequest } from '../models/execution-request.js';
import type { ExecutionResult } from '../models/execution-result.js';
import type { WorkerBinding } from '../models/worker-binding.js';

/** Runs source code away from the main thread. */
export interface SourceExecutor {
  execute(request: ExecutionRequest, signal: AbortSignal): Promise<ExecutionResult>;
  /** Imports a revision in a worker and checks its exports against the manifest. */
  verify(binding: WorkerBinding): Promise<void>;
  /** Drops the modules and instances of a revoked revision. */
  forget(sourceId: string, revision: string): Promise<void>;
  /** Reads a worker-owned image stream. */
  readStream(owner: number, stream: number): Promise<Uint8Array | undefined>;
  cancelStream(owner: number, stream: number): Promise<void>;
  resize(workers: number): void;
  readonly size: number;
  close(): Promise<void>;
}
