import { ContextHttpPolicies } from '@manga-happiness/extractor-sdk';
import type { Clock, HttpPolicies, HttpTransport } from '@manga-happiness/extractor-sdk';
import { ProxyHttpTransport } from './proxy-http-transport.js';

/**
 * Request rates declared by source code apply on the main thread, where one gate per source and
 * policy serves every worker; other transports keep the SDK's local limiter.
 */
export class ProxyHttpPolicies implements HttpPolicies {
  private local = new ContextHttpPolicies();

  limit(transport: HttpTransport, clock: Clock, policy: { requestsPerSecond: number; hosts?: string[] }): HttpTransport {
    return transport instanceof ProxyHttpTransport ? transport.limited(policy) : this.local.limit(transport, clock, policy);
  }
}
