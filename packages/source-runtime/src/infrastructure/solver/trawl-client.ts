import { randomUUID } from 'node:crypto';
import { SourceError } from '@manga-happiness/extractor-sdk';
import { isClearanceCookie } from '../../domain/services/solver-cookies.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import { TrawlBrowser } from './trawl-browser.js';
import type { TrawlAnswer } from './trawl-answer.js';
import type { TrawlCookie } from './trawl-cookie.js';

/** Names the sessions of this application, so it never closes one of another client of the same trawl. */
const SESSION_PREFIX = 'manga-happiness-';
/** Older than the longest attempt: an idle session of this age was left by a process that ended. */
const ABANDONED_MS = 10 * 60 * 1000;
/** Time for an answer to arrive past the limit trawl was given for the call. */
const GRACE_MS = 5000;
/** Longest wait for a call that opens or lists sessions. */
const SESSION_CALL_MS = 35000;

interface SessionEntry {
  id?: unknown;
  createdAt?: unknown;
  busy?: unknown;
}

/**
 * Client of trawl's own API: browser sessions whose page stays open between calls, since its version 2.0.0. The
 * FlareSolverr protocol it also speaks has no page to drive. What trawl says about a failure may quote the page, so
 * only a status and a typed reason ever leave this client.
 */
export class TrawlClient {
  private readonly endpoint: string;

  constructor(
    private readonly options: {
      endpoint: string;
      fetch?: typeof globalThis.fetch;
      now?: () => number;
      sleep?: (ms: number) => Promise<void>;
    },
  ) {
    const url = new URL(options.endpoint);

    if (!['http:', 'https:'].includes(url.protocol)) {
      throw new Error('Trawl endpoint must be HTTP or HTTPS');
    }

    this.endpoint = url.origin;
  }

  /**
   * Opens a browser with the cookies [session] has for the site of [url] and its proxy. Cloudflare's cookies go along
   * only when the session already uses this browser's User-Agent, the one they work with.
   */
  async open(session: RuntimeSession, opening: { url: string; timeoutMs: number; signal?: AbortSignal }): Promise<TrawlBrowser> {
    const now = this.options.now ?? Date.now;
    const deadline = now() + opening.timeoutMs;
    const id = SESSION_PREFIX + randomUUID();
    const { proxy } = session.identity;
    const create = () =>
      this.call('POST', '/sessions', { id, keepPage: true, ...(proxy ? { proxy } : {}) }, SESSION_CALL_MS, opening.signal);
    let created = await create();

    if (created.status === 429 && (await this.closeAbandoned(opening.signal))) {
      created = await create();
    }

    if (created.status === 404 || created.status === 405) {
      throw new SourceError('UNSUPPORTED_CAPABILITY', 'The solver has no browser sessions', { status: created.status });
    }

    if (!created.ok) {
      throw new SourceError('BROWSER_UNAVAILABLE', 'The solver opened no browser', { status: created.status });
    }

    const browser = new TrawlBrowser(
      (method, path, body, timeoutMs, signal) => this.call(method, `/sessions/${id}${path}`, body, timeoutMs, signal),
      {
        deadline,
        now,
        sleep: this.options.sleep ?? ((ms) => new Promise((resolve) => setTimeout(resolve, ms))),
        cookies: (userAgent) => siteCookies(session, new URL(opening.url), userAgent === session.identity.userAgent),
      },
    );

    try {
      await browser.start(opening.signal);

      return browser;
    } catch (error) {
      await browser.close();

      throw error;
    }
  }

  /** Closes the idle sessions this application left behind; whether it closed any. */
  private async closeAbandoned(signal?: AbortSignal): Promise<boolean> {
    const answer = await this.call('GET', '/sessions', undefined, SESSION_CALL_MS, signal);
    const sessions = (answer.body as { sessions?: unknown } | undefined)?.sessions;
    const limit = (this.options.now ?? Date.now)() - ABANDONED_MS;
    const abandoned = (Array.isArray(sessions) ? (sessions as SessionEntry[]) : []).filter(
      ({ id, createdAt, busy }) =>
        typeof id === 'string' && id.startsWith(SESSION_PREFIX) && busy === false && typeof createdAt === 'number' && createdAt < limit,
    );
    const closed = await Promise.all(
      abandoned.map(({ id }) => this.call('DELETE', `/sessions/${id as string}`, undefined, SESSION_CALL_MS, signal)),
    );

    return closed.some(({ ok }) => ok);
  }

  private async call(
    method: string,
    path: string,
    body: Record<string, unknown> | undefined,
    timeoutMs: number,
    signal?: AbortSignal,
  ): Promise<TrawlAnswer> {
    const timeout = AbortSignal.timeout(Math.max(1, Math.ceil(timeoutMs)) + GRACE_MS);
    let response: Response;

    try {
      response = await (this.options.fetch ?? globalThis.fetch)(this.endpoint + path, {
        method,
        ...(body ? { headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) } : {}),
        signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
      });

      return { ok: response.ok, status: response.status, body: await response.json().catch(() => undefined) };
    } catch (error) {
      signal?.throwIfAborted();

      throw new SourceError('BROWSER_UNAVAILABLE', 'The solver is unavailable', {}, { cause: error });
    }
  }
}

/** The cookies of [session] that the host of [site] receives, as trawl takes them. */
function siteCookies(session: RuntimeSession, site: URL, sameBrowser: boolean): TrawlCookie[] {
  const cookies: TrawlCookie[] = [];

  for (const cookie of session.jar.serializeSync()?.cookies ?? []) {
    const { key, value, domain, path, expires, hostOnly, secure, httpOnly, sameSite } = cookie as Record<string, unknown>;

    if (typeof key !== 'string' || !key || typeof domain !== 'string' || (!sameBrowser && isClearanceCookie(key))) {
      continue;
    }

    if (site.hostname !== domain && (hostOnly === true || !site.hostname.endsWith(`.${domain}`))) {
      continue;
    }

    const expiry = typeof expires === 'string' ? Date.parse(expires) : Number.NaN;
    const same = typeof sameSite === 'string' ? sameSite.toLowerCase() : '';

    cookies.push({
      name: key,
      value: typeof value === 'string' ? value : '',
      // A leading dot makes a cookie of the whole domain; a `__Host-` one is refused with it.
      domain: hostOnly === true ? domain : `.${domain}`,
      path: typeof path === 'string' ? path : '/',
      secure: secure === true,
      httpOnly: httpOnly === true,
      ...(Number.isFinite(expiry) ? { expires: Math.floor(expiry / 1000) } : {}),
      ...(same === 'lax' ? { sameSite: 'Lax' as const } : same === 'strict' ? { sameSite: 'Strict' as const } : {}),
    });
  }

  return cookies;
}
