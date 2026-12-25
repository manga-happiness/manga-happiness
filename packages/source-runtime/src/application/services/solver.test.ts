import { createServer } from 'node:http';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { SourceError } from '@manga-happiness/extractor-sdk';
import {
  AutomaticRecovery,
  chromeUserAgent,
  FlareSolverrClient,
  inspectChallenge,
  isSourceBlock,
  SessionManager,
  InMemorySessionStore,
  StandaloneRecovery,
} from '../../index.js';
import type { BrowserController, RuntimeBrowser } from '../../index.js';

describe('challenge classification', () => {
  it('recognizes explicit and HTML Cloudflare evidence without treating every 403 as a challenge', async () => {
    await expect(
      inspectChallenge(new Response('blocked', { status: 403, headers: { 'cf-mitigated': 'challenge' } }), 'https://source.test'),
    ).rejects.toMatchObject({ code: 'CHALLENGE', details: { challengeSignal: 'cf-mitigated' } });
    await expect(
      inspectChallenge(
        new Response(
          '<html><title>Just a moment...</title><script src="/cdn-cgi/challenge-platform/h/g/orchestrate/chl_page/v1"></script>',
          {
            status: 200,
            headers: { 'content-type': 'text/html' },
          },
        ),
        'https://source.test',
      ),
    ).rejects.toMatchObject({ code: 'CHALLENGE' });
    const ordinary = '<html><h1>Forbidden: account permission required</h1></html>';
    const result = await inspectChallenge(
      new Response(ordinary, { status: 403, headers: { 'content-type': 'text/html' } }),
      'https://source.test',
    );

    expect(result.status).toBe(403);
    expect(await result.text()).toBe(ordinary);
    expect(isSourceBlock(new SourceError('HTTP_ERROR', 'Forbidden'))).toBe(false);
    expect(isSourceBlock(new SourceError('READER_VERIFICATION_REQUIRED', 'Reader verification required'))).toBe(true);
  });
});

