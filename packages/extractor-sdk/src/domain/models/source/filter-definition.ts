import type { Choice } from './choice.js';
import type { JsonValue } from '../json/json-value.js';

export interface FilterDefinition {
  id: string;
  label: string;
  type: 'text' | 'select' | 'multi-select' | 'boolean' | 'sort';
  defaultValue: JsonValue;
  choices?: Choice[];
  dynamic?: boolean;
}
