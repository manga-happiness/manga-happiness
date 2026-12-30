import type { JsonValue } from '../../domain/models/json/json-value.js';
import type { SiteCheck } from '../../domain/models/browser/site-check.js';

/**
 * The page of an automatic browser that may pass a check of the site (since SDK 1.3.0). It observes no request or
 * response: a source that needs them records them with its own script. Its calls run one at a time.
 */
export interface AutomaticCheckPage {
  goto(url: string, signal?: AbortSignal): Promise<void>;
  /** As `BrowserPage.evaluate`, with the same limits and failures. */
  evaluate<T extends JsonValue>(script: string, argument?: JsonValue, signal?: AbortSignal): Promise<T>;
  /**
   * Passes the [check] the open page shows, and answers whether the browser did. The site decides later whether it
   * accepts it, so the source still waits for the site's own answer. Only a check the source declared can be asked.
   */
  pass(check: SiteCheck, signal?: AbortSignal): Promise<boolean>;
}
