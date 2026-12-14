import { createServer } from 'node:http';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { BrowserResponseObservation } from '@manga-happiness/extractor-sdk';
import { PlaywrightBrowserController, SessionManager, InMemorySessionStore } from '../../index.js';

describe('bounded browser response metadata', () => {
  const observationTimeoutMs = 10_000;
  let server: Server;
  let base: string;
  let browser: PlaywrightBrowserController;

  beforeEach(async () => {
    server = createServer((request, response) => {
      response.setHeader('cache-control', 'no-store');

      if (request.url?.startsWith('/metadata/')) {
        if (request.url === '/metadata/image') {
          response.writeHead(200, { 'content-type': 'image/png' });
          response.end(Buffer.alloc(5000));
        } else if (request.url === '/metadata/large') {
          response.writeHead(200, { 'content-type': 'application/json' });
          response.write('{"padding":"');
          response.end('x'.repeat(1024) + '"}');
        } else if (request.url === '/metadata/invalid') {
          response.writeHead(200, { 'content-type': 'application/json' });
          response.end('{invalid');
        } else {
          response.writeHead(200, {
            'content-type': 'application/json',
            'set-cookie': 'private=secret; Path=/; HttpOnly',
          });
          response.end(JSON.stringify({ chapter: 'one', count: 3 }));
        }

        return;
      }

      response.writeHead(200, { 'content-type': 'text/html' });
      const target = request.url === '/large' ? 'large' : request.url === '/invalid' ? 'invalid' : 'access';

      response.end(`<canvas></canvas><script>
        fetch('/metadata/${target}', {method:'POST', headers:{'content-type':'application/json'}, body:JSON.stringify({chapterId:'one'})})
          .then(response => response.text())
          .then(() => fetch('/metadata/image'))
          .then(response => response.arrayBuffer());
      </script>`);
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
    browser = new PlaywrightBrowserController({
      headless: true,
      ...(process.env.MANGA_BROWSER_EXECUTABLE ? { executablePath: process.env.MANGA_BROWSER_EXECUTABLE } : {}),
    });
  });
  afterEach(async () => {
    await browser.close();
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  });
  const openSession = () =>
    new SessionManager(new InMemorySessionStore()).open({
      sourceId: 'test.responses',
      accountId: 'default',
      networkKey: 'direct',
    });

  it('collects authorized request/JSON metadata from a canvas page without exposing cookies or image bytes', async () => {
    const session = await openSession();
    const handle = await browser.open(session);
    const responses: BrowserResponseObservation[] = [];
    const stop = handle.page.observeResponses!({ urlPrefix: `${base}/metadata/` }, (response) => responses.push(response));

    await handle.page.goto(base);
    await expect.poll(() => responses.length, { timeout: observationTimeoutMs }).toBe(2);
    const json = responses.find((response) => response.url === `${base}/metadata/access`);
    const image = responses.find((response) => response.url === `${base}/metadata/image`);

    expect(json).toMatchObject({
      requestMethod: 'POST',
      requestJson: { chapterId: 'one' },
      json: { chapter: 'one', count: 3 },
      status: 200,
    });
    expect(image).toMatchObject({ error: 'NOT_JSON' });
    expect(image!.json).toBeUndefined();
    expect(JSON.stringify(responses)).not.toMatch(/private=|secret|set-cookie/);
    expect(await handle.page.imageUrls()).toEqual([]);
    stop();
    const afterStop: BrowserResponseObservation[] = [];

    handle.page.observeResponses!({ urlPrefix: `${base}/metadata/` }, (response) => afterStop.push(response));
    await handle.page.goto(`${base}/invalid`);
    await expect.poll(() => afterStop.length, { timeout: observationTimeoutMs }).toBe(2);
    expect(responses).toHaveLength(2);
  }, 35_000);

  it('bounds chunked response bodies and reports malformed JSON without retaining it', async () => {
    const handle = await browser.open(await openSession());
    const responses: BrowserResponseObservation[] = [];

    handle.page.observeResponses!({ urlPrefix: `${base}/metadata/`, maxBodyBytes: 128 }, (response) => responses.push(response));
    await handle.page.goto(`${base}/large`);
    await expect.poll(() => responses.some((r) => r.error === 'BODY_TOO_LARGE'), { timeout: observationTimeoutMs }).toBe(true);
    await handle.page.goto(`${base}/invalid`);
    await expect.poll(() => responses.some((r) => r.error === 'INVALID_JSON'), { timeout: observationTimeoutMs }).toBe(true);
    expect(responses.every((r) => r.json === undefined)).toBe(true);
  }, 35_000);

  it('limits observations, validates bounds and removes listeners when the browser closes', async () => {
    const handle = await browser.open(await openSession());
    const responses: BrowserResponseObservation[] = [];

    expect(() => handle.page.observeResponses!({ urlPrefix: base, maxBodyBytes: 300000 }, () => {})).toThrow();
    handle.page.observeResponses!({ urlPrefix: `${base}/metadata/`, maxResponses: 1 }, (response) => responses.push(response));
    await handle.page.goto(base);
    await expect.poll(() => responses.some((r) => r.error === 'RESPONSE_LIMIT'), { timeout: observationTimeoutMs }).toBe(true);
    const count = responses.length;
    const afterLimit: BrowserResponseObservation[] = [];

    handle.page.observeResponses!({ urlPrefix: `${base}/metadata/` }, (response) => afterLimit.push(response));
    await handle.page.goto(base);
    await expect.poll(() => afterLimit.length, { timeout: observationTimeoutMs }).toBe(2);
    expect(responses).toHaveLength(count);
    await handle.close();
    expect(() => handle.page.observeResponses!({ urlPrefix: base }, () => {})).toThrow();
  }, 35_000);
});
