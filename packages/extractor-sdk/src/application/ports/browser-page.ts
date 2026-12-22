import type { BrowserObservation } from '../../domain/models/browser/browser-observation.js';
import type { BrowserResponseFilter } from '../../domain/models/browser/browser-response-filter.js';
import type { BrowserResponseObservation } from '../../domain/models/browser/browser-response-observation.js';
import type { JsonValue } from '../../domain/models/json/json-value.js';

export interface BrowserPage {
  goto(url: string, signal?: AbortSignal): Promise<void>;
  observeResources(listener: (resource: BrowserObservation) => boolean | void): () => void;
  imageUrls(): Promise<string[]>;
  observeResponses?(filter: BrowserResponseFilter, listener: (response: BrowserResponseObservation) => void): () => void;
  /**
   * Evaluates [script], the text of a function expression, in the page's main world with [argument], and
   * answers its JSON result once any promise it returns settles (since SDK 1.2.0). Script and argument hold
   * at most 64 KiB each and the result 1 MiB. A script that throws, a result that is not JSON or one too
   * large fail with `BROWSER_FAILED` and `details.reason` (`SCRIPT_ERROR`, `NOT_JSON`, `RESULT_TOO_LARGE`,
   * `TIMEOUT`), never with the page's own error text.
   */
  evaluate?<T extends JsonValue>(script: string, argument?: JsonValue, signal?: AbortSignal): Promise<T>;
}
