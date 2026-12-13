import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { pathToFileURL } from 'node:url';
import { defineSource, SourceError } from '@manga-happiness/extractor-sdk';
import type { MangasPage, SourceContext } from '@manga-happiness/extractor-sdk';
import { describe, expect, it } from 'vitest';
import { createStandaloneContext } from '../index.js';

const CHROME = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36';

describe('standalone network client', () => {
  it('sends source traffic through the Chrome-like client by default', async () => {
    const received: Record<string, string | string[] | undefined>[] = [];
    const server = createServer((request, response) => {
      received.push(request.headers);
      response.end('ok');
    });

    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    const context = await createStandaloneContext({
      sourceId: 'test.wire',
      identity: { userAgent: CHROME, policy: 'fixed' },
    });

    try {
      const { port } = server.address() as AddressInfo;

      expect(await (await context.http.request({ url: `http://127.0.0.1:${port}/` })).text()).toBe('ok');
      expect(received[0]?.['sec-ch-ua-platform']).toBe('"Linux"');
      expect(received[0]?.['user-agent']).toBe(CHROME);
    } finally {
      await context.close();
      server.closeAllConnections();
      await new Promise((resolve) => server.close(resolve));
    }
  });

  it('does not open a context when the Chrome-like client cannot load, and names the platform', async () => {
    const previous = process.env.MANGA_IMPIT_ENTRY;

    process.env.MANGA_IMPIT_ENTRY = pathToFileURL('/missing/impit/index.wrapper.js').href;

    try {
      await expect(createStandaloneContext({ sourceId: 'test.missing-client' })).rejects.toMatchObject({
        name: 'SourceError',
        code: 'UNSUPPORTED_CAPABILITY',
        message: expect.stringContaining('impit 0.14.10'),
        details: { client: 'impit', version: '0.14.10', platform: process.platform, arch: process.arch },
      });
    } finally {
      if (previous === undefined) {
        delete process.env.MANGA_IMPIT_ENTRY;
      } else {
        process.env.MANGA_IMPIT_ENTRY = previous;
      }
    }
  });
});

describe('pause of a source that blocks the server', () => {
  it('still sends requests during the pause, so a site that stops blocking answers normally', async () => {
    let blocking = true;
    const server = createServer((_request, response) => {
      if (blocking) {
        response.writeHead(403, { 'cf-mitigated': 'challenge', 'content-type': 'text/html' });
        response.end('<html>blocked</html>');

        return;
      }

      response.writeHead(200, { 'content-type': 'application/json' });
      response.end('{"items":[],"page":1,"hasNextPage":false}');
    });

    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    const { port } = server.address() as AddressInfo;
    let opens = 0;
    const context = await createStandaloneContext({
      sourceId: 'test.paused',
      identity: { userAgent: CHROME, policy: 'fixed' },
      pollIntervalMs: 5,
      timeoutMs: 60000,
      // The browser shows the site itself: no challenge a person could solve.
      browser: {
        async open(session) {
          opens++;

          return {
            sessionId: session.id,
            generation: session.generation,
            closed: false,
            page: { goto: async () => {}, observeResources: () => () => {}, imageUrls: async () => [] },
            cookies: async () => [],
            showsChallenge: async () => false,
            syncCookies: async () => {},
            onLost: () => () => {},
            close: async () => {},
          };
        },
        invalidate: async () => {},
      },
    });
    const search = defineSource(manifest, (source: SourceContext) => ({
      async getSearchManga() {
        const response = await source.http.request({ url: `http://127.0.0.1:${port}/search` });

        return (await response.json()) as MangasPage;
      },
      getMangaUpdate: unsupported,
      getPageList: unsupported,
      getImage: unsupported,
    }))(context);

    try {
      await expect(search.getSearchManga({ page: 1 })).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
      await expect(search.getSearchManga({ page: 1 })).rejects.toMatchObject({ code: 'SERVER_BLOCKED' });
      expect(opens).toBe(1);
      blocking = false;
      expect(await search.getSearchManga({ page: 1 })).toEqual({ items: [], page: 1, hasNextPage: false });
    } finally {
      await context.close();
      server.closeAllConnections();
      await new Promise((resolve) => server.close(resolve));
    }
  });
});

const manifest = {
  id: 'test.paused',
  name: 'Paused',
  version: '1.0.0',
  manifestVersion: 1 as const,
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
};
const unsupported = async () => {
  throw new SourceError('UNSUPPORTED_CAPABILITY', 'Fixture only implements search');
};
