import type { JsonValue } from '../json/json-value.js';

export interface SearchInput {
  page: number;
  query?: string;
  filters?: Record<string, JsonValue>;
}
