import { ProxyAgent } from 'undici';
import type { HttpTransportOptions } from './http-transport-options.js';
import type { Clock } from '../../application/ports/clock.js';
import type { HttpTransport } from '../../application/ports/http-transport.js';
import { MemorySession } from '../sessions/memory-session.js';
import { RequestGate } from './request-gate.js';
import { systemClock } from '../time/system-clock.js';
import type { HttpRequest } from '../../domain/models/http/http-request.js';
import { SourceError } from '../../domain/models/source/source-error.js';
import { inspectChallenge } from '../../domain/services/challenges.js';

export class DefaultHttpTransport implements HttpTransport {
  readonly session: MemorySession;
  private clock: Clock;
  private gates = new Map<string, RequestGate>();
  private proxies = new Map<string, ProxyAgent>();

  constructor(private options: HttpTransportOptions = {}) {
    this.session = options.session ?? new MemorySession();
    this.clock = options.clock ?? systemClock;

    for (const number of [options.requestsPerSecond ?? 10, options.maxConcurrent ?? 4, options.timeoutMs ?? 30000]) {
      if (!Number.isFinite(number) || number <= 0) {
        throw new RangeError('HTTP limits must be positive');
      }
    }

    if (!Number.isInteger(options.maxConcurrent ?? 4)) {
      throw new RangeError('HTTP concurrency must be an integer');
    }
  }

  async close(): Promise<void> {
    await Promise.all([...this.proxies.values()].map((proxy) => proxy.close()));
  }

  async request(request: HttpRequest): Promise<Response> {
    const headers = new Headers(request.headers);

    if (headers.has('user-agent') || headers.has('cookie')) {
      throw new SourceError('IDENTITY_CONFLICT', 'Source headers cannot override session User-Agent or Cookie');
    }

    const controller = new AbortController();
    const timer = setTimeout(
      () => controller.abort(new DOMException('Request timed out', 'TimeoutError')),
      request.timeoutMs ?? this.options.timeoutMs ?? 30000,
    );
    const signal = request.signal ? AbortSignal.any([request.signal, controller.signal]) : controller.signal;
    const generation = this.session.generation;
    const identity = this.session.identity;
    let release: (() => void) | undefined;
    let transferred = false;

    try {
      let url = new URL(request.url);
      let method = request.method ?? 'GET';
      let body = request.body;

      for (let redirects = 0; ; redirects++) {
        signal.throwIfAborted();

        if (generation !== this.session.generation) {
          throw new SourceError('STALE_SESSION', 'Session identity changed during the request');
        }

        let gate = this.gates.get(url.origin);

        if (!gate) {
          gate = new RequestGate(this.options.maxConcurrent ?? 4, this.options.requestsPerSecond ?? 10, this.clock);
          this.gates.set(url.origin, gate);
        }

        release = await gate.acquire(signal, request.priority);
        headers.set('user-agent', identity.userAgent);
        headers.delete('cookie');
        const cookies = this.session.cookieHeader(url.href);

        if (cookies) {
          headers.set('cookie', cookies);
        }

        let dispatcher: ProxyAgent | undefined;

        if (identity.proxy) {
          dispatcher = this.proxies.get(identity.proxy);

          if (!dispatcher) {
            dispatcher = new ProxyAgent(identity.proxy);
            this.proxies.set(identity.proxy, dispatcher);
          }
        }

        const init: RequestInit & { dispatcher?: ProxyAgent } = {
          method,
          headers,
          signal,
          redirect: 'manual',
        };

        if (body !== undefined) {
          init.body = body as BodyInit;
        }

        if (dispatcher) {
          init.dispatcher = dispatcher;
        }

        let response: Response;

        try {
          response = await (this.options.fetch ?? globalThis.fetch)(url, init);
        } catch (error) {
          // A cancellation stays a cancellation; anything else is the network failing to reach the
          // source (refused, reset, DNS, TLS). It is typed so the host can retry it, and carries
          // only the origin: lower-level messages may hold addresses or credentials.
          if (signal.aborted || (error instanceof Error && error.name === 'AbortError')) {
            throw error;
          }

          throw new SourceError('HTTP_ERROR', 'Source could not be reached', { url: url.origin, network: true }, { cause: error });
        }

        try {
          await this.session.mergeCookies(url.href, response.headers.getSetCookie(), generation);
        } catch (error) {
          await response.body?.cancel().catch(() => {});

          throw error;
        }

        if (response.headers.get('cf-mitigated')?.toLowerCase() === 'challenge') {
          await response.body?.cancel();

          throw new SourceError('CHALLENGE', 'Source returned a Cloudflare challenge', {
            url: url.href,
            status: response.status,
          });
        }

        const location = response.headers.get('location');

        if ([301, 302, 303, 307, 308].includes(response.status) && location) {
          await response.body?.cancel();
          release();
          release = undefined;

          if (request.redirect === 'error') {
            throw new SourceError('HTTP_ERROR', 'Source redirect is not allowed', {
              status: response.status,
            });
          }

          if (redirects >= (this.options.maxRedirects ?? 10)) {
            throw new SourceError('HTTP_ERROR', 'Too many source redirects');
          }

          const next = new URL(location, url);

          if (next.origin !== url.origin) {
            headers.delete('authorization');
            headers.delete('proxy-authorization');
          }

          if (response.status === 303 || ((response.status === 301 || response.status === 302) && method.toUpperCase() === 'POST')) {
            method = 'GET';
            body = undefined;
            headers.delete('content-type');
            headers.delete('content-length');
          }

          url = next;
          continue;
        }

        if (!response.body) {
          release();
          clearTimeout(timer);

          return response;
        }

        const reader = response.body.getReader();
        const done = release;
        let finished = false;
        let streamController: ReadableStreamDefaultController<Uint8Array>;
        const finish = () => {
          if (finished) {
            return;
          }

          finished = true;
          clearTimeout(timer);
          signal.removeEventListener('abort', abort);
          done();
        };
        const abort = () => {
          if (finished) {
            return;
          }

          void reader.cancel(signal.reason).catch(() => {});
          streamController.error(signal.reason);
          finish();
        };
        const stream = new ReadableStream<Uint8Array>(
          {
            start: (control) => {
              streamController = control;
            },
            pull: async (control) => {
              try {
                const next = await reader.read();

                if (finished) {
                  return;
                }

                if (next.done) {
                  control.close();
                  finish();
                } else {
                  control.enqueue(next.value);
                }
              } catch (error) {
                if (!finished) {
                  control.error(error);
                  finish();
                }
              }
            },
            cancel: async (reason) => {
              try {
                await reader.cancel(reason);
              } finally {
                finish();
              }
            },
          },
          { highWaterMark: 0 },
        );

        signal.addEventListener('abort', abort, { once: true });

        if (signal.aborted) {
          abort();
        }

        transferred = true;
        const result = new Response(stream, {
          status: response.status,
          statusText: response.statusText,
          headers: response.headers,
        });

        Object.defineProperty(result, 'url', { value: url.href });

        return await inspectChallenge(result, url.href);
      }
    } finally {
      if (!transferred) {
        clearTimeout(timer);
        release?.();
      }
    }
  }
}
