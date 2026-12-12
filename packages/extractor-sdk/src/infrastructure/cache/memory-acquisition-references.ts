import type { AcquisitionReferences } from '../../application/stores/acquisition-references.js';
import type { Clock } from '../../application/ports/clock.js';
import type { JsonValue } from '../../domain/models/json/json-value.js';
import { assertJson } from '../../domain/services/json-values.js';
import { SourceError } from '../../domain/models/source/source-error.js';

/** Volatile private references; restart/expiry requires explicit source re-resolution. */
export class MemoryAcquisitionReferences implements AcquisitionReferences {
  private values = new Map<string, { value: JsonValue; expiresAt: number; bytes: number }>();
  private bytes = 0;

  constructor(private clock: Pick<Clock, 'now'>) {}

  private prune(): void {
    for (const [id, entry] of this.values) {
      if (entry.expiresAt <= this.clock.now()) {
        this.bytes -= entry.bytes;
        this.values.delete(id);
      }
    }
  }

  put(value: JsonValue, ttlMs = 300000, id = crypto.randomUUID()): string {
    assertJson(value);

    if (!Number.isFinite(ttlMs) || ttlMs <= 0 || ttlMs > 300000) {
      throw new SourceError('INVALID_ARGUMENT', 'Invalid acquisition reference lifetime');
    }

    const bytes = new TextEncoder().encode(JSON.stringify(value)).byteLength;

    if (bytes > 256 * 1024) {
      throw new SourceError('INVALID_RESPONSE', 'Acquisition reference is too large');
    }

    this.prune();

    if (!/^[0-9a-f-]{36}$/.test(id) || this.values.has(id)) {
      throw new SourceError('INVALID_ARGUMENT', 'Invalid or duplicate acquisition reference ID');
    }

    while (this.values.size >= 128 || this.bytes + bytes > 2 * 1024 * 1024) {
      const key = this.values.keys().next().value!;

      this.bytes -= this.values.get(key)!.bytes;
      this.values.delete(key);
    }

    this.values.set(id, {
      value: structuredClone(value),
      expiresAt: this.clock.now() + ttlMs,
      bytes,
    });
    this.bytes += bytes;

    return id;
  }

  get(id: string): JsonValue | undefined {
    this.prune();
    const entry = this.values.get(id);

    return entry ? structuredClone(entry.value) : undefined;
  }

  update(id: string, value: JsonValue): void {
    this.prune();
    const entry = this.values.get(id);

    if (!entry) {
      throw new SourceError('OPERATION_RESULT_EXPIRED', 'Acquisition reference expired');
    }

    assertJson(value);
    const bytes = new TextEncoder().encode(JSON.stringify(value)).byteLength;

    if (bytes > 256 * 1024 || this.bytes - entry.bytes + bytes > 2 * 1024 * 1024) {
      throw new SourceError('INVALID_RESPONSE', 'Acquisition reference exceeds its metadata budget');
    }

    this.bytes += bytes - entry.bytes;
    this.values.set(id, { value: structuredClone(value), bytes, expiresAt: entry.expiresAt });
  }

  clear(): void {
    this.values.clear();
    this.bytes = 0;
  }
}
