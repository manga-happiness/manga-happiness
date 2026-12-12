import type { OperationCommand, OperationSnapshot } from '@manga-happiness/runtime-protocol';
import type { SourceBinding } from './source-binding.js';

/** Private state of one source operation while it runs and while its result is retained. */
export interface OperationRecord {
  command: OperationCommand;
  fingerprint: string;
  binding: SourceBinding;
  controller: AbortController;
  snapshot: OperationSnapshot;
  timer: ReturnType<typeof setTimeout>;
  retainedUntil: number;
  releaseRevision: () => void;
}
