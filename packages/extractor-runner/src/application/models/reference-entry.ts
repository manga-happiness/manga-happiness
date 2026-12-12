import type { JsonValue } from '@manga-happiness/extractor-sdk';

/** One private acquisition reference and how long it still lives. */
export interface ReferenceEntry {
  id: string;
  value: JsonValue;
  ttlMs: number;
}
