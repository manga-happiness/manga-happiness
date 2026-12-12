import type { Clock } from '../../application/ports/clock.js';
import type { HttpPolicies } from '../../application/ports/http-policies.js';
import type { HttpTransport } from '../../application/ports/http-transport.js';
import { RateLimitedTransport } from './rate-limited-transport.js';

/** Factory/preference changes reuse a context's quotas; transport/clock overrides stay isolated. */
export class ContextHttpPolicies implements HttpPolicies {
  private transports = new WeakMap<HttpTransport, WeakMap<Clock, Map<string, HttpTransport>>>();

  limit(transport: HttpTransport, clock: Clock, policy: { requestsPerSecond: number; hosts?: string[] }): HttpTransport {
    let clocks = this.transports.get(transport);

    if (!clocks) {
      clocks = new WeakMap();
      this.transports.set(transport, clocks);
    }

    let policies = clocks.get(clock);

    if (!policies) {
      policies = new Map();
      clocks.set(clock, policies);
    }

    const key = JSON.stringify([policy.requestsPerSecond, policy.hosts ? [...policy.hosts].sort() : null]);
    let limited = policies.get(key);

    if (!limited) {
      limited = new RateLimitedTransport(transport, { ...policy, clock });
      policies.set(key, limited);
    }

    return limited;
  }
}
