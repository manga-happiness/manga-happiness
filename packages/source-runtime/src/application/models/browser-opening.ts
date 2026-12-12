/** The intervention a browser is opened for; a relayed browser forwards it to its process. */
export interface BrowserOpening {
  interventionId: string;
  url: string;
  timeoutMs: number;
}
