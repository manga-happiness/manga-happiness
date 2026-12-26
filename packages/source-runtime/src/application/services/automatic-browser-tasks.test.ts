import { createServer } from 'node:http';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type { BrowserPage, BrowserTask, JsonValue } from '@manga-happiness/extractor-sdk';
import {
  createStandaloneContext,
  InMemorySessionStore,
  PlaywrightBrowserController,
  SessionManager,
  StandaloneRecovery,
} from '../../index.js';
import type { BrowserController, RuntimeBrowser, RuntimeSession, StandaloneContext } from '../../index.js';

const task = (base: string, run: BrowserTask['run'], timeoutMs = 20000): BrowserTask => ({
  url: `${base}/robots.txt`,
  origin: base,
  reason: 'controlled keys',
  timeoutMs,
  run,
});

describe('automatic browser tasks in Chromium', () => {
  let server: Server;
  let base: string;
  let cookies: (string | undefined)[];
  let context: StandaloneContext | undefined;
  let controller: PlaywrightBrowserController;

  beforeEach(async () => {
    cookies = [];
    controller = new PlaywrightBrowserController({
      // Automatic browsers are headless whatever the verification browser uses.
      headless: false,
      ...(process.env.MANGA_BROWSER_EXECUTABLE ? { executablePath: process.env.MANGA_BROWSER_EXECUTABLE } : {}),
    });
    server = createServer((request, response) => {
      cookies.push(request.headers.cookie);
      response.writeHead(200, {
        'content-type': request.url === '/robots.txt' ? 'text/plain' : 'text/html',
        // A site that forbids eval must still run the source's script.
        'content-security-policy': "script-src 'self'",
        'set-cookie': 'task_cookie=from-site; Path=/',
      });
      response.end(request.url === '/robots.txt' ? 'User-agent: *' : '<html><body>site</body></html>');
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
    context = await createStandaloneContext({
      sourceId: 'test.automation',
      identity: { userAgent: 'ControlledTask/1', policy: 'fixed' },
      browser: controller,
    });
    await context.session.installConfiguration(context.session.identity, [{ url: `${base}/`, cookie: 'session_cookie=kept; Path=/' }], {
      preserveCookies: true,
      advanceGeneration: false,
    });
  });

  afterEach(async () => {
    await context?.close();
    context = undefined;
    await controller.close();
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  });

  it('evaluates source scripts with the session cookies and never hands the site cookies back', async () => {
    const result = await context!.browser!.run!(
      task(base, async (page, signal) => {
        await page.goto(`${base}/robots.txt`, signal);

        return page.evaluate!('async (input) => ({ prefix: input.prefix, cookie: document.cookie.includes("session_cookie=kept") })', {
          prefix: 'utl',
        });
      }),
    );

    expect(result).toEqual({ prefix: 'utl', cookie: true });
    expect(cookies[0]).toContain('session_cookie=kept');
    expect(context!.session.jar.getCookiesSync(`${base}/`).map((cookie) => cookie.key)).toEqual(['session_cookie']);
    // An automatic task publishes no verification.
    expect(context!.controls.snapshot()).toEqual([]);
  }, 60000);

  it("never presents a solver's User-Agent or the cookies that only work with it", async () => {
    const session = context!.session;

    await session.installConfiguration({ userAgent: 'Browser/1', policy: 'allow-joint-update' }, [], {
      preserveCookies: true,
      advanceGeneration: true,
    });
    await session.adoptSolution('SolverFirefox/159', [
      { url: `${base}/`, cookie: 'cf_clearance=solved; Path=/' },
      { url: `${base}/`, cookie: 'session_cookie=kept; Path=/' },
    ]);
    const generation = session.generation;
    const userAgent = await context!.browser!.run!(
      task(base, async (page, signal) => {
        await page.goto(`${base}/robots.txt`, signal);

        return page.evaluate!('() => navigator.userAgent', null);
      }),
    );

    expect(userAgent).toBe('Browser/1');
    expect(cookies[0]).toBe('session_cookie=kept');
    // The source goes on with the solution.
    expect(session.identity.userAgent).toBe('SolverFirefox/159');
    expect(session.generation).toBe(generation);
    expect(session.cookieHeader(`${base}/`)).toContain('cf_clearance=solved');
  }, 60000);

  it('reports script failures by their reason only', async () => {
    const failures = await context!.browser!.run!(
      task(base, async (page, signal) => {
        await page.goto(`${base}/robots.txt`, signal);
        const reasons: JsonValue[] = [];

        for (const script of [
          '() => { throw new Error("private page text") }',
          '() => () => 1',
          `() => "x".repeat(${1024 * 1024 + 1})`,
          '(',
        ]) {
          const failure = await page.evaluate!(script).catch((error: unknown) => error);

          expect(String((failure as Error).message)).not.toContain('private');
          reasons.push((failure as SourceError).details.reason as string);
        }

        return reasons;
      }),
    );

    expect(failures).toEqual(['SCRIPT_ERROR', 'NOT_JSON', 'RESULT_TOO_LARGE', 'SCRIPT_ERROR']);
  }, 60000);

  it('ends a task past its time and closes its browser', async () => {
    let page: BrowserPage | undefined;

    await expect(
      context!.browser!.run!(
        task(
          base,
          async (opened) => {
            page = opened;

            return new Promise(() => {});
          },
          1000,
        ),
      ),
    ).rejects.toMatchObject({ code: 'BROWSER_FAILED', details: { reason: 'TIMEOUT' } });
    await expect(page!.goto(`${base}/robots.txt`)).rejects.toThrow();
  }, 60000);
});

describe('automatic browser task admission', () => {
  const opened: string[] = [];
  const fakeBrowser = (): RuntimeBrowser => {
    let closed = false;

    return {
      sessionId: 'session',
      generation: 1,
      page: { goto: async () => {}, observeResources: () => () => {}, imageUrls: async () => [] },
      get closed() {
        return closed;
      },
      cookies: async () => [],
      showsChallenge: async () => false,
      syncCookies: async () => {
        throw new Error('A task never syncs cookies');
      },
      onLost: () => () => {},
      close: async () => {
        closed = true;
        opened.push('closed');
      },
    };
  };
  const controller: BrowserController = {
    open: async () => {
      throw new Error('A task never opens a verification browser');
    },
    openAutomatic: async (_session, _signal, opening) => {
      opened.push(`opened:${opening?.wait.wait}`);

      return fakeBrowser();
    },
  };
  const session = async (): Promise<RuntimeSession> =>
    new SessionManager(new InMemorySessionStore()).open(
      { sourceId: 'test.queue', accountId: 'default', networkKey: 'direct' },
      { identity: { userAgent: 'Queue/1', policy: 'fixed' } },
    );

  beforeEach(() => {
    opened.length = 0;
  });

  it('runs one task at a time in its private queue and frees the slot on cancellation', async () => {
    const recovery = new StandaloneRecovery(controller, undefined, { waitOf: () => ({ wait: 'background' }) });
    const runtime = await session();
    let finish!: (value: JsonValue) => void;
    const first = recovery.runTask(runtime, {
      ...task('https://queue.test', () => new Promise((resolve) => (finish = resolve))),
      operationId: 'op-1',
    });
    const cancelled = new AbortController();
    const second = recovery.runTask(runtime, { ...task('https://queue.test', async () => 'second'), signal: cancelled.signal });

    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(opened).toEqual(['opened:background']);
    cancelled.abort(new SourceError('CANCELLED', 'left the screen'));
    await expect(second).rejects.toMatchObject({ code: 'CANCELLED' });

    const third = recovery.runTask(
      runtime,
      task('https://queue.test', async () => 'third'),
    );

    finish('first');
    await expect(first).resolves.toBe('first');
    await expect(third).resolves.toBe('third');
    expect(opened).toEqual(['opened:background', 'closed', 'opened:interactive', 'closed']);
  });

  it('refuses a task whose URL leaves its origin, and a host without automatic browsers', async () => {
    const recovery = new StandaloneRecovery(controller);

    await expect(
      recovery.runTask(await session(), { ...task('https://queue.test', async () => null), origin: 'https://other.test' }),
    ).rejects.toMatchObject({
      code: 'INVALID_ARGUMENT',
    });
    expect(new StandaloneRecovery({ open: controller.open }).browserCapability(await session()).run).toBeUndefined();
  });
});
