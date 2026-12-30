import type { AutomaticCheckPage } from './automatic-check-page.js';
import type { JsonValue } from '../../domain/models/json/json-value.js';
import type { SiteCheck } from '../../domain/models/browser/site-check.js';

/**
 * A way through a browser verification that needs nobody (since SDK 1.3.0). A host with an automatic browser for
 * [checks] tries it before it calls a person; any other host ignores it.
 */
export interface AutomaticCheck<T extends JsonValue = JsonValue> {
  /** The checks [collect] may ask the page to pass. */
  checks: readonly SiteCheck[];
  /**
   * Collects the result in the automatic browser, from the first page to the site's last answer. `validate` of the
   * request judges it as it judges the one of a person. The browser's cookies and User-Agent become the session's
   * before the result reaches the source, so bind nothing to the session scope in here: do it once `resolve` answers.
   * `SOURCE_LIMITED` and `HTTP_ERROR` end the verification without a person.
   */
  collect(page: AutomaticCheckPage, signal: AbortSignal): Promise<T>;
}
