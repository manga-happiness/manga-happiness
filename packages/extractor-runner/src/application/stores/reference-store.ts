import type { ReferenceChanges } from '../models/reference-changes.js';
import type { ReferenceEntry } from '../models/reference-entry.js';

/** Private acquisition references of one binding, kept on the main thread between operations. */
export interface ReferenceStore {
  entries(): ReferenceEntry[];
  has(id: string): boolean;
  apply(changes: ReferenceChanges): void;
  clear(): void;
}
