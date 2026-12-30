import { createServer } from 'node:http';
import type { IncomingMessage, Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { InMemorySessionStore } from '../sessions/in-memory-session-store.js';
import { SessionManager } from '../../application/services/session-manager.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import { TrawlClient } from './trawl-client.js';

const FIREFOX = 'Mozilla/5.0 (X11; Linux x86_64; rv:159.0) Gecko/20100101 Firefox/159.0';
const SITE = 'https://source.test';

interface Call {
  path: string;
  body: Record<string, unknown> | undefined;
}

/** Answers as trawl 2.0.1 does: the shapes below were recorded from it. */
class FakeTrawl {
  calls: Call[] = [];
  sessions = new Map<string, { createdAt: number; busy: boolean }>();
  limit = 4;
  /** Overrides the answer to a call, by the end of its path. */
  answers = new Map<string, (call: Call) => [number, unknown] | Promise<[number, unknown]>>();
  private server!: Server;

  async start(): Promise<string> {
    this.server = createServer((request, response) => {
      void this.answer(request).then(([status, body]) => {
        response.writeHead(status, { 'content-type': 'application/json' });
        response.end(typeof body === 'string' ? body : JSON.stringify(body));
      });
    });
    await new Promise<void>((resolve) => this.server.listen(0, '127.0.0.1', resolve));

    return `http://127.0.0.1:${(this.server.address() as AddressInfo).port}`;
  }

  async stop(): Promise<void> {
    this.server.closeAllConnections();
    await new Promise((resolve) => this.server.close(resolve));
  }

  paths(): string[] {
    return this.calls.map(({ path }) => path.replace(/manga-happiness-[0-9a-f-]{36}/, ':id'));
  }

  private async answer(request: IncomingMessage): Promise<[number, unknown]> {
    let text = '';

    for await (const chunk of request) {
      text += String(chunk);
    }

    const path = `${request.method} ${request.url}`;
    const call: Call = { path, body: text ? (JSON.parse(text) as Record<string, unknown>) : undefined };

    this.calls.push(call);

    for (const [end, answer] of this.answers) {
      if (path.endsWith(end)) {
        return answer(call);
      }
    }

    if (path === 'POST /sessions') {
      if (this.sessions.size >= this.limit) {
        return [429, { error: 'Browser session limit reached' }];
      }

      this.sessions.set(String(call.body!.id), { createdAt: Date.now(), busy: false });

      return [201, { id: call.body!.id, busy: false, keepPage: true }];
    }

    if (path === 'GET /sessions') {
      return [200, { sessions: [...this.sessions].map(([id, session]) => ({ id, ...session, keepPage: true })) }];
    }

    const id = path.split('/')[2]!;

    if (!this.sessions.has(id)) {
      return [404, { error: 'Session not found; create a new session' }];
    }

    if (request.method === 'DELETE') {
      this.sessions.delete(id);

      return [200, { status: 'ok' }];
    }

    if (path.endsWith('/eval')) {
      return [200, { value: call.body!.expression === 'navigator.userAgent' ? FIREFOX : { text: '{"ok":true}' } }];
    }

    if (path.endsWith('/solveCaptchas')) {
      return [200, { attempted: ['turnstile'], solved: ['turnstile'] }];
    }

    return path.endsWith('/cookies') ? [200, { cookies: [] }] : [200, { url: call.body!.url, html: '<html></html>', cookies: [] }];
  }
}

describe('trawl client', () => {
  let trawl: FakeTrawl;
  let client: TrawlClient;
  let session: RuntimeSession;
  let endpoint: string;

  beforeEach(async () => {
    trawl = new FakeTrawl();
    endpoint = await trawl.start();
    client = new TrawlClient({ endpoint: `${endpoint}/v1`, sleep: () => new Promise((resolve) => setTimeout(resolve, 5)) });
    session = await new SessionManager(new InMemorySessionStore()).open(
      { sourceId: 'test.source', accountId: 'default', networkKey: 'direct' },
      { identity: { userAgent: 'Mozilla/5.0 Chrome/159.0.0.0', policy: 'allow-joint-update' } },
    );
  });

  afterEach(() => trawl.stop());

  const open = (timeoutMs = 60000, signal?: AbortSignal) =>
    client.open(session, { url: `${SITE}/work`, timeoutMs, ...(signal ? { signal } : {}) });
  const store = (cookie: string, url = SITE) => session.jar.setCookie(cookie, url);
  const sent = (path: string) => trawl.calls.filter((call) => call.path.endsWith(path)).map(({ body }) => body!);

  it('drives one page from the start to the cookies and closes it', async () => {
    trawl.answers.set('/cookies', () => [
      200,
      {
        cookies: [
          {
            name: '__Host-reader',
            value: 'r',
            domain: 'source.test',
            path: '/',
            expires: -1,
            httpOnly: true,
            secure: true,
            sameSite: 'Lax',
          },
          {
            name: 'wide',
            value: 'w',
            domain: '.source.test',
            path: '/',
            expires: 4102444800,
            httpOnly: false,
            secure: true,
            sameSite: 'None',
          },
        ],
      },
    ]);
    const browser = await open();

    expect(browser.userAgent).toBe(FIREFOX);
    await browser.page.goto(`${SITE}/work`);
    await expect(browser.page.evaluate('(value) => ({ ok: value })', true)).resolves.toEqual({ ok: true });
    await expect(browser.page.pass('turnstile')).resolves.toBe(true);
    const cookies = await browser.cookies();

    expect(cookies.map(({ cookie }) => cookie.split(';')[0])).toEqual(['__Host-reader=r', 'wide=w']);
    // A `__Host-` cookie with a domain would be refused by the jar that receives it.
    expect(cookies[0]!.cookie).not.toContain('Domain');
    expect(cookies[1]!.cookie).toContain('Domain=.source.test');
    await browser.close();
    expect(trawl.paths()).toEqual([
      'POST /sessions',
      'POST /sessions/:id/eval',
      'POST /sessions/:id/scrape',
      'POST /sessions/:id/eval',
      'POST /sessions/:id/solveCaptchas',
      'GET /sessions/:id/cookies',
      'DELETE /sessions/:id',
    ]);
    expect(sent('/scrape')[0]).toMatchObject({ url: `${SITE}/work`, skipHttp: true, solveEmbeddedCaptchas: false });
    expect(sent('/solveCaptchas')[0]).toMatchObject({ awaitTypes: ['turnstile'] });
    expect(trawl.sessions.size).toBe(0);
  });

  it('starts with the visit of the session, and with its clearance only in the same browser', async () => {
    await store('visit=v; Path=/');
    await store('__Host-reader=r; Path=/; Secure; HttpOnly; SameSite=Lax');
    await store('wide=w; Path=/; Domain=source.test; Expires=Fri, 01 Jan 2100 00:00:00 GMT');
    await store('cf_clearance=c; Path=/; Domain=source.test; Secure');
    await store('other=o; Path=/', 'https://cdn.source.test');
    const first = await open();

    await first.page.goto(`${SITE}/one`);
    await first.page.goto(`${SITE}/two`);
    const [one, two] = sent('/scrape');

    expect(one!.cookies).toEqual([
      { name: 'visit', value: 'v', domain: 'source.test', path: '/', secure: false, httpOnly: false },
      { name: '__Host-reader', value: 'r', domain: 'source.test', path: '/', secure: true, httpOnly: true, sameSite: 'Lax' },
      { name: 'wide', value: 'w', domain: '.source.test', path: '/', secure: false, httpOnly: false, expires: 4102444800 },
    ]);
    expect(two).not.toHaveProperty('cookies');
    await first.close();

    await session.adoptSolution(FIREFOX, [{ url: SITE, cookie: 'cf_clearance=c; Path=/; Secure' }]);
    const second = await open();

    await second.page.goto(`${SITE}/three`);
    expect((sent('/scrape')[2]!.cookies as { name: string }[]).map(({ name }) => name)).toEqual(['cf_clearance']);
    await second.close();
  });

  it('leaves by the proxy of the session', async () => {
    const proxied = await new SessionManager(new InMemorySessionStore()).open(
      { sourceId: 'test.source', accountId: 'default', networkKey: 'proxy' },
      { identity: { userAgent: 'UA', policy: 'allow-joint-update', proxy: 'http://user:pass@proxy.test:3128' } },
    );
    const browser = await client.open(proxied, { url: SITE, timeoutMs: 60000 });

    expect(sent('POST /sessions')[0]).toMatchObject({ keepPage: true, proxy: 'http://user:pass@proxy.test:3128' });
    await browser.close();
  });

  it('runs one call at a time, each within what is left of the attempt', async () => {
    let running = 0;
    let most = 0;

    trawl.answers.set('/scrape', async () => {
      most = Math.max(most, ++running);
      await new Promise((resolve) => setTimeout(resolve, 20));
      running--;

      return [200, {}];
    });
    const browser = await open(30000);

    await Promise.all([browser.page.goto(`${SITE}/a`), browser.page.goto(`${SITE}/b`), browser.page.goto(`${SITE}/c`)]);
    expect(most).toBe(1);

    for (const { maxTimeout } of sent('/scrape')) {
      expect(maxTimeout).toBeGreaterThan(20000);
      expect(maxTimeout).toBeLessThanOrEqual(30000);
    }

    await browser.close();
    const long = await open(600000);

    await long.page.goto(`${SITE}/d`);
    expect(sent('/scrape').at(-1)!.maxTimeout).toBe(45000);
    await long.close();
  });

  it('ends at the time of the attempt and says why', async () => {
    trawl.answers.set('/solveCaptchas', () => new Promise(() => {}));
    const browser = await open(80);
    const lost = new Promise((resolve) => browser.onLost(resolve));

    await expect(browser.page.pass('turnstile')).rejects.toMatchObject({ code: 'CHALLENGE_SOLVER_TIMEOUT' });
    await expect(lost).resolves.toMatchObject({ code: 'CHALLENGE_SOLVER_TIMEOUT' });
    await browser.close();
    expect(trawl.sessions.size).toBe(0);
  });

  it('closes a session that still finishes a call nobody waits for', async () => {
    let refusals = 0;

    trawl.answers.set('/scrape', () => new Promise(() => {}));
    const browser = await open();
    const leaving = new AbortController();
    const opening = browser.page.goto(`${SITE}/slow`, leaving.signal);

    await expect.poll(() => sent('/scrape').length).toBe(1);
    leaving.abort(new Error('The reader left'));
    await expect(opening).rejects.toThrow('The reader left');
    const [id] = [...trawl.sessions.keys()];

    trawl.answers.set(`DELETE /sessions/${id}`, () => {
      if (++refusals < 3) {
        return [409, { error: 'Session is busy; retry after its request completes' }];
      }

      trawl.sessions.delete(id!);

      return [200, { status: 'ok' }];
    });
    await Promise.all([browser.close(), browser.close()]);
    expect(refusals).toBe(3);
    expect(trawl.sessions.size).toBe(0);
    await expect(browser.page.goto(SITE)).rejects.toMatchObject({ code: 'BROWSER_LOST' });
  });

  it('makes room by closing only what this application abandoned', async () => {
    const old = Date.now() - 11 * 60 * 1000;

    trawl.sessions.set('manga-happiness-old', { createdAt: old, busy: false });
    trawl.sessions.set('manga-happiness-busy', { createdAt: old, busy: true });
    trawl.sessions.set('manga-happiness-new', { createdAt: Date.now(), busy: false });
    trawl.sessions.set('someone-else', { createdAt: old, busy: false });
    const browser = await open();

    expect([...trawl.sessions.keys()].slice(0, 3)).toEqual(['manga-happiness-busy', 'manga-happiness-new', 'someone-else']);
    await browser.close();

    trawl.sessions.set('another', { createdAt: old, busy: false });
    await expect(open()).rejects.toMatchObject({ code: 'BROWSER_UNAVAILABLE', details: { status: 429 } });
  });

  it('tells a service without browser sessions from one that is offline', async () => {
    trawl.answers.set('POST /sessions', () => [404, 'NOT_FOUND']);
    await expect(open()).rejects.toMatchObject({ code: 'UNSUPPORTED_CAPABILITY' });
    const offline = new TrawlClient({ endpoint: 'http://127.0.0.1:9' });

    await expect(offline.open(session, { url: SITE, timeoutMs: 5000 })).rejects.toMatchObject({ code: 'BROWSER_UNAVAILABLE' });
  });

  it('closes the session when the browser does not start', async () => {
    trawl.answers.set('/eval', () => [500, { error: 'evaluate: broken' }]);
    await expect(open()).rejects.toMatchObject({ code: 'BROWSER_UNAVAILABLE' });
    expect(trawl.sessions.size).toBe(0);
  });

  it('never repeats what the page or trawl says about a failure', async () => {
    const browser = await open();
    const failures: unknown[] = [];

    trawl.answers.set('/eval', () => [500, { error: 'evaluate: private page text' }]);
    trawl.answers.set('/scrape', () => [500, { error: 'goto: private address' }]);
    trawl.answers.set('/solveCaptchas', () => [500, { error: 'private' }]);
    failures.push(await browser.page.evaluate('() => 1').catch((error: unknown) => error));
    failures.push(await browser.page.goto(SITE).catch((error: unknown) => error));
    await expect(browser.page.pass('turnstile')).resolves.toBe(false);

    for (const answer of [{ failure: 'SCRIPT_ERROR' }, { failure: 'RESULT_TOO_LARGE' }, { failure: 'private' }, null]) {
      trawl.answers.set('/eval', () => [200, { value: answer }]);
      failures.push(await browser.page.evaluate('() => 1').catch((error: unknown) => error));
    }

    expect(failures.map((error) => (error as { details: { reason?: string } }).details.reason)).toEqual([
      'SCRIPT_ERROR',
      undefined,
      'SCRIPT_ERROR',
      'RESULT_TOO_LARGE',
      'SCRIPT_ERROR',
      'SCRIPT_ERROR',
    ]);

    for (const error of failures) {
      expect(error).toMatchObject({ code: 'BROWSER_FAILED' });
      expect(JSON.stringify([(error as Error).message, (error as { details: unknown }).details])).not.toContain('private');
    }

    await expect(browser.page.evaluate(`() => '${'x'.repeat(64 * 1024)}'`)).rejects.toMatchObject({ code: 'INVALID_ARGUMENT' });
    await browser.close();
  });

  it('is lost when trawl no longer has its session', async () => {
    const browser = await open();
    const lost = new Promise((resolve) => browser.onLost(resolve));

    trawl.sessions.clear();
    await expect(browser.page.goto(SITE)).rejects.toMatchObject({ code: 'BROWSER_LOST' });
    await expect(lost).resolves.toMatchObject({ code: 'BROWSER_LOST' });
    await browser.close();
  });
});
