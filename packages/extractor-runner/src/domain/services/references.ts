import type { JsonValue } from '@manga-happiness/extractor-sdk';

/** The private references of its source that [value] names, wherever they are in it. */
export function namedReferences(value: JsonValue, isReference: (text: string) => boolean): string[] {
  if (typeof value === 'string') {
    return isReference(value) ? [value] : [];
  }

  if (!value || typeof value !== 'object') {
    return [];
  }

  return [...new Set(Object.values(value).flatMap((entry) => namedReferences(entry, isReference)))];
}
