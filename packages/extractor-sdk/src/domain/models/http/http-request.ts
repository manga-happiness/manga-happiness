import type { FetchDestination } from './fetch-destination.js';

export interface HttpRequest {
  url: string;
  method?: string;
  headers?: Record<string, string>;
  body?: string | Uint8Array;
  signal?: AbortSignal;
  timeoutMs?: number;
  redirect?: 'follow' | 'error';
  /**
   * Wait class of the request within the origin's concurrency and rate limits: `interactive`
   * requests go first, while `background` ones keep progressing. Set by the host from the
   * operation that makes the request; a source cannot raise it, and its own value is replaced.
   * Requests without a class count as `background`, served in arrival order.
   */
  priority?: 'interactive' | 'background';
  /**
   * What the request is for. When set, the transport sends the fetch metadata a browser sends for it
   * (`Sec-Fetch-Dest`, `Sec-Fetch-Mode` and `Sec-Fetch-Site`, plus `Sec-Fetch-User` and `Upgrade-Insecure-Requests`
   * for a `document`), replacing any the source set, adds the browser's `Accept` for a `document` or an `image` when
   * the source set none, and sends the source's `Referer` as the browser's default referrer policy would. Without
   * it, the source's headers go out unchanged.
   */
  destination?: FetchDestination;
  /**
   * Address of the page that makes the request, which `Sec-Fetch-Site` compares with the target; never sent. Defaults
   * to the `Referer`, and without one a `document` counts as typed by the user and anything else as same-origin.
   */
  initiator?: string;
}
