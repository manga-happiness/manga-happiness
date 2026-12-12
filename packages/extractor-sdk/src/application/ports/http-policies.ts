import type { HttpTransport } from './http-transport.js';
import type { Clock } from './clock.js';

export interface HttpPolicies {
  limit(transport: HttpTransport, clock: Clock, policy: { requestsPerSecond: number; hosts?: string[] }): HttpTransport;
}