describe('bounded FlareSolverr recovery', () => {
  let server: Server;
  let endpoint: string;
  /** `clear`: FlareSolverr opened the page without meeting a challenge, so its solution has no `cf_clearance`. */
  let mode: 'ok' | 'unavailable' | 'hang' | 'mismatch' | 'clear';
  let calls: number;
  let payload: Record<string, unknown>;
  const scope = { sourceId: 'test.solver', accountId: 'default', networkKey: 'same-egress' };

  beforeEach(async () => {
    calls = 0;
    mode = 'ok';
    server = createServer(async (request, response) => {
      calls++;

      // FlareSolverr's index reports the User-Agent of its browser.
      if (request.method === 'GET' && request.url === '/') {
        response.writeHead(mode === 'unavailable' ? 503 : 200, { 'content-type': 'application/json' });
        response.end(JSON.stringify({ msg: 'FlareSolverr is ready!', version: '3.5.2', userAgent: 'Solver/3 Chrome/150.0.0.0' }));

        return;
      }

      const parts: Buffer[] = [];

      for await (const chunk of request) {
        parts.push(chunk);
      }

      payload = JSON.parse(Buffer.concat(parts).toString());

      if (mode === 'hang') {
        return;
      }

      if (mode === 'unavailable') {
        response.writeHead(503);
        response.end();

        return;
      }

      response.writeHead(200, { 'content-type': 'application/json' });
      response.end(
        JSON.stringify({
          status: 'ok',
          solution: {
            userAgent: mode === 'mismatch' ? 'Different/2' : 'Configured/1',
            // The browser keeps the cookies it was given, so they come back with the solution.
            cookies: [
              ...((payload.cookies as object[] | undefined) ?? []),
              {
                name: mode === 'clear' ? 'session' : 'cf_clearance',
                value: 'controlled-clearance',
                domain: 'source.test',
                path: '/',
                secure: true,
                httpOnly: true,
              },
            ],
          },
        }),
      );
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    endpoint = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  });

  afterEach(async () => {
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  });

  it('shares one attempt and requires real validation after compatible cookies arrive', async () => {
    const session = await new SessionManager(new InMemorySessionStore()).open(scope, {
      identity: { userAgent: 'Configured/1', proxy: 'http://proxy-user:proxy-pass%40local@proxy.test:8888', policy: 'allow-joint-update' },
    });
    const recovery = new AutomaticRecovery(new FlareSolverrClient({ endpoint, networkKey: scope.networkKey, timeoutMs: 1000 }));
    const request = { interventionId: 'one-intervention', url: 'https://source.test/reader' };
    const results = await Promise.all(Array.from({ length: 10 }, () => recovery.tryOnce(session, request)));

    expect(results.every((result) => result.state === 'VALIDATION_REQUIRED' && result.challenge === true)).toBe(true);
    expect(calls).toBe(1);
    expect(payload).toMatchObject({
      cmd: 'request.get',
      maxTimeout: 1000,
      proxy: { url: 'http://proxy.test:8888', username: 'proxy-user', password: 'proxy-pass@local' },
    });
    expect(session.cookieHeader(request.url)).toBe('cf_clearance=controlled-clearance');
    expect(session.status).toBe('VALIDATING');
    expect(session.jar.getCookiesSync(request.url)[0]?.httpOnly).toBe(true);
    await recovery.tryOnce(session, request);
    expect(calls).toBe(1);
  });

  it('reads the User-Agent FlareSolverr reports and fails when it is unavailable', async () => {
    const solver = new FlareSolverrClient({ endpoint, networkKey: scope.networkKey, timeoutMs: 1000 });

    expect(await solver.userAgent()).toBe('Solver/3 Chrome/150.0.0.0');
    mode = 'unavailable';
    await expect(solver.userAgent()).rejects.toMatchObject({ code: 'HTTP_ERROR' });
  });

  it('formats the User-Agent Chrome sends for a Chromium version', () => {
    expect(chromeUserAgent('159.0.8154.6')).toBe(
      'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36',
    );
    expect(() => chromeUserAgent('HeadlessChrome')).toThrow(RangeError);
  });

  it('does not loop when the service is unavailable', async () => {
    mode = 'unavailable';
    const session = await new SessionManager(new InMemorySessionStore()).open(scope);
    const recovery = new AutomaticRecovery(new FlareSolverrClient({ endpoint, networkKey: scope.networkKey, timeoutMs: 1000 }));
    const request = { interventionId: 'failed-service', url: 'https://source.test' };

    for (let count = 0; count < 5; count++) {
      expect(await recovery.tryOnce(session, request)).toEqual({
        state: 'INTERVENTION_REQUIRED',
        reason: 'HTTP_ERROR',
      });
    }

    expect(calls).toBe(1);
    expect(session.status).toBe('WAITING_FOR_BROWSER');
  });

  it('bounds a solver that never responds', async () => {
    mode = 'hang';
    const session = await new SessionManager(new InMemorySessionStore()).open(scope);
    const recovery = new AutomaticRecovery(new FlareSolverrClient({ endpoint, networkKey: scope.networkKey, timeoutMs: 30 }));
    const start = performance.now();

    expect((await recovery.tryOnce(session, { interventionId: 'timed-out', url: 'https://source.test' })).state).toBe(
      'INTERVENTION_REQUIRED',
    );
    expect(performance.now() - start).toBeLessThan(1000);
    expect(calls).toBe(1);
  });

  it('never asks the solver for a session with a User-Agent of its own', async () => {
    mode = 'mismatch';
    const session = await new SessionManager(new InMemorySessionStore()).open(scope, {
      identity: { userAgent: 'Configured/1', policy: 'fixed' },
    });
    const recovery = new AutomaticRecovery(new FlareSolverrClient({ endpoint, networkKey: scope.networkKey }));

    expect(
      await recovery.tryOnce(session, {
        interventionId: 'own-user-agent',
        url: 'https://source.test',
      }),
    ).toEqual({ state: 'INTERVENTION_REQUIRED', reason: 'OWN_USER_AGENT' });
    expect(calls).toBe(0);
    expect(session.status).toBe('WAITING_FOR_BROWSER');
    expect(session.cookieHeader('https://source.test')).toBe('');
    expect(session.identity.userAgent).toBe('Configured/1');
  });

  it('adopts the solver User-Agent together with its cookies in a session that shares it', async () => {
    mode = 'mismatch';
    const session = await new SessionManager(new InMemorySessionStore()).open(scope, {
      identity: { userAgent: 'Configured/1', policy: 'allow-joint-update' },
    });
    const generation = session.generation;
    const recovery = new AutomaticRecovery(new FlareSolverrClient({ endpoint, networkKey: scope.networkKey }));

    expect(await recovery.tryOnce(session, { interventionId: 'updated-solver', url: 'https://source.test' })).toEqual({
      state: 'VALIDATION_REQUIRED',
      challenge: true,
    });
    expect(session.identity).toMatchObject({ userAgent: 'Different/2', policy: 'allow-joint-update' });
    expect(session.generation).toBe(generation + 1);
    expect(session.cookieHeader('https://source.test')).toBe('cf_clearance=controlled-clearance');
  });

  it('ends a verification when FlareSolverr meets no challenge and its cookies stay challenged, opening no browser', async () => {
    mode = 'clear';
    const browser = new CountedBrowsers();
    const session = await new SessionManager(new InMemorySessionStore()).open(scope, {
      identity: { userAgent: 'Configured/1', policy: 'allow-joint-update' },
    });
    const recovery = new StandaloneRecovery(
      browser,
      new AutomaticRecovery(new FlareSolverrClient({ endpoint, networkKey: scope.networkKey, timeoutMs: 1000 })),
      { pollIntervalMs: 5, timeoutMs: 60000 },
    );

    await expect(recovery.recover(session, challenge, stillChallenged)).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    expect(recovery.snapshot().map(({ state, endReason }) => ({ state, endReason }))).toEqual([
      { state: 'CANCELLED', endReason: 'SERVER_BLOCKED' },
    ]);
    expect(browser.opens).toBe(0);
    expect(calls).toBe(1);
    await recovery.close();
  });

  it('never sends the solver the clearance the site refused, which would come back as a solved challenge', async () => {
    mode = 'clear';
    const browser = new CountedBrowsers();
    const session = await new SessionManager(new InMemorySessionStore()).open(scope, {
      identity: { userAgent: 'Configured/1', policy: 'allow-joint-update' },
    });

    await session.mergeCookies(
      'https://source.test/reader',
      ['cf_clearance=refused; Path=/; Secure; HttpOnly', 'theme=dark; Path=/'],
      session.generation,
    );
    const recovery = new StandaloneRecovery(
      browser,
      new AutomaticRecovery(new FlareSolverrClient({ endpoint, networkKey: scope.networkKey, timeoutMs: 1000 })),
      { pollIntervalMs: 5, timeoutMs: 60000 },
    );

    await expect(recovery.recover(session, challenge, stillChallenged)).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    expect(payload.cookies).toMatchObject([{ name: 'theme', value: 'dark' }]);
    expect(browser.opens).toBe(0);
    await recovery.close();
  });

  it('replays from the other IP family when the cookies FlareSolverr obtained are refused, and keeps the one that works', async () => {
    const browser = new CountedBrowsers();
    const store = new InMemorySessionStore();
    const session = await new SessionManager(store).open(scope, {
      identity: { userAgent: 'Configured/1', policy: 'allow-joint-update' },
    });
    const recovery = new StandaloneRecovery(
      browser,
      new AutomaticRecovery(new FlareSolverrClient({ endpoint, networkKey: scope.networkKey, timeoutMs: 1000 })),
      { addressFamilies: () => [4, 6] },
    );
    const replays: (number | undefined)[] = [];
    // The system sends the requests over IPv6, while FlareSolverr reached the site over IPv4.
    const replay = async () => {
      replays.push(session.addressFamily);

      if (session.addressFamily !== 4) {
        throw challenge;
      }

      return 'pages';
    };

    await expect(recovery.recover(session, challenge, replay)).resolves.toBe('pages');
    expect(replays).toEqual([undefined, 4]);
    expect(calls).toBe(1);
    expect(browser.opens).toBe(0);
    expect(session.status).toBe('ACTIVE');
    expect((await store.read(session.id))!.addressFamily).toBe(4);

    // The next challenge starts from the family that already works.
    replays.length = 0;
    await expect(recovery.recover(session, challenge, replay)).resolves.toBe('pages');
    expect(replays).toEqual([4]);
    await recovery.close();
  });

  it.each([
    ['every family of the host is challenged', [4, 6] as const, undefined, [undefined, 4, 6]],
    ['the host has a single family', [4] as const, undefined, [undefined]],
    ['the session leaves by a proxy', [4, 6] as const, 'http://proxy.test:8888', [undefined]],
  ])('leaves the session as it was when %s', async (_name, available, proxy, expected) => {
    mode = 'clear';
    const session = await new SessionManager(new InMemorySessionStore()).open(scope, {
      identity: { userAgent: 'Configured/1', policy: 'allow-joint-update', ...(proxy ? { proxy } : {}) },
    });
    const recovery = new StandaloneRecovery(
      new CountedBrowsers(),
      new AutomaticRecovery(new FlareSolverrClient({ endpoint, networkKey: scope.networkKey, timeoutMs: 1000 })),
      { addressFamilies: () => available },
    );
    const replays: (number | undefined)[] = [];

    await expect(
      recovery.recover(session, challenge, async () => {
        replays.push(session.addressFamily);

        throw challenge;
      }),
    ).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
    expect(replays).toEqual(expected);
    expect(session.addressFamily).toBeUndefined();
    await recovery.close();
  });

  it('reports a non-challenge error after FlareSolverr validation without opening a browser', async () => {
    const browser = new CountedBrowsers();
    const session = await new SessionManager(new InMemorySessionStore()).open(scope, {
      identity: { userAgent: 'Configured/1', policy: 'allow-joint-update' },
    });
    const recovery = new StandaloneRecovery(
      browser,
      new AutomaticRecovery(new FlareSolverrClient({ endpoint, networkKey: scope.networkKey, timeoutMs: 1000 })),
    );
    const failure = new SourceError('HTTP_ERROR', 'Source is unavailable', { status: 503 });

    await expect(
      recovery.recover(session, challenge, async () => {
        throw failure;
      }),
    ).rejects.toBe(failure);
    expect(browser.opens).toBe(0);
    expect(calls).toBe(1);
    await recovery.close();
  });

  it('follows the usual course when FlareSolverr met a challenge and its cookies still fail', async () => {
    const browser = new CountedBrowsers();
    const session = await new SessionManager(new InMemorySessionStore()).open(scope, {
      identity: { userAgent: 'Configured/1', policy: 'allow-joint-update' },
    });
    const recovery = new StandaloneRecovery(
      browser,
      new AutomaticRecovery(new FlareSolverrClient({ endpoint, networkKey: scope.networkKey, timeoutMs: 1000 })),
      { pollIntervalMs: 5, timeoutMs: 100 },
    );

    await expect(recovery.recover(session, challenge, stillChallenged)).rejects.toMatchObject({ code: 'INTERVENTION_EXPIRED' });
    expect(browser.opens).toBe(1);
    expect(recovery.snapshot()[0]).toMatchObject({ state: 'EXPIRED', endReason: 'EXPIRED' });
    await recovery.close();
  });
});

const challenge = new SourceError('CHALLENGE', 'Controlled block', { url: 'https://source.test/api' });
const stillChallenged = async () => {
  throw challenge;
};

/** A browser that only counts openings; its page always shows a challenge, so a person stays in charge. */
class CountedBrowsers implements BrowserController {
  opens = 0;

  async open(session: { id: string; generation: number }): Promise<RuntimeBrowser> {
    this.opens++;
    let closed = false;

    return {
      sessionId: session.id,
      generation: session.generation,
      get closed() {
        return closed;
      },
      page: {
        async goto() {},
        observeResources: () => () => {},
        async imageUrls() {
          return [];
        },
      },
      cookies: async () => [],
      showsChallenge: async () => true,
      syncCookies: async () => {},
      onLost: () => () => {},
      close: async () => {
        closed = true;
      },
    };
  }
}
