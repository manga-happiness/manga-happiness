import { createServer } from 'node:http';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { defineSource, SourceError } from '@manga-happiness/extractor-sdk';
import type { MangasPage, SourceContext } from '@manga-happiness/extractor-sdk';
import { createStandaloneContext, PlaywrightBrowserController } from '../../index.js';
import type { StandaloneContext } from '../../index.js';

describe('standalone human recovery through real transport', () => {
  const interventionTimeoutMs = 20_000;
  let server: Server;
  let base: string;
  let allowed: boolean;
  let persistentBlock: boolean;
  let browserSeen: () => void;
  let context: StandaloneContext | undefined;
  let controller: PlaywrightBrowserController;

  const factory = (base: string) =>
    defineSource(
      {
        id: 'test.recovery',
        name: 'Controlled recovery',
        version: '1.0.0',
        manifestVersion: 1,
        entrypoint: 'index.mjs',
        language: 'pt-BR',
        capabilities: {
          popular: false,
          latestUpdates: false,
          filters: false,
          dynamicFilters: false,
          preferences: false,
          browserVerification: false,
          imageUrlResolution: false,
        },
      },
      (context: SourceContext) => ({
        async getSearchManga(_input, options) {
          const response = await context.http.request({
            url: `${base}/api`,
            ...(options?.signal ? { signal: options.signal } : {}),
          });

          if (!response.ok) {
            throw new SourceError('HTTP_ERROR', 'Controlled source is still blocked');
          }

          return response.json() as Promise<MangasPage>;
        },
        async getMangaUpdate() {
          throw new SourceError('UNSUPPORTED_CAPABILITY', 'Fixture only implements search');
        },
        async getPageList() {
          throw new SourceError('UNSUPPORTED_CAPABILITY', 'Fixture only implements search');
        },
        async getImage() {
          throw new SourceError('UNSUPPORTED_CAPABILITY', 'Fixture only implements search');
        },
      }),
    );

  beforeEach(async () => {
    allowed = false;
    persistentBlock = false;
    browserSeen = () => {};
    controller = new PlaywrightBrowserController({
      headless: Boolean(process.env.CI) || process.platform !== 'win32',
      ...(process.env.MANGA_BROWSER_EXECUTABLE ? { executablePath: process.env.MANGA_BROWSER_EXECUTABLE } : {}),
    });
    server = createServer((request, response) => {
      if (request.url === '/human-state') {
        response.writeHead(200, {
          'content-type': 'application/json',
          'cache-control': 'no-store',
          ...(allowed ? { 'set-cookie': 'human=verified; Path=/; HttpOnly' } : {}),
        });
        response.end('{}');

        return;
      }

      if (request.url === '/api' && request.headers['sec-fetch-mode'] === 'navigate') {
        browserSeen();
      }

      if (request.headers.cookie?.includes('human=verified') && !persistentBlock) {
        response.writeHead(200, { 'content-type': 'application/json' });
        response.end(
          JSON.stringify({
            items: [
              {
                sourceId: 'test.recovery',
                id: 'manga-1',
                title: 'Recovered',
                url: `${base}/manga`,
                metadata: {},
              },
            ],
            page: 1,
            hasNextPage: false,
          }),
        );

        return;
      }

      response.writeHead(403, { 'cf-mitigated': 'challenge', 'content-type': 'text/html' });
      response.end(
        // The page a person sees is the challenge interstitial, so the verification waits for them.
        '<html><head><script>window._cf_chl_opt = {};</script></head><body>Controlled human intervention<script>setInterval(()=>fetch("/human-state",{cache:"no-store"}),25)</script></body></html>',
      );
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  });

  afterEach(async () => {
    await context?.close();
    context = undefined;
    await controller.close();
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  });

  it('continues the same public method after a valid local browser intervention', async () => {
    context = await createStandaloneContext({
      sourceId: 'test.recovery',
      browser: controller,
      pollIntervalMs: 50,
      timeoutMs: interventionTimeoutMs,
      requestsPerSecond: 100,
    });
    const source = factory(base)(context);
    const seen = new Promise<void>((resolve) => {
      browserSeen = resolve;
    });
    const [result] = await Promise.all([
      source.getSearchManga({ page: 1 }),
      seen.then(() => {
        allowed = true;
      }),
    ]);

    expect(result.items[0]?.title).toBe('Recovered');
    expect(context.session.cookieHeader(base)).toContain('human=verified');
    expect(context.session.status).toBe('ACTIVE');
  }, 35_000);

  it('does not release a session merely because the browser now has a cookie', async () => {
    persistentBlock = true;
    context = await createStandaloneContext({
      sourceId: 'test.recovery',
      browser: controller,
      pollIntervalMs: 50,
      timeoutMs: interventionTimeoutMs,
      requestsPerSecond: 100,
    });
    const source = factory(base)(context);
    const cancel = new AbortController();
    const seen = new Promise<void>((resolve) => {
      browserSeen = resolve;
    });
    let settled = false;
    const pending = source.getSearchManga({ page: 1 }, { signal: cancel.signal });

    void pending.then(
      () => {
        settled = true;
      },
      () => {
        settled = true;
      },
    );
    const rejected = expect(pending).rejects.toMatchObject({ name: 'AbortError' });

    await seen;
    allowed = true;
    await expect.poll(() => context!.session.cookieHeader(base), { timeout: 10_000 }).toContain('human=verified');
    await new Promise((resolve) => setTimeout(resolve, 150));
    expect(settled).toBe(false);
    expect(context.session.status).not.toBe('ACTIVE');
    cancel.abort();
    await rejected;
  }, 35_000);
});
