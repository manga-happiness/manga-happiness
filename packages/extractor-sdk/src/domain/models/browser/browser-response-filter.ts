export interface BrowserResponseFilter {
  /** Same origin and path prefix, not a raw string prefix over arbitrary origins. */
  urlPrefix: string;
  maxBodyBytes?: number;
  maxResponses?: number;
}
