import { isChallengeInterstitial, SourceError } from '@manga-happiness/extractor-sdk';
import type { SolverIdentityResult } from '../../domain/models/identity/solver-identity-result.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import { isClearanceCookie, solverCookieInput } from '../../domain/services/solver-cookies.js';
import type { PageRequest } from '../../domain/models/solver/page-request.js';
import type { SolverCookie } from '../../domain/models/solver/solver-cookie.js';
import type { SolverPage } from '../../domain/models/solver/solver-page.js';
import type { SolverRequest } from '../../domain/models/solver/solver-request.js';
import type { SolverClient } from '../../application/ports/solver-client.js';

/** The cookie Cloudflare issues once a challenge is solved. */
const CLEARANCE_COOKIE = 'cf_clearance';
/** Largest page a solver delivers, in UTF-8 bytes. */
const PAGE_MAX_BYTES = 8 * 1024 * 1024;

interface Solution {
  url?: unknown;
  status?: unknown;
  userAgent?: string;
  cookies?: SolverCookie[];
  response?: unknown;
}

function flareProxy(address: string) {
  const url = new URL(address);
  const username = decodeURIComponent(url.username);
  const password = decodeURIComponent(url.password);

  return {
    url: url.origin,
    ...(username || password ? { username, password } : {}),
  };
}

function isJson(text: string): boolean {
  if (!/^[[{]/.test(text)) {
    return false;
  }

  try {
    JSON.parse(text);

    return true;
  } catch {
    return false;
  }
}

/**
 * The text the site answered and its type, which the protocol does not carry. FlareSolverr answers with the DOM, where
 * Chromium shows a JSON answer as the text of a page of its own.
 */
function pageContent(response: string): { contentType: string; body: string } {
  const text = response.trim();

  if (isJson(text)) {
    return { contentType: 'application/json', body: text };
  }

  const shown =
    /^<html[^>]*>(?:<head>[\s\S]*?<\/head>)?<body[^>]*><pre[^>]*>([^<]*)<\/pre>(?:<div class="json-formatter-container"><\/div>)?<\/body><\/html>$/i.exec(
      text,
    )?.[1];
  const json = shown?.replaceAll('&nbsp;', '\u00a0').replaceAll('&lt;', '<').replaceAll('&gt;', '>').replaceAll('&amp;', '&').trim();

  if (json !== undefined && isJson(json)) {
    return { contentType: 'application/json', body: json };
  }

  return { contentType: text.startsWith('<') ? 'text/html; charset=utf-8' : 'text/plain; charset=utf-8', body: response };
}

/** Client of the FlareSolverr protocol (`/v1`), which other solvers speak too. */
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
    const solution = await this.ask(session, { url: request.url, method: 'GET' }, request);

    if (!solution.userAgent) {
      throw new SourceError('INVALID_RESPONSE', 'FlareSolverr returned no compatible solution');
    }

    return {
      generation,
      userAgent: solution.userAgent,
      // FlareSolverr answers `ok` whether or not the page challenged it; only a solved challenge leaves `cf_clearance`.
      challenge: solution.cookies.some((cookie) => cookie?.name === CLEARANCE_COOKIE),
      cookies: solution.cookies.map((cookie) => solverCookieInput(cookie, request.url)),
      networkKey: this.options.networkKey,
      ...(identity.proxy ? { proxy: identity.proxy } : {}),
    };
  }

  /** Requests a page of the source through the solver's browser. An answer without the page is a failure. */
  async page(
    session: RuntimeSession,
    request: PageRequest,
    options: { signal?: AbortSignal; timeoutMs?: number } = {},
  ): Promise<SolverPage> {
    const solution = await this.ask(session, request, options);
    const { response, status, url } = solution;

    if (typeof response !== 'string' || !response.trim() || typeof url !== 'string' || !URL.canParse(url)) {
      throw new SourceError('INVALID_RESPONSE', 'The solver returned no page');
    }

    if (Buffer.byteLength(response) > PAGE_MAX_BYTES) {
      throw new SourceError('INVALID_RESPONSE', 'The page of the solver is too large');
    }

    if (isChallengeInterstitial(response)) {
      throw new SourceError('INVALID_RESPONSE', 'The solver returned the challenge itself');
    }

    return {
      url,
      status: typeof status === 'number' && status >= 200 && status <= 599 && ![204, 205, 304].includes(status) ? status : 200,
      ...pageContent(response),
      cookies: solution.cookies.map((cookie) => solverCookieInput(cookie, request.url)),
    };
  }

  private async ask(
    session: RuntimeSession,
    request: PageRequest,
    options: { signal?: AbortSignal; timeoutMs?: number },
  ): Promise<Solution & { cookies: SolverCookie[] }> {
    const { proxy } = session.identity;
    const timeoutMs = Math.max(1, Math.min(this.options.timeoutMs ?? 60000, options.timeoutMs ?? Number.POSITIVE_INFINITY));
    const signal = options.signal ? AbortSignal.any([options.signal, AbortSignal.timeout(timeoutMs)]) : AbortSignal.timeout(timeoutMs);
    // The site has just refused the session's clearance. Sent along, it would come back with the solution and pass for
    // a challenge solved now, and a solver may take it for the one it is waiting for.
    const cookies = session.jar
      .getCookiesSync(request.url)
      .filter((cookie) => !isClearanceCookie(cookie.key))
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
        cmd: request.method === 'POST' ? 'request.post' : 'request.get',
        url: request.url,
        maxTimeout: timeoutMs,
        cookies,
        ...(request.method === 'POST' ? { postData: request.form } : {}),
        ...(proxy ? { proxy: flareProxy(proxy) } : {}),
      }),
    });

    if (!response.ok) {
      await response.body?.cancel();

      throw new SourceError('HTTP_ERROR', 'FlareSolverr is unavailable', {
        status: response.status,
      });
    }

    const data = (await response.json()) as { status?: string; solution?: Solution };

    if (data.status !== 'ok' || !data.solution || !Array.isArray(data.solution.cookies)) {
      throw new SourceError('INVALID_RESPONSE', 'FlareSolverr returned no compatible solution');
    }

    return { ...data.solution, cookies: data.solution.cookies };
  }
}
