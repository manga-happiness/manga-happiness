import { MemoryAcquisitionReferences } from '@manga-happiness/extractor-sdk';
import type { AcquisitionReferences, Clock, JsonValue } from '@manga-happiness/extractor-sdk';
import type { ReferenceChanges } from '../../application/models/reference-changes.js';
import type { ReferenceEntry } from '../../application/models/reference-entry.js';

type ReferenceId = Parameters<MemoryAcquisitionReferences['put']>[2] & string;

/** The operation's copy of its binding references, recording what the source adds or changes. */
export class RecordingReferences implements AcquisitionReferences {
  private store: MemoryAcquisitionReferences;
  private changed = new Map<string, number>();
  private cleared = false;

  constructor(
    private readonly clock: Pick<Clock, 'now'>,
    entries: ReferenceEntry[],
  ) {
    this.store = new MemoryAcquisitionReferences(clock);

    for (const entry of entries) {
      this.store.put(entry.value, entry.ttlMs, entry.id as ReferenceId);
    }
  }

  put(value: JsonValue, ttlMs = 300000, id?: string): string {
    const key = this.store.put(value, ttlMs, id as ReferenceId | undefined);

    this.changed.set(key, this.clock.now() + ttlMs);

    return key;
  }

  get(id: string): JsonValue | undefined {
    return this.store.get(id);
  }

  update(id: string, value: JsonValue): void {
    this.store.update(id, value);
    this.changed.set(id, this.changed.get(id) ?? this.clock.now() + 300000);
  }

  clear(): void {
    this.store.clear();
    this.changed.clear();
    this.cleared = true;
  }

  changes(): ReferenceChanges {
    const entries: ReferenceEntry[] = [];

    for (const [id, expiresAt] of this.changed) {
      const value = this.store.get(id);
      const ttlMs = Math.min(300000, Math.floor(expiresAt - this.clock.now()));

      if (value !== undefined && ttlMs > 0) {
        entries.push({ id, value, ttlMs });
      }
    }

    return { cleared: this.cleared, entries };
  }
}
