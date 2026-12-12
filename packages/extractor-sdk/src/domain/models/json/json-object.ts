import type { JsonValue } from './json-value.js';

export interface JsonObject {
  [key: string]: JsonValue;
}
