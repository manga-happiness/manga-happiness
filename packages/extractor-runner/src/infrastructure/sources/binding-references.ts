import type { JsonValue } from '@manga-happiness/extractor-sdk';
import type { ReferenceChanges } from '../../application/models/reference-changes.js';
import type { ReferenceEntry } from '../../application/models/reference-entry.js';
import type { ReferenceStore } from '../../application/stores/reference-store.js';

const MAX_ENTRIES = 128;
const MAX_BYTES = 2 * 1024 * 1024;

/** Bounded, expiring references of one binding; a restart loses them (explicit re-resolution). */
export class BindingReferences implements ReferenceStore {
  private values = new Map<string, { value: JsonValue; expiresAt: number; bytes: number }>();
  private bytes = 0;

  constructor(private readonly now: () => number = Date.now) {}

  entries(): ReferenceEntry[] {
    this.prune();
    const now = this.now();

    return [...this.values].map(([id, entry]) => ({ id, value: structuredClone(entry.value), ttlMs: entry.expiresAt - now }));
  }

  has(id: string): boolean {
    return (this.values.get(id)?.expiresAt ?? 0) > this.now();
  }

  apply(changes: ReferenceChanges): void {
    if (changes.cleared) {
      this.clear();
    }

    for (const entry of changes.entries) {
      this.remove(entry.id);
      const bytes = new TextEncoder().encode(JSON.stringify(entry.value)).byteLength;

      while (this.values.size >= MAX_ENTRIES || (this.values.size > 0 && this.bytes + bytes > MAX_BYTES)) {
        this.remove(this.values.keys().next().value!);
      }

      this.values.set(entry.id, { value: structuredClone(entry.value), expiresAt: this.now() + Math.min(entry.ttlMs, 300000), bytes });
      this.bytes += bytes;
    }
  }

  clear(): void {
    this.values.clear();
    this.bytes = 0;
  }

  private remove(id: string): void {
    const entry = this.values.get(id);

    if (entry) {
      this.bytes -= entry.bytes;
      this.values.delete(id);
    }
  }

  private prune(): void {
    const now = this.now();

    for (const [id, entry] of this.values) {
      if (entry.expiresAt <= now) {
        this.remove(id);
      }
    }
  }
}
