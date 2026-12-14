import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { describe, expect, it, vi } from 'vitest';
import { SourceError } from '@manga-happiness/extractor-sdk';
import {
  AutomaticRecovery,
  PlaywrightBrowserController,
  SessionManager,
  StandaloneRecovery,
  createStandaloneContext,
  InMemorySessionStore,
} from '../../index.js';
import type { BrowserRequest, BrowserResponseObservation, JsonValue } from '@manga-happiness/extractor-sdk';

describe('source-specific browser capability', () => {
  const interventionTimeoutMs = 20_000;

  it('does not navigate or repeat verification when a source collector rejects its data', async () => {
    const server = createServer((_request, response) => {
      response.end('<canvas></canvas>');
    });

    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
    const browser = new PlaywrightBrowserController({
      headless: true,
      ...(process.env.MANGA_BROWSER_EXECUTABLE ? { executablePath: process.env.MANGA_BROWSER_EXECUTABLE } : {}),
    });
    const context = await createStandaloneContext({
      sourceId: 'test.no-repeat',
      browser,
      timeoutMs: interventionTimeoutMs,
      pollIntervalMs: 10,
    });
    let attempts = 0;

    try {
      await expect(
        context.browser!.resolve({
          url: base,
          origin: base,
          operationId: 'invalid-canvas',
          reference: {},
          reason: 'Controlled invalid manifest',
          timeoutMs: interventionTimeoutMs,
          async collect(page, signal) {
            attempts++;
            await page.goto(base, signal);

            throw new SourceError('INVALID_RESPONSE', 'Invalid controlled manifest');
          },
          validate: () => false,
        }),
      ).rejects.toMatchObject({ code: 'INVALID_RESPONSE' });
      expect(attempts).toBe(1);
    } finally {
      await context.close();
      server.closeAllConnections();
      await new Promise<void>((resolve) => server.close(() => resolve()));
    }
  }, 35_000);
  it('retains validated canvas response data and transfers final cookies to the HTTP session', async () => {
    const server = createServer((request, response) => {
      if (request.url === '/access') {
        response.writeHead(200, {
          'content-type': 'application/json',
          'set-cookie': 'reader=authorized; Path=/; HttpOnly',
        });
        response.end(JSON.stringify({ chapter: { id: 'one', pageCount: 3 } }));
      } else if (request.url === '/validate') {
        response.writeHead(request.headers.cookie?.includes('reader=authorized') ? 200 : 403);
        response.end('validated');
      } else {
        response.writeHead(200, { 'content-type': 'text/html' });
        response.end(
          '<canvas></canvas><script>fetch("/access",{method:"POST",headers:{"content-type":"application/json"},body:JSON.stringify({chapterId:"one"})}).then(response=>response.text())</script>',
        );
      }
    });

    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
    const browser = new PlaywrightBrowserController({
      headless: true,
      ...(process.env.MANGA_BROWSER_EXECUTABLE ? { executablePath: process.env.MANGA_BROWSER_EXECUTABLE } : {}),
    });
    const context = await createStandaloneContext({
      sourceId: 'test.canvas',
      browser,
      timeoutMs: interventionTimeoutMs,
    });

    try {
      const reference = { chapterId: 'one' };
      const result = await context.browser!.resolve<JsonValue>({
        operationId: 'canvas-response',
        url: base,
        origin: base,
        reason: 'Controlled canvas',
        reference,
        timeoutMs: interventionTimeoutMs,
        async collect(page, signal) {
          let observation: BrowserResponseObservation | undefined;
          const stop = page.observeResponses!({ urlPrefix: `${base}/access` }, (response) => {
            observation = response;
          });

          try {
            await page.goto(base, signal);

            while (!observation) {
              await context.clock.sleep(10, signal);
            }

            expect(observation).toMatchObject({
              requestMethod: 'POST',
              requestJson: { chapterId: 'one' },
              status: 200,
            });

            return observation.json!;
          } finally {
            stop();
          }
        },
        validate: (data) => JSON.stringify(data) === JSON.stringify({ chapter: { id: 'one', pageCount: 3 } }),
      });

      expect(result).toEqual({ chapter: { id: 'one', pageCount: 3 } });
      expect(await context.browser!.getResult!('canvas-response', reference)).toEqual(result);
      const validation = await context.http.request({ url: `${base}/validate` });

      expect(validation.status).toBe(200);
      await validation.body?.cancel();
      await context.session.installConfiguration(context.session.identity, [], {
        preserveCookies: false,
        advanceGeneration: true,
      });
      await expect(context.browser!.getResult!('canvas-response', reference)).rejects.toMatchObject({ code: 'STALE_SESSION' });
      await context.close();
      expect(await context.browser!.getResult!('canvas-response', reference)).toBeUndefined();
    } finally {
      await context.close();
      server.closeAllConnections();
      await new Promise<void>((resolve) => server.close(() => resolve()));
    }
  }, 35_000);

  it('completes from observed reader data without clearance and retains only the matching operation result', async () => {
    const server = createServer((_request, response) => {
      response.writeHead(200, { 'content-type': 'text/html' });
      response.end(
        '<html><body><img src="/chapter/one/0002.png"><img src="/chapter/one/0001.png"><img src="/unrelated/ad.png"></body></html>',
      );
    });

    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
    const browser = new PlaywrightBrowserController({
      headless: Boolean(process.env.CI) || process.platform !== 'win32',
      ...(process.env.MANGA_BROWSER_EXECUTABLE ? { executablePath: process.env.MANGA_BROWSER_EXECUTABLE } : {}),
    });
    const opened = vi.spyOn(browser, 'open');
    let solverCalls = 0;
    let now = Date.now();
    const recovery = new StandaloneRecovery(
      browser,
      new AutomaticRecovery({
        async solve() {
          solverCalls++;

          throw new Error('Must not solve source reader verification as Cloudflare');
        },
      }),
      {
        timeoutMs: interventionTimeoutMs,
        pollIntervalMs: 20,
        clock: {
          now: () => now,
          sleep: (ms, signal) =>
            new Promise((resolve, reject) => {
              const timer = setTimeout(resolve, ms);

              signal?.addEventListener(
                'abort',
                () => {
                  clearTimeout(timer);
                  reject(signal.reason);
                },
                { once: true },
              );
            }),
        },
      },
    );
    const session = await new SessionManager(new InMemorySessionStore()).open({
      sourceId: 'test.reader',
      accountId: 'default',
      networkKey: 'direct',
    });
    const capability = recovery.browserCapability(session);
    const request: BrowserRequest<string[]> = {
      operationId: 'reader-operation',
      url: `${base}/reader`,
      origin: base,
      reason: 'Reader verification required',
      reference: { mangaId: 'one', chapterId: 'chapter-1' },
      timeoutMs: interventionTimeoutMs,
      async collect(page, signal) {
        const observed = new Set<string>();
        const accept = (url: string) => {
          if (new URL(url).pathname.startsWith('/chapter/one/')) {
            observed.add(url);
          }
        };
        const stop = page.observeResources((resource) => {
          if (resource.resourceType === 'image') {
            accept(resource.url);

            return true;
          }
        });

        try {
          await page.goto(`${base}/reader`, signal);

          for (const url of await page.imageUrls()) {
            accept(url);
          }

          return [...observed].sort();
        } finally {
          stop();
        }
      },
      validate: (urls) => urls.length === 2 && urls.every((url) => url.startsWith(`${base}/chapter/one/`)),
    };

    try {
      const result = await capability.resolve(request);

      expect(result).toEqual([`${base}/chapter/one/0001.png`, `${base}/chapter/one/0002.png`]);
      expect(session.cookieHeader(base)).toBe('');
      expect(session.status).toBe('UNVALIDATED');
      expect(recovery.snapshot()[0]).toMatchObject({
        state: 'RESOLVED',
        resultAvailable: true,
        sessionValidated: false,
      });
      expect(solverCalls).toBe(0);
      expect(await capability.resolve(request)).toEqual(result);
      expect(opened).toHaveBeenCalledTimes(1);
      expect(() =>
        recovery.operationResult('reader-operation', {
          sessionId: session.id,
          generation: session.generation,
          reference: { mangaId: 'one', chapterId: 'wrong-chapter' },
        }),
      ).toThrowError(expect.objectContaining({ code: 'STALE_SESSION' }));
      now += 300001;
      expect(() =>
        recovery.operationResult('reader-operation', {
          sessionId: session.id,
          generation: session.generation,
        }),
      ).toThrowError(expect.objectContaining({ code: 'OPERATION_RESULT_EXPIRED' }));
    } finally {
      await recovery.close();
      await browser.close();
      server.closeAllConnections();
      await new Promise<void>((resolve) => server.close(() => resolve()));
    }
  }, 35_000);
});
