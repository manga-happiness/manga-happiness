import { SourceError } from '@manga-happiness/extractor-sdk';
import type { AutomaticCheckPage, JsonValue, SessionCookieInput, SiteCheck } from '@manga-happiness/extractor-sdk';
import type { SiteCheckBrowser } from '../../application/ports/site-check-browser.js';
import { browserCookieInput } from '../browser/browser-cookies.js';
import { pageExpression, pageResult, scriptFailure } from '../browser/page-script.js';
import type { TrawlAnswer } from './trawl-answer.js';
import type { TrawlCookie } from './trawl-cookie.js';

/** Longest one call may take. Trawl goes on with a call nobody waits for, so this bounds what a cancellation leaves. */
const CALL_MAX_MS = 45000;
/** Pause between two attempts to close a session that still finishes a call. */
const CLOSE_RETRY_MS = 1000;

type Call = (
  method: string,
  path: string,
  body: Record<string, unknown> | undefined,
  timeoutMs: number,
  signal?: AbortSignal,
) => Promise<TrawlAnswer>;

/** One browser session of trawl. Trawl refuses a second call while one runs, so they go one at a time. */
export class TrawlBrowser implements SiteCheckBrowser {
  userAgent = '';
  readonly page: AutomaticCheckPage;
  private readonly ended = new AbortController();
  private readonly listeners = new Set<(reason: SourceError) => void>();
  private last: Promise<unknown> = Promise.resolve();
  /** When the call trawl may still be running ends at the latest. */
  private busyUntil = 0;
  private seeded = false;
  private lost?: SourceError;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private closing: Promise<void> | undefined;

  constructor(
    private readonly send: Call,
    private readonly options: {
      deadline: number;
      now: () => number;
      sleep: (ms: number) => Promise<void>;
      /** The cookies the browser starts with, once its User-Agent is known. */
      cookies: (userAgent: string) => TrawlCookie[];
    },
  ) {
    this.page = {
      goto: (url, signal) => this.goto(url, signal),
      evaluate: (script, argument, signal) => this.evaluate(script, argument, signal),
      pass: (check, signal) => this.pass(check, signal),
    };
    this.timer = setTimeout(
      () => this.lose(new SourceError('CHALLENGE_SOLVER_TIMEOUT', 'The time for the check of the site is over')),
      Math.max(0, options.deadline - options.now()),
    );
  }

  /** Learns the User-Agent of the browser, before it opens any page. */
  async start(signal?: AbortSignal): Promise<void> {
    const answer = await this.run('POST', '/eval', { expression: 'navigator.userAgent' }, signal);
    const value = (answer.body as { value?: unknown } | undefined)?.value;

    if (!answer.ok || typeof value !== 'string' || !value.trim() || value.length > 1024) {
      throw new SourceError('BROWSER_UNAVAILABLE', 'The solver did not say how its browser presents itself', { status: answer.status });
    }

    this.userAgent = value;
  }

  async cookies(): Promise<SessionCookieInput[]> {
    const answer = await this.run('GET', '/cookies', undefined);
    const cookies = (answer.body as { cookies?: unknown } | undefined)?.cookies;

    if (!answer.ok || !Array.isArray(cookies)) {
      throw new SourceError('BROWSER_FAILED', 'The solver did not return the cookies of its browser', { status: answer.status });
    }

    return (cookies as TrawlCookie[])
      .filter(({ name, value, domain }) => [name, value, domain].every((text) => typeof text === 'string') && !/[\r\n;]/.test(name + value))
      .map((cookie) => browserCookieInput({ ...cookie, path: cookie.path || '/', expires: cookie.expires ?? -1 }));
  }

  onLost(listener: (reason: SourceError) => void): () => void {
    if (this.lost) {
      listener(this.lost);
    } else {
      this.listeners.add(listener);
    }

    return () => this.listeners.delete(listener);
  }

