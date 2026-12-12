import type { BrowserRequest } from './browser-request.js';
import type { JsonObject } from '../../domain/models/json/json-object.js';
import type { JsonValue } from '../../domain/models/json/json-value.js';

export interface BrowserCapability {
  getResult?<T extends JsonValue>(operationId: string, reference: JsonObject): Promise<T | undefined>;
  resolve<T extends JsonValue>(request: BrowserRequest<T>): Promise<T>;
}
