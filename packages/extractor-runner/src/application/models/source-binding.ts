import type { StandaloneContext } from '@manga-happiness/source-runtime';
import type { SourceRevisionLeases } from '@manga-happiness/source-packages';
import type { ReferenceChanges } from './reference-changes.js';
import type { ReferenceEntry } from './reference-entry.js';
import type { WorkerBinding } from './worker-binding.js';

/**
 * A loaded source revision on the main thread: its session context (HTTP, cookies, gates,
 * recovery), private references and execution leases. Its source code lives only in workers.
 */
export interface SourceBinding {
  key: string;
  sourceId: string;
  revision: string;
  context: StandaloneContext;
  leases: SourceRevisionLeases;
  references: { entries(): ReferenceEntry[]; has(id: string): boolean; apply(changes: ReferenceChanges): void; clear(): void };
  /** What workers need to build an instance; preferences change its version. */
  worker: WorkerBinding;
}
