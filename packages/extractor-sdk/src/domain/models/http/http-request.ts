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
}
