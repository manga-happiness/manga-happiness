import { SourceError } from '@manga-happiness/extractor-sdk';
import type { SolverIdentityResult } from '../../domain/models/identity/solver-identity-result.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import { solverCookieInput } from '../../domain/services/solver-cookies.js';
import type { SolverCookie } from '../../domain/models/solver/solver-cookie.js';
import type { SolverRequest } from '../../domain/models/solver/solver-request.js';
import type { SolverClient } from '../../application/ports/solver-client.js';

/** The cookie Cloudflare issues once a challenge is solved. */
const CLEARANCE_COOKIE = 'cf_clearance';

function flareProxy(address: string) {
  const url = new URL(address);
  const username = decodeURIComponent(url.username);
  const password = decodeURIComponent(url.password);

  return {
    url: url.origin,
    ...(username || password ? { username, password } : {}),
  };
}

export class FlareSolverrClient implements SolverClient {
  constructor(
    private options: {
      endpoint: string;
      networkKey: string;
      timeoutMs?: number;
      fetch?: typeof globalThis.fetch;
    },
  ) {
    if (!['http:', 'https:'].includes(new URL(options.endpoint).protocol)) {
      throw new Error('FlareSolverr endpoint must be HTTP or HTTPS');
    }

    if (!Number.isFinite(options.timeoutMs ?? 60000) || (options.timeoutMs ?? 60000) <= 0) {
      throw new RangeError('Solver timeout must be positive');
    }
  }

  /** The User-Agent FlareSolverr's browser sends, from its index (`GET /`); its cookies only work with it. */
  async userAgent(signal?: AbortSignal): Promise<string> {
    const timeout = AbortSignal.timeout(this.options.timeoutMs ?? 60000);
    const response = await (this.options.fetch ?? globalThis.fetch)(new URL('/', this.options.endpoint), {
      headers: { accept: 'application/json' },
      signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
    });

    if (!response.ok) {
      await response.body?.cancel();

      throw new SourceError('HTTP_ERROR', 'FlareSolverr is unavailable', { status: response.status });
    }

    const data = (await response.json()) as { userAgent?: unknown };
    const userAgent = typeof data.userAgent === 'string' ? data.userAgent.trim() : '';

    if (!userAgent || userAgent.length > 1024) {
      throw new SourceError('INVALID_RESPONSE', 'FlareSolverr did not report its User-Agent');
    }

    return userAgent;
  }

  async solve(session: RuntimeSession, request: SolverRequest): Promise<SolverIdentityResult> {
    const generation = session.generation;
    const identity = session.identity;
    const timeoutMs = Math.max(1, Math.min(this.options.timeoutMs ?? 60000, request.timeoutMs ?? Number.POSITIVE_INFINITY));
    const signal = request.signal ? AbortSignal.any([request.signal, AbortSignal.timeout(timeoutMs)]) : AbortSignal.timeout(timeoutMs);
    // The site has just refused the session's clearance. Sent along, it would come back with the solution and pass for
    // a challenge solved now, and a solver may take it for the one it is waiting for.
    const cookies = session.jar
      .getCookiesSync(request.url)
      .filter((cookie) => cookie.key !== CLEARANCE_COOKIE)
      .map((cookie) => ({
        name: cookie.key,
        value: cookie.value,
        domain: cookie.domain,
        path: cookie.path,
        secure: cookie.secure,
        httpOnly: cookie.httpOnly,
      }));
    const response = await (this.options.fetch ?? globalThis.fetch)(new URL('/v1', this.options.endpoint), {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      signal,
      body: JSON.stringify({
        cmd: 'request.get',
        url: request.url,
        maxTimeout: timeoutMs,
        cookies,
        ...(identity.proxy ? { proxy: flareProxy(identity.proxy) } : {}),
      }),
    });

    if (!response.ok) {
      await response.body?.cancel();

      throw new SourceError('HTTP_ERROR', 'FlareSolverr is unavailable', {
        status: response.status,
      });
    }

    const data = (await response.json()) as {
      status?: string;
      solution?: { userAgent?: string; cookies?: SolverCookie[] };
    };

    if (data.status !== 'ok' || !data.solution?.userAgent || !Array.isArray(data.solution.cookies)) {
      throw new SourceError('INVALID_RESPONSE', 'FlareSolverr returned no compatible solution');
    }

    return {
      generation,
      userAgent: data.solution.userAgent,
      // FlareSolverr answers `ok` whether or not the page challenged it; only a solved challenge leaves `cf_clearance`.
      challenge: data.solution.cookies.some((cookie) => cookie?.name === CLEARANCE_COOKIE),
      cookies: data.solution.cookies.map((cookie) => solverCookieInput(cookie, request.url)),
      networkKey: this.options.networkKey,
      ...(identity.proxy ? { proxy: identity.proxy } : {}),
    };
  }
}
