import type { JsonValue } from '../models/json/json-value.js';
import { InvalidReferenceError } from '../models/catalog/invalid-reference-error.js';

/** Reject non-JSON values rather than silently dropping metadata during persistence. */
export function assertJson(value: unknown, ancestors = new Set<object>()): asserts value is JsonValue {
  if (value === null || typeof value === 'string' || typeof value === 'boolean') {
    return;
  }

  if (typeof value === 'number' && Number.isFinite(value)) {
    if (Number.isInteger(value) && !Number.isSafeInteger(value)) {
      throw new InvalidReferenceError('Unsafe integer in reference; preserve upstream IDs as text');
    }

    return;
  }

  if (typeof value !== 'object' || value === null) {
    throw new InvalidReferenceError('Reference metadata must contain only JSON values');
  }

  if (ancestors.has(value)) {
    throw new InvalidReferenceError('Cyclic reference metadata');
  }

  if (!Array.isArray(value) && Object.getPrototypeOf(value) !== Object.prototype && Object.getPrototypeOf(value) !== null) {
    throw new InvalidReferenceError('Reference metadata must use plain JSON objects');
  }

  ancestors.add(value);

  for (const child of Array.isArray(value) ? value : Object.values(value)) {
    assertJson(child, ancestors);
  }

  ancestors.delete(value);
}
