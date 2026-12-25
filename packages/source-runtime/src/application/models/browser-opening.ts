/** The intervention a browser is opened for; a relayed browser forwards it to its process. */
export interface BrowserOpening {
  interventionId: string;
  url: string;
  timeoutMs: number;
  /** Language tag the browser asks sites for; its own without one. Some sites send other languages elsewhere. */
  language?: string;
}
