/** A response as the main thread describes it; the body is read on demand by its number. */
export interface ProxiedResponse {
  status: number;
  statusText: string;
  headers: [string, string][];
  url: string;
  body: number | null;
}
