import type { FilterDefinition } from '../models/source/filter-definition.js';
import type { PreferenceDefinition } from '../models/source/preference-definition.js';
import type { JsonValue } from '../models/json/json-value.js';
import { assertJson } from './json-values.js';
import { SourceError } from '../models/source/source-error.js';

type Definition = FilterDefinition | PreferenceDefinition;

function valid(definition: Definition, value: JsonValue): boolean {
  switch (definition.type) {
    case 'boolean':
      return typeof value === 'boolean';
    case 'text':
      return typeof value === 'string';
    case 'select':
      return typeof value === 'string' && (value === '' || definition.choices?.some((option) => option.value === value) === true);
    case 'multi-select':
      return (
        Array.isArray(value) &&
        value.every((entry) => typeof entry === 'string' && definition.choices?.some((option) => option.value === entry))
      );
    case 'sort':
      return (
        typeof value === 'object' &&
        value !== null &&
        !Array.isArray(value) &&
        typeof value.key === 'string' &&
        definition.choices?.some((option) => option.value === value.key) === true &&
        ['asc', 'desc'].includes(String(value.direction))
      );
  }
}

function resolveState(
  definitions: Definition[],
  input: Readonly<Record<string, JsonValue>>,
  code: 'INVALID_FILTER' | 'INVALID_PREFERENCE',
): Record<string, JsonValue> {
  assertJson(input);
  const known = new Set(definitions.map((definition) => definition.id));

  for (const key of Object.keys(input)) {
    if (!known.has(key)) {
      throw new SourceError(code, `Unknown setting: ${key}`, { key });
    }
  }

  const result: Record<string, JsonValue> = {};

  for (const definition of definitions) {
    const value = Object.hasOwn(input, definition.id) ? input[definition.id]! : definition.defaultValue;

    if (!valid(definition, value)) {
      throw new SourceError(code, `Invalid setting: ${definition.id}`, { key: definition.id });
    }

    result[definition.id] = structuredClone(value);
  }

  return result;
}

export function resolvePreferences(
  definitions: PreferenceDefinition[],
  input: Readonly<Record<string, JsonValue>> = {},
): Record<string, JsonValue> {
  return resolveState(definitions, input, 'INVALID_PREFERENCE');
}

export function resolveFilters(
  definitions: FilterDefinition[],
  input: Readonly<Record<string, JsonValue>> = {},
): Record<string, JsonValue> {
  return resolveState(definitions, input, 'INVALID_FILTER');
}
