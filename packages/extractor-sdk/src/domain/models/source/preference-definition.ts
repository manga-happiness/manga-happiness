import type { Choice } from './choice.js';
import type { JsonValue } from '../json/json-value.js';

export interface PreferenceDefinition {
  id: string;
  label: string;
  description?: string;
  type: 'boolean' | 'text' | 'select';
  defaultValue: JsonValue;
  choices?: Choice[];
}
