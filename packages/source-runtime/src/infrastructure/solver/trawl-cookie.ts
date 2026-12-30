/** A cookie as trawl's browser takes and gives it. */
export interface TrawlCookie {
  name: string;
  value: string;
  domain: string;
  path: string;
  secure: boolean;
  httpOnly: boolean;
  /** Epoch seconds; absent or negative for a cookie of the session. */
  expires?: number;
  sameSite?: 'Lax' | 'Strict' | 'None';
}
