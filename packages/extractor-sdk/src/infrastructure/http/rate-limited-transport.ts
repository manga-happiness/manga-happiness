import type { Clock } from '../../application/ports/clock.js';
import type { HttpTransport } from '../../application/ports/http-transport.js';
import type { HttpRequest } from '../../domain/models/http/http-request.js';
import { systemClock } from '../time/system-clock.js';
import { RequestGate } from './request-gate.js';

/** Source-local rate policy also applies when callers inject a custom transport. */
export class RateLimitedTransport implements HttpTransport {
  private gate: RequestGate;

  constructor(
    private delegate: HttpTransport,
    private options: { requestsPerSecond: number; clock?: Clock; hosts?: string[] },
  ) {
    if (!Number.isFinite(options.requestsPerSecond) || options.requestsPerSecond <= 0) {
      throw new RangeError('Source rate limit must be positive');
    }

    this.gate = new RequestGate(Number.MAX_SAFE_INTEGER, options.requestsPerSecond, options.clock ?? systemClock);
  }

  async request(request: HttpRequest): Promise<Response> {
    if (this.options.hosts && !this.options.hosts.includes(new URL(request.url).hostname)) {
      return this.delegate.request(request);
    }

    const signal = request.signal ?? new AbortController().signal;
    const release = await this.gate.acquire(signal, request.priority);

    try {
      return await this.delegate.request(request);
    } finally {
      release();
    }
  }
}
