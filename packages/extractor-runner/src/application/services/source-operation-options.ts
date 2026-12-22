import type { SourceBindings } from '../ports/source-bindings.js';
import type { RuntimeEventPublisher } from '../ports/runtime-event-publisher.js';
import type { SourceExecutor } from '../ports/source-executor.js';
import type { ImageSink } from '../ports/image-sink.js';
import type { ContractLevel } from '@manga-happiness/runtime-protocol';

export interface SourceOperationOptions {
  bindings: SourceBindings;
  executor: SourceExecutor;
  events: RuntimeEventPublisher;
  images: ImageSink;
  /** Takes a main-thread response body over for direct streaming. */
  claimBody(body: number): ReadableStreamDefaultReader<Uint8Array> | undefined;
  /** Called after each invocation settles, so session projections can follow identity changes. */
  onSettled(): void;
  /** Diagnostics of a failure outside the typed errors; never payload values. */
  onUnexpected?(method: string, origin: string): void;
  now: () => number;
  retention: number;
  maximum: number;
  defaultTimeoutMs?: number;
  /** The contract level agreed with the backend; results carry only what it declares. Defaults to the newest. */
  level?: ContractLevel;
}
