import { createServer } from 'node:http';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { DefaultHttpTransport, MemorySession } from '../../index.js';

describe('controlled source HTTP transport', () => {
  it('rejects a forbidden redirect without requesting its target or holding a transfer slot', async () => {
    const http = new DefaultHttpTransport({ maxConcurrent: 1, requestsPerSecond: 10000 });

    try {
      await expect(http.request({ url: `${base}/redirect`, redirect: 'error' })).rejects.toMatchObject({
        code: 'HTTP_ERROR',
        details: { status: 302 },
      });
      expect(calls).toEqual(['/redirect']);
      await (await http.request({ url: `${base}/after` })).text();
      expect(calls).toEqual(['/redirect', '/after']);
    } finally {
      await http.close();
    }
  });
  let server: Server;
  let base: string;
  let calls: string[];

  beforeEach(async () => {
    calls = [];
    server = createServer((request, response) => {
      calls.push(request.url!);

      if (request.url === '/seed') {
        response.setHeader('set-cookie', [
          'scoped=one; Path=/area; HttpOnly',
          'root=two; Path=/',
          'foreign=bad; Domain=elsewhere.test; Path=/',
        ]);
      }

      if (request.url === '/redirect') {
        response.writeHead(302, { location: '/area/check', 'set-cookie': 'redirect=yes; Path=/' });
        response.end();

        return;
      }

      if (request.url === '/challenge') {
        response.writeHead(403, { 'cf-mitigated': 'challenge', 'content-type': 'text/html' });
        response.end('<html>challenge</html>');

        return;
      }

      if (request.url === '/slow-body') {
        response.writeHead(200, { 'content-type': 'image/png' });
        response.write(new Uint8Array([1, 2, 3]));

        return;
      }

      if (request.url === '/slow-headers') {
        const timer = setTimeout(() => response.end('late'), 5000);

        response.on('close', () => clearTimeout(timer));

        return;
      }

      response.writeHead(200, { 'content-type': 'application/json' });
      response.end(
        JSON.stringify({
          userAgent: request.headers['user-agent'],
          cookie: request.headers.cookie ?? '',
        }),
      );
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  });

  afterEach(async () => {
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  });

  it('types an unreachable source as a retryable HTTP error without its low-level message', async () => {
    const closed = createServer();

    await new Promise<void>((resolve) => closed.listen(0, '127.0.0.1', resolve));
    const port = (closed.address() as AddressInfo).port;

    await new Promise<void>((resolve) => closed.close(() => resolve()));
    const http = new DefaultHttpTransport({ requestsPerSecond: 10000 });

    try {
      const failure = await http.request({ url: `http://127.0.0.1:${port}/private?token=secret` }).catch((error: unknown) => error);

      expect(failure).toMatchObject({
        name: 'SourceError',
        code: 'HTTP_ERROR',
        details: { url: `http://127.0.0.1:${port}`, network: true },
      });
      expect(JSON.stringify((failure as { details: unknown }).details)).not.toContain('secret');
      // A cancelled request stays a cancellation, not a network failure.
      const cancelled = new AbortController();

      cancelled.abort();
      await expect(http.request({ url: `${base}/after`, signal: cancelled.signal })).rejects.not.toMatchObject({ code: 'HTTP_ERROR' });
    } finally {
      await http.close();
    }
  });
  it('uses CookieJar path/domain scoping and preserves HttpOnly cookies', async () => {
    const session = new MemorySession({ userAgent: 'Configured/1.0', policy: 'fixed' });
    const http = new DefaultHttpTransport({ session, requestsPerSecond: 10000 });

    await (await http.request({ url: `${base}/seed` })).text();
    const inside = await (await http.request({ url: `${base}/area/check` })).json();

    expect(inside).toMatchObject({ userAgent: 'Configured/1.0' });
    expect(inside.cookie).toContain('scoped=one');
    expect(inside.cookie).toContain('root=two');
    expect(inside.cookie).not.toContain('foreign');
    const outside = await (await http.request({ url: `${base}/other` })).json();

    expect(outside.cookie).toBe('root=two');
    expect(session.cookieHeader('https://unrelated.test/area')).toBe('');
    expect(session.jar.getCookiesSync(`${base}/area/check`).find((c) => c.key === 'scoped')?.httpOnly).toBe(true);
  });

  it('rejects protected headers before any network access', async () => {
    const http = new DefaultHttpTransport();

    for (const name of ['User-Agent', 'uSeR-aGeNt', 'Cookie', 'COOKIE']) {
      await expect(http.request({ url: base, headers: { [name]: 'override' } })).rejects.toMatchObject({ code: 'IDENTITY_CONFLICT' });
    }

    expect(calls).toEqual([]);
  });

  it('merges redirect cookies before following the next URL', async () => {
    const http = new DefaultHttpTransport({ requestsPerSecond: 10000 });
    const response = await http.request({ url: `${base}/redirect` });

    expect(response.url).toBe(`${base}/area/check`);
    expect(await response.json()).toMatchObject({ cookie: 'redirect=yes' });
    expect(calls).toEqual(['/redirect', '/area/check']);
  });

  it('cancels queued and active requests and releases their capacity', async () => {
    const http = new DefaultHttpTransport({ maxConcurrent: 1, requestsPerSecond: 10000 });
    const first = await http.request({ url: `${base}/slow-body` });
    const controller = new AbortController();
    const queued = http.request({ url: `${base}/must-not-start`, signal: controller.signal });
    const rejection = expect(queued).rejects.toMatchObject({ name: 'AbortError' });

    controller.abort();
    await rejection;
    await first.body!.cancel();
    const next = await http.request({ url: `${base}/after-cancel` });

    expect(await next.json()).toBeDefined();
    expect(calls).not.toContain('/must-not-start');
  });

  it('handles cancellation racing with a released slot without leaking the reservation', async () => {
    const http = new DefaultHttpTransport({ maxConcurrent: 1, requestsPerSecond: 10000 });
    const first = await http.request({ url: `${base}/slow-body` });
    const controller = new AbortController();
    const queued = http.request({ url: `${base}/race`, signal: controller.signal });
    const rejection = expect(queued).rejects.toMatchObject({ name: 'AbortError' });
    const cancelling = first.body!.cancel();

    controller.abort();
    await cancelling;
    await rejection;
    await (await http.request({ url: `${base}/still-available`, timeoutMs: 1000 })).text();
  });

  it('times out both header waits and held body streams', async () => {
    const http = new DefaultHttpTransport({ maxConcurrent: 1, requestsPerSecond: 10000 });

    await expect(http.request({ url: `${base}/slow-headers`, timeoutMs: 30 })).rejects.toMatchObject({ name: 'TimeoutError' });
    const held = await http.request({ url: `${base}/slow-body`, timeoutMs: 30 });

    await expect(held.text()).rejects.toMatchObject({ name: 'TimeoutError' });
    await (await http.request({ url: base, timeoutMs: 1000 })).text();
  });

  it('enforces source request spacing on catalogue requests too', async () => {
    const http = new DefaultHttpTransport({ requestsPerSecond: 10, maxConcurrent: 2 });
    const start = performance.now();

    await Promise.all([1, 2, 3].map(async (n) => (await http.request({ url: `${base}/catalog/${n}` })).text()));
    expect(performance.now() - start).toBeGreaterThanOrEqual(180);
    expect(calls).toHaveLength(3);
  });

  it('lets an interactive request pass a waiting background one on a saturated origin, across redirects', async () => {
    const http = new DefaultHttpTransport({ maxConcurrent: 2, requestsPerSecond: 10000 });
    const pause = () => new Promise((resolve) => setTimeout(resolve, 30));

    try {
      const first = await http.request({ url: `${base}/slow-body`, priority: 'background' });
      const second = await http.request({ url: `${base}/slow-body`, priority: 'background' });
      const reading = http.request({ url: `${base}/redirect`, priority: 'interactive' });
      const download = http.request({ url: `${base}/slow-body`, priority: 'background' });
      const later = http.request({ url: `${base}/queued`, priority: 'background' });

      await pause();
      expect(calls).toEqual(['/slow-body', '/slow-body']);
      // Background keeps one request in flight, so the freed slot goes to reading; its redirect
      // frees it again for the waiting download and asks for a slot again, still as interactive.
      await first.body!.cancel();
      const held = await download;

      await pause();
      await second.body!.cancel();
      const read = await reading;

      expect(read.url).toBe(`${base}/area/check`);
      expect(calls).toEqual(['/slow-body', '/slow-body', '/redirect', '/slow-body', '/area/check']);
      await read.text();
      await (await later).text();
      await held.body!.cancel();
      expect(calls.at(-1)).toBe('/queued');
    } finally {
      await http.close();
    }
  });

  it('keeps arrival order for requests without a class', async () => {
    const http = new DefaultHttpTransport({ maxConcurrent: 1, requestsPerSecond: 10000 });

    try {
      const holder = await http.request({ url: `${base}/slow-body` });
      const queued = ['/a', '/b', '/c'].map(async (path) => (await http.request({ url: `${base}${path}` })).text());

      await new Promise((resolve) => setTimeout(resolve, 30));
      await holder.body!.cancel();
      await Promise.all(queued);

      expect(calls).toEqual(['/slow-body', '/a', '/b', '/c']);
    } finally {
      await http.close();
    }
  });

  it('classifies challenge headers before a parser sees the body', async () => {
    const http = new DefaultHttpTransport();

    await expect(http.request({ url: `${base}/challenge` })).rejects.toMatchObject({
      code: 'CHALLENGE',
    });
  });
});
