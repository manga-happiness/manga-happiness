import type { BrowserPage } from './browser-page.js';
import type { JsonValue } from '../../domain/models/json/json-value.js';
import type { OperationOptions } from '../../domain/models/source/operation-options.js';

/**
 * An automatic browser task (since SDK 1.2.0): the host opens a browser with the source session's
 * User-Agent, cookies and network route, waits for its browser slot by the wait class of the operation,
 * calls [run] with the page and answers its JSON result. It never shows a verification or waits for a
 * person, cookies the site sets never return to the session, and the browser closes when [run] settles
 * or [timeoutMs] runs out (`BROWSER_FAILED`, reason `TIMEOUT`).
 */
export interface BrowserTask<T extends JsonValue = JsonValue> extends OperationOptions {
  /** Address of the source's origin the task works on; `run` navigates there itself. */
  url: string;
  origin: string;
  /** Why the source needs the browser, for logs. */
  reason: string;
  timeoutMs: number;
  run(page: BrowserPage, signal: AbortSignal): Promise<T>;
}
