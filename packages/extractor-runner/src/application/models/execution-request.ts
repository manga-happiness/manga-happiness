import type { JsonObject, SourceMethod } from '@manga-happiness/runtime-protocol';
import type { ReferenceEntry } from './reference-entry.js';
import type { WorkerBinding } from './worker-binding.js';

/** One source method call handed to a worker. */
export interface ExecutionRequest {
  operationId: string;
  method: SourceMethod;
  input: JsonObject;
  binding: WorkerBinding;
  interactive: boolean;
  /** Runs `upstreamIdentity` on an instance without network, browser or session. */
  offline: boolean;
  references: ReferenceEntry[];
  /** Deadline after which synchronous source code is stopped by replacing the worker. */
  deadline: number;
}