  /** Closes the session, waiting for the call trawl still runs in it. A session it no longer has is closed. */
  close(): Promise<void> {
    this.closing ??= (async () => {
      clearTimeout(this.timer);
      this.listeners.clear();
      this.ended.abort(new SourceError('BROWSER_LOST', 'The browser of the solver is closed'));

      for (;;) {
        const answer = await this.send('DELETE', '', undefined, CALL_MAX_MS).catch(() => undefined);

        // Past this the call has ended by itself, and trawl expires what is left.
        if (answer?.status !== 409 || this.options.now() > this.busyUntil + CLOSE_RETRY_MS) {
          return;
        }

        await this.options.sleep(CLOSE_RETRY_MS);
      }
    })();

    return this.closing;
  }

  private async goto(url: string, signal?: AbortSignal): Promise<void> {
    const cookies = this.seeded ? [] : this.options.cookies(this.userAgent);
    const answer = await this.run(
      'POST',
      '/scrape',
      // The check is passed when the source asks, never while a page opens.
      { url, skipHttp: true, solveEmbeddedCaptchas: false, ...(cookies.length ? { cookies } : {}) },
      signal,
    );

    if (!answer.ok) {
      throw new SourceError('BROWSER_FAILED', 'The browser of the solver could not open the page', { status: answer.status });
    }

    this.seeded = true;
  }

  private async evaluate<T extends JsonValue>(script: string, argument?: JsonValue, signal?: AbortSignal): Promise<T> {
    const expression = pageExpression(script, argument);
    const startedAt = this.options.now();
    const answer = await this.run('POST', '/eval', { expression }, signal);

    if (!answer.ok) {
      // Trawl closes a session whose script did not finish in time.
      if (this.options.now() - startedAt >= Math.min(CALL_MAX_MS, this.options.deadline - startedAt)) {
        throw scriptFailure('TIMEOUT', 'The page script did not finish in time');
      }

      throw scriptFailure('SCRIPT_ERROR', 'The page script failed');
    }

    return pageResult<T>((answer.body as { value?: unknown } | undefined)?.value);
  }

  private async pass(check: SiteCheck, signal?: AbortSignal): Promise<boolean> {
    const answer = await this.run('POST', '/solveCaptchas', { awaitTypes: [check] }, signal);
    const solved = (answer.body as { solved?: unknown } | undefined)?.solved;

    return answer.ok && Array.isArray(solved) && solved.includes(check);
  }

  /** One call of the session, after the previous one, for at most what is left of the attempt. */
  private run(method: string, path: string, body: Record<string, unknown> | undefined, signal?: AbortSignal): Promise<TrawlAnswer> {
    const call = async () => {
      const until = signal ? AbortSignal.any([signal, this.ended.signal]) : this.ended.signal;

      until.throwIfAborted();
      const now = this.options.now();
      const timeoutMs = Math.min(CALL_MAX_MS, this.options.deadline - now);

      if (timeoutMs < 1) {
        throw new SourceError('CHALLENGE_SOLVER_TIMEOUT', 'The time for the check of the site is over');
      }

      this.busyUntil = now + timeoutMs;
      const answer = await this.send(method, path, body ? { ...body, maxTimeout: Math.ceil(timeoutMs) } : undefined, timeoutMs, until);

      this.busyUntil = 0;

      if (answer.status === 404 || answer.status === 410) {
        const lost = new SourceError('BROWSER_LOST', 'The solver lost its browser');

        this.lose(lost);

        throw lost;
      }

      return answer;
    };
    const result = this.last.then(call, call);

    this.last = result.catch(() => {});

    return result;
  }

  private lose(reason: SourceError): void {
    if (this.lost || this.closing) {
      return;
    }

    this.lost = reason;
    clearTimeout(this.timer);
    this.ended.abort(reason);

    for (const listener of this.listeners) {
      listener(reason);
    }

    this.listeners.clear();
  }
}
