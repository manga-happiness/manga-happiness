/** What trawl answered to one call. Its body is untrusted and may quote the page of the browser. */
export interface TrawlAnswer {
  ok: boolean;
  status: number;
  body: unknown;
}
