import type { BrowserPage } from './browser-page.js';
import type { JsonObject } from '../../domain/models/json/json-object.js';
import type { JsonValue } from '../../domain/models/json/json-value.js';
import type { OperationOptions } from '../../domain/models/source/operation-options.js';

export interface BrowserRequest<T extends JsonValue = JsonValue> extends OperationOptions {
  url: string;
  origin: string;
  reason: string;
  reference: JsonObject;
  timeoutMs: number;
  collect(page: BrowserPage, signal: AbortSignal): Promise<T>;
  validate(result: T): boolean | Promise<boolean>;
}
