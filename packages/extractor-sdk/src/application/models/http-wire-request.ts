/** One exchange the transport hands to the network client, after applying the session identity. */
export interface HttpWireRequest {
  url: URL;
  method: string;
  /** Final headers, User-Agent and Cookie of the session included. */
  headers: Headers;
  body?: string | Uint8Array;
  signal: AbortSignal;
  /** Effective proxy of the session as a URL; absent for a direct connection. */
  proxy?: string;
}
