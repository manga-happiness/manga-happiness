import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { describe, expect, it } from 'vitest';
import { createDefaultContext, DefaultHttpTransport, fetchImage, MemorySession } from '../../index.js';
import type { Page } from '../../index.js';

const page: Page = {
  sourceId: 'test.images',
  id: 'page-1',
  chapterId: 'chapter-1',
  index: 0,
  url: '/expired',
  metadata: { token: 'opaque' },
};
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jVZkAAAAASUVORK5CYII=', 'base64');

describe('streaming source image acquisition', () => {
  it('resolves late and uses source Referer plus the shared cookie session', async () => {
    let observed = '';
    const server = createServer((request, response) => {
      observed = request.url!;

      // An image from another origin carries only the origin of the page, as in a browser.
      if (
        request.headers.referer !== 'http://reader.test/' ||
        request.headers.cookie !== 'reader=verified' ||
        request.headers['sec-fetch-dest'] !== 'image'
      ) {
        response.writeHead(403);
        response.end();

        return;
      }

      response.writeHead(200, { 'content-type': 'image/png', 'content-length': png.byteLength });
      response.end(png);
    });

    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;

    try {
      const session = new MemorySession();

      session.mergeCookies(base, ['reader=verified; Path=/; HttpOnly'], session.generation);
      const context = createDefaultContext({ http: new DefaultHttpTransport({ session }) });
      let resolved = 0;
      const image = await fetchImage(context, page, {}, async (reference) => {
        expect(reference.metadata.token).toBe('opaque');
        resolved++;

        return {
          url: `${base}/image?fresh=${resolved}`,
          headers: { Referer: 'http://reader.test/chapter' },
        };
      });

      expect(observed).toBe('/image?fresh=1');
      expect(image.contentType).toBe('image/png');
      expect(image.contentLength).toBe(png.byteLength);
      expect(Buffer.from(await new Response(image.body).arrayBuffer())).toEqual(png);
      expect(resolved).toBe(1);
    } finally {
      server.closeAllConnections();
      await new Promise<void>((resolve) => server.close(() => resolve()));
    }
  });

  it('keeps backpressure instead of collecting a large image into memory', async () => {
    let pulls = 0;
    let cancelled = false;
    const context = createDefaultContext({
      http: {
        async request() {
          return new Response(
            new ReadableStream<Uint8Array>(
              {
                pull(control) {
                  pulls++;
                  control.enqueue(pulls === 1 ? png : new Uint8Array(1024 * 1024));
                },
                cancel() {
                  cancelled = true;
                },
              },
              { highWaterMark: 0 },
            ),
            { headers: { 'content-type': 'image/png' } },
          );
        },
      },
    });
    const image = await fetchImage(context, page);

    expect(pulls).toBe(1);
    const reader = image.body.getReader();

    expect((await reader.read()).value).toEqual(png);
    expect(pulls).toBe(1);
    expect((await reader.read()).value?.byteLength).toBe(1024 * 1024);
    expect(pulls).toBe(2);
    await image.cancel();
    expect(cancelled).toBe(true);
    await expect(reader.read()).rejects.toMatchObject({ name: 'AbortError' });
  });

  it.each([
    ['<html><head><script>window._cf_chl_opt = {};</script></head></html>', 'CHALLENGE'],
    ['<html><head><title>502 Bad Gateway</title></head><body>Cloudflare</body></html>', 'INVALID_IMAGE'],
  ])('classifies markup mislabeled as JPEG (%s)', async (html, code) => {
    let cancelled = false;
    const context = createDefaultContext({
      http: {
        async request() {
          return new Response(
            new ReadableStream<Uint8Array>({
              start(control) {
                const prefix = '<!-- response from an image proxy -->';

                control.enqueue(new TextEncoder().encode(prefix));
                control.enqueue(new TextEncoder().encode(html.padEnd(8192)));
              },
              cancel() {
                cancelled = true;
              },
            }),
            { headers: { 'content-type': 'image/jpeg' } },
          );
        },
      },
    });

    await expect(fetchImage(context, page)).rejects.toMatchObject({ code });
    expect(cancelled).toBe(true);
  });
});
