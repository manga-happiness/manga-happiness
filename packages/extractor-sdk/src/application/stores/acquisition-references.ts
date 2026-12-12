import type { JsonValue } from '../../domain/models/json/json-value.js';

/** Private, bounded source acquisition metadata. Public Page JSON carries only the key. */
export interface AcquisitionReferences {
  put(value: JsonValue, ttlMs?: number, id?: string): string;
  get(id: string): JsonValue | undefined;
  update(id: string, value: JsonValue): void;
  clear(): void;
}
