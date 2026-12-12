import type { ReferenceEntry } from './reference-entry.js';

/** Acquisition references a worker added or changed during one operation. */
export interface ReferenceChanges {
  cleared: boolean;
  entries: ReferenceEntry[];
}
