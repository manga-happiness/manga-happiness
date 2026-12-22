import type { BrowserRequest } from './browser-request.js';
import type { BrowserTask } from './browser-task.js';
import type { JsonObject } from '../../domain/models/json/json-object.js';
import type { JsonValue } from '../../domain/models/json/json-value.js';

export interface BrowserCapability {
  getResult?<T extends JsonValue>(operationId: string, reference: JsonObject): Promise<T | undefined>;
  resolve<T extends JsonValue>(request: BrowserRequest<T>): Promise<T>;
  /**
   * Runs an automatic browser task (since SDK 1.2.0), offered only to sources that declare the
   * `browserAutomation` capability. Nobody sees or drives the browser: it opens no verification.
   */
  run?<T extends JsonValue>(task: BrowserTask<T>): Promise<T>;
}
