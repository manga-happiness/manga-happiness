import type { HttpWireRequest } from '../models/http-wire-request.js';

/**
 * Sends one request and returns its response without following redirects, storing cookies or
 * retrying. Everything else (session identity, cookies, limits, redirects, generations and challenge
 * detection) stays in the transport.
 */
export interface HttpWire {
  send(request: HttpWireRequest): Promise<Response>;
  close(): Promise<void>;
}
