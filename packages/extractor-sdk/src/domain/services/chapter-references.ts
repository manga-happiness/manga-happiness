import type { JsonObject } from '../models/json/json-object.js';
import { InvalidReferenceError } from '../models/catalog/invalid-reference-error.js';
import type { Chapter } from '../models/catalog/chapter.js';
import { assertJson } from './json-values.js';

function requiredText(value: JsonObject, name: string): void {
  if (typeof value[name] !== 'string' || value[name].length === 0) {
    throw new InvalidReferenceError(`${name} must be nonempty text`);
  }
}

export function parseChapter(input: unknown): Chapter {
  const value: unknown = typeof input === 'string' ? JSON.parse(input) : input;

  assertJson(value);

  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    throw new InvalidReferenceError('Chapter must be a JSON object');
  }

  for (const key of ['sourceId', 'id', 'url', 'mangaId', 'name']) {
    requiredText(value, key);
  }

  if (typeof value.metadata !== 'object' || value.metadata === null || Array.isArray(value.metadata)) {
    throw new InvalidReferenceError('Chapter metadata must be a JSON object');
  }

  for (const key of ['number', 'scanlator', 'uploadedAt', 'commentsUrl']) {
    if (value[key] !== undefined && typeof value[key] !== 'string') {
      throw new InvalidReferenceError(`${key} must be text when present`);
    }
  }

  return structuredClone(value) as unknown as Chapter;
}

export function serializeChapter(chapter: Chapter): string {
  return JSON.stringify(parseChapter(chapter));
}
