import { createServer } from 'node:http';
import type { Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { manifest } from './stdio-fixtures.js';

/** A PNG header and noise, which is all an image needs to be streamed. */
const PNG = Buffer.concat([Buffer.from('89504e470d0a1a0a', 'hex'), Buffer.alloc(4096, 7)]);

/**
 * A site whose reader gives the address of one page at a time: each address works once and answers with the image of its
 * page and the address of the next one, so opening the chapter again is the only way back from an address used twice.
 */
export class ChainedChapter {
  opened = 0;
  readonly used: number[] = [];
  /** Images being sent now, and the most there were at once. */
  sending = 0;
  mostSending = 0;
  /** Pages whose image fails the first time it is asked for. */
  readonly failing = new Set<number>();
  base = '';
  private server!: Server;

  constructor(readonly pages: number) {}

  async start(): Promise<this> {
    this.server = createServer((request, response) => {
      const [, kind, value] = request.url!.split('/');
      const number = Number(value);
      const json = (status: number, body: object) => {
        response.writeHead(status, { 'content-type': 'application/json' });
        response.end(JSON.stringify(body));
      };

      if (kind === 'open') {
        this.opened++;
        this.used.length = 0;

        return json(200, { pages: this.pages, next: 1 });
      }

      if (kind === 'address') {
        const again = this.used.includes(number);

        this.used.push(number);

        return void setTimeout(() => (again ? json(404, {}) : json(200, { image: `/image/${number}`, next: number + 1 })), 20);
      }

      if (this.failing.delete(number)) {
        return json(500, {});
      }

      this.mostSending = Math.max(this.mostSending, ++this.sending);
      response.writeHead(200, { 'content-type': 'image/png' });
      response.write(PNG);
      setTimeout(() => {
        this.sending--;
        response.end(PNG);
      }, 250);
    });
    await new Promise<void>((resolve) => this.server.listen(0, '127.0.0.1', resolve));
    this.base = `http://127.0.0.1:${(this.server.address() as AddressInfo).port}`;

    return this;
  }

  async close(): Promise<void> {
    this.server.closeAllConnections();
    await new Promise((resolve) => this.server.close(resolve));
  }

  /** A source of this site, which keeps where the chain is in the private references of its context. */
  module(): string {
    return `
import { defineSource, readImageResponse, SourceError } from '@manga-happiness/extractor-sdk';
export const manifest = ${JSON.stringify(manifest)};
const base = ${JSON.stringify(this.base)};
export const createSource = defineSource(manifest, (context) => {
  const get = async (path, options, code = 'HTTP_ERROR') => {
    const response = await context.http.request({ url: base + path, ...(options?.signal ? { signal: options.signal } : {}) });
    if (response.ok) return response;
    await response.body?.cancel();
    throw new SourceError(code, 'The site refused the request', { status: response.status });
  };
  return {
    async getSearchManga() { return { page: 1, hasNextPage: false, items: [] }; },
    async getMangaUpdate(input) { return { manga: input.manga }; },
    async getPreferences() { return []; },
    upstreamIdentity: { toLocal: async () => ({ works: [] }), toUpstream: async () => ({ works: [] }) },
    async getPageList(chapter, options) {
      const { pages, next } = await (await get('/open', options)).json();
      const chain = context.references.put({ next, images: {} });
      return Array.from({ length: pages }, (_, index) => ({ sourceId: manifest.id, id: chapter.id + ':' + index, chapterId: chapter.id, index, url: base + '/chapter', metadata: { chain } }));
    },
    async getImage(page, options) {
      const number = page.index + 1;
      const chain = context.references.get(page.metadata.chain);
      while (!chain.images[number]) {
        const { image, next } = await (await get('/address/' + chain.next, options, 'OPERATION_RESULT_EXPIRED')).json();
        chain.images[chain.next] = image;
        chain.next = next;
        context.references.update(page.metadata.chain, chain);
      }
      return readImageResponse(await get(chain.images[number], options), page.url);
    },
  };
});
export const sources = { [manifest.id]: { manifest, createSource } };`;
  }
}
