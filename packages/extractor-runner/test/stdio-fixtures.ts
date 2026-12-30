import { createHash } from 'node:crypto';
import { createServer } from 'node:http';
import type { IncomingMessage, Server, ServerResponse } from 'node:http';
import { mkdir, mkdtemp, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { AddressInfo } from 'node:net';
import type { OperationSnapshot, PackageManifest, RunnerUpMessage } from '@manga-happiness/runtime-protocol';
import { Runner } from '../src/composition/runner.js';
import type { RunnerOptions } from '../src/composition/runner-options.js';

export const workerScript = new URL('../dist/composition/worker/source-worker.js', import.meta.url);
/** The User-Agent the backend shares with the runner in these tests. */
export const FIXTURE_USER_AGENT = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36';

export const manifest: PackageManifest = {
  manifestVersion: 1,
  id: 'test.controlled',
  name: 'Controlled source',
  language: 'en-us',
  version: '1.0.0',
  entrypoint: 'index.mjs',
  capabilities: {
    popular: false,
    latestUpdates: false,
    filters: false,
    dynamicFilters: false,
    preferences: true,
    browserVerification: false,
    imageUrlResolution: false,
    upstreamIdentity: 'offline',
  },
};

/** Source module run by workers; every network call goes to the test server at [base]. */
export function controlledModule(base: string, exported: PackageManifest = manifest): string {
  return `
import { defineSource, readImageResponse, SourceError, sourceLog } from '@manga-happiness/extractor-sdk';
export const manifest = ${JSON.stringify(exported)};
const base = ${JSON.stringify(base)};
export const createSource = defineSource(manifest, (context) => ({
  async getSearchManga(input, options) {
    if (input.query === 'loop') { for (;;) {} }
    if (input.query === 'console') {
      console.log('source text on stdout');
      process.stdout.write('more text');
      for (const status of [404, 503]) {
        const response = await context.http.request({ url: base + '/private/' + status + '?token=private-query', signal: options?.signal });
        await response.body?.cancel();
      }
    }
    if (input.query === 'log') {
      sourceLog(context).warn('page without image', { cdn: 'b', source: 'other-source' });
      console.warn('console warning');
      console.debug('debug detail');
      process.stdout.write(JSON.stringify({ v: 1, t: new Date().toISOString(), l: 'error', m: 'forged', ctx: { source: 'forged' } }) + String.fromCharCode(10));
    }
    // A source that tries to raise its own priority; the host keeps the class of the operation.
    const claim = input.query === 'claim' ? { priority: 'interactive' } : {};
    // A source that opens a page as a browser would, through the worker bridge.
    const intent = input.query === 'navigate' ? { destination: 'document', initiator: base + '/home' } : {};
    const response = await context.http.request({ url: base + '/search?q=' + encodeURIComponent(input.query ?? ''), signal: options?.signal, ...claim, ...intent });
    if (!response.ok) {
      await response.body?.cancel();
      if (input.query === 'misclassified-forbidden') {
        throw new SourceError('CHALLENGE', 'Legacy source guessed a challenge', { url: base, status: response.status });
      }
      throw new SourceError('HTTP_ERROR', 'Fixture request failed', { status: response.status });
    }
    if (input.query?.startsWith('slow-log')) { console.warn('after ' + input.query); }
    const body = await response.json();
    const ref = context.references.put({ token: body.token });
    return { page: 1, hasNextPage: false, items: [{ sourceId: manifest.id, id: '18446744073709551615', title: body.title + ':' + (context.preferences.suffix ?? ''), url: base + '/manga', metadata: { ref } }] };
  },
  async getMangaUpdate(input) { return { manga: input.manga }; },
  async getPageList(chapter) { return [{ sourceId: manifest.id, id: chapter.id + ':0', chapterId: chapter.id, index: 0, url: base + '/image/plain', metadata: {} }]; },
  async getImage(page, options) {
    const kind = page.metadata.kind ?? 'plain';
    const response = await context.http.request({ url: base + '/image/' + kind, signal: options?.signal });
    const image = await readImageResponse(response, base + '/image/' + kind);
    if (kind === 'transformed') {
      return { ...image, body: image.body.pipeThrough(new TransformStream()) };
    }
    return image;
  },
  async getPreferences() { return [{ id: 'suffix', label: 'Suffix', type: 'text', defaultValue: 'none' }]; },
  upstreamIdentity: {
    async toLocal(input) {
      // Answers by the backup ID it receives, so tests see which ID reached the source.
      const manga = input.upstreamSourceId === undefined ? null : { id: 'from-' + input.upstreamSourceId };
      return { works: input.works.map((work) => ({ key: work.key, manga, chapters: [] })) };
    },
    async toUpstream(input) { return { works: input.works.map((work) => ({ key: work.key, url: null, chapters: [] })) }; },
  },
}));
export const sources = { [manifest.id]: { manifest, createSource } };`;
}

const plainCapabilities = { ...manifest.capabilities };

delete plainCapabilities.upstreamIdentity;

export const browserManifest: PackageManifest = {
  ...manifest,
  id: 'test.browser',
  capabilities: { ...plainCapabilities, browserVerification: true },
};

/** A source whose page list needs a browser collection, run by the solver through the backend. */
export function browserModule(base: string): string {
  const declared = browserManifest;

  return `
import { defineSource } from '@manga-happiness/extractor-sdk';
export const manifest = ${JSON.stringify(declared)};
const base = ${JSON.stringify(base)};
export const createSource = defineSource(manifest, (context) => ({
  async getSearchManga() { return { page: 1, hasNextPage: false, items: [] }; },
  async getMangaUpdate(input) { return { manga: input.manga }; },
  async getImage() { throw new Error('unused'); },
  async getPageList(chapter, options) {
    // Nothing is retained for a new operation: the SDK contract answers undefined, never null.
    const retained = options?.operationId ? await context.browser.getResult(options.operationId, { chapterId: chapter.id }) : undefined;
    if (retained !== undefined) throw new Error('A new operation has no retained browser result: ' + JSON.stringify(retained));
    const collected = await context.browser.resolve({
      url: base + '/page',
      origin: base,
      reason: 'Reader verification',
      reference: { chapterId: chapter.id },
      timeoutMs: 30000,
      operationId: options?.operationId,
      signal: options?.signal,
      async collect(page, signal) {
        const seen = [];
        const stop = page.observeResources((resource) => { seen.push(resource.url); return resource.url.endsWith('/blocked.png'); });
        await page.goto(base + '/page', signal);
        const urls = await page.imageUrls();
        stop();
        return { urls, seen: seen.length };
      },
      validate: (result) => result.urls.length > 0,
    });
    return collected.urls.map((url, index) => ({ sourceId: manifest.id, id: chapter.id + ':' + index, chapterId: chapter.id, index, url, imageUrl: url, metadata: {} }));
  },
}));
export const sources = { [manifest.id]: { manifest, createSource } };`;
}

export const automationManifest: PackageManifest = {
  ...manifest,
  id: 'test.automation',
  minimumSdk: '1.2.0',
  capabilities: { ...plainCapabilities, browserAutomation: true },
};

/**
 * A source that reads data from a page by an automatic browser task: the query names the task (`title`
 * evaluates the page title, `hang` never ends, `slow` outlives the task's time).
 */
export function automationModule(base: string): string {
  return `
import { defineSource } from '@manga-happiness/extractor-sdk';
export const manifest = ${JSON.stringify(automationManifest)};
const base = ${JSON.stringify(base)};
export const createSource = defineSource(manifest, (context) => ({
  async getSearchManga(input, options) {
    const value = await context.browser.run({
      url: base + '/robots.txt',
      origin: base,
      reason: 'Controlled keys',
      timeoutMs: input.query === 'slow' ? 1500 : 30000,
      operationId: options?.operationId,
      signal: options?.signal,
      async run(page, signal) {
        if (input.query === 'hang' || input.query === 'slow') return new Promise(() => {});
        await page.goto(base + '/page', signal);
        return page.evaluate('(prefix) => prefix + document.images.length', 'images:');
      },
    });
    return { page: 1, hasNextPage: false, items: [{ sourceId: manifest.id, id: 'w1', title: value, url: base + '/manga', metadata: {} }] };
  },
  async getMangaUpdate(input) { return { manga: input.manga }; },
  async getPageList() { return []; },
  async getImage() { throw new Error('unused'); },
}));
export const sources = { [manifest.id]: { manifest, createSource } };`;
}

/**
 * A source whose reader asks for a check of the site: it offers an automatic way through it beside the one of a person,
 * binds what it authorizes to the session once the check answers and refuses it in any other generation, as real ones do.
 */
export function siteCheckModule(base: string): string {
  return `
import { defineSource, SourceError } from '@manga-happiness/extractor-sdk';
export const manifest = ${JSON.stringify(browserManifest)};
const base = ${JSON.stringify(base)};
export const createSource = defineSource(manifest, (context) => ({
  async getSearchManga() { return { page: 1, hasNextPage: false, items: [] }; },
  async getMangaUpdate(input) { return { manga: input.manga }; },
  async getPageList(chapter, options) {
    const reader = await context.browser.resolve({
      url: base + '/reader',
      origin: base,
      reason: 'Reader verification',
      reference: { chapterId: chapter.id },
      timeoutMs: 30000,
      operationId: options?.operationId,
      signal: options?.signal,
      async collect(page, signal) {
        await page.goto(base + '/page', signal);
        return { by: 'person', pages: (await page.imageUrls()).length };
      },
      automatic: {
        checks: ['turnstile'],
        async collect(page, signal) {
          await page.goto(base + '/reader', signal);
          const state = await page.evaluate('() => "reader-state"', undefined, signal);
          if (state.limited) throw new SourceError('SOURCE_LIMITED', 'The site makes its visitors wait', { pausedUntil: state.limited });
          if (!(await page.pass('turnstile', signal))) throw new SourceError('BROWSER_FAILED', 'The check did not pass');
          return page.evaluate('() => "reader-pages"', undefined, signal);
        },
      },
      validate: (result) => result.pages > 0,
    });
    const { generation } = context.sessionScope;
    return Array.from({ length: reader.pages }, (_, index) => ({
      sourceId: manifest.id, id: chapter.id + ':' + index, chapterId: chapter.id, index, url: base + '/reader',
      imageUrl: base + '/image.png', metadata: { generation, by: reader.by },
    }));
  },
  async getImage(page) {
    if (page.metadata.generation !== context.sessionScope.generation) throw new SourceError('STALE_SESSION', 'Authorized for another session');
    throw new SourceError('HTTP_ERROR', 'Reached the image as ' + page.metadata.by, { status: 418 });
  },
}));
export const sources = { [manifest.id]: { manifest, createSource } };`;
}

/** Writes a package into `<root>/<hash>/files` as the backend store does. */
export async function storePackage(root: string, module: string, declared: PackageManifest = manifest): Promise<string> {
  const hash = createHash('sha256').update(module).update(JSON.stringify(declared)).digest('hex');
  const files = join(root, hash, 'files');

  await mkdir(files, { recursive: true });
  await writeFile(join(files, 'sources.json'), JSON.stringify({ sources: [declared] }));
  await writeFile(join(files, 'index.mjs'), module);

  return hash;
}

/**
 * A PNG-typed body of [size] bytes sent in small chunks so relays and pauses are observable; large enough that
 * any HTTP client delivers it in many chunks.
 */
export const IMAGE_BYTES = 4 * 1024 * 1024;

export class TestServer {
  readonly requests: string[] = [];
  /** The User-Agent of each request, in order. */
  readonly userAgents: string[] = [];
  /** The fetch metadata of each request, in order. */
  readonly fetchModes: (string | undefined)[] = [];
  private held: (() => void)[] = [];
  private server: Server;
  base = '';

  constructor() {
    this.server = createServer((request, response) => void this.handle(request, response));
  }

  async start(): Promise<this> {
    await new Promise<void>((resolve) => this.server.listen(0, '127.0.0.1', resolve));
    this.base = `http://127.0.0.1:${(this.server.address() as AddressInfo).port}`;

    return this;
  }

  /** Lets every held `slow` request answer. */
  release(): void {
    for (const release of this.held.splice(0)) {
      release();
    }
  }

  /** Lets the oldest held `slow` request answer. */
  releaseOne(): void {
    this.held.shift()?.();
  }

  get waiting(): number {
    return this.held.length;
  }

  async close(): Promise<void> {
    this.release();
    this.server.closeAllConnections();
    await new Promise<void>((resolve) => this.server.close(() => resolve()));
  }

  private async handle(request: IncomingMessage, response: ServerResponse): Promise<void> {
    const url = new URL(request.url ?? '/', this.base);

    this.requests.push(url.pathname + url.search);
    this.userAgents.push(request.headers['user-agent'] ?? '');
    this.fetchModes.push(request.headers['sec-fetch-mode'] as string | undefined);

    if (url.pathname === '/search') {
      const query = url.searchParams.get('q');

      if (query?.endsWith('-forbidden')) {
        response.writeHead(403, {
          'content-type': 'text/html',
          ...(query === 'challenge-forbidden' ? { 'cf-mitigated': 'challenge' } : {}),
        });
        const example = query === 'inert-forbidden' ? '<!-- <script>window._cf_chl_opt = {};</script> -->' : '';

        response.end(
          `<html><title>Just a moment...</title><p>Access denied</p><div id="cf-chl-widget" class="cf-turnstile"></div>${example}</html>`,
        );

        return;
      }

      if (url.searchParams.get('q') === 'console') {
        response.writeHead(302, { location: '/search?q=private-redirect' }).end();

        return;
      }

      if (url.searchParams.get('q')?.startsWith('slow')) {
        await new Promise<void>((resolve) => this.held.push(resolve));
      }

      response.writeHead(200, { 'content-type': 'application/json' });
      response.end(JSON.stringify({ title: 'Found ' + url.searchParams.get('q'), token: 'private-token' }));

      return;
    }

    if (url.pathname.startsWith('/private/')) {
      response.writeHead(Number(url.pathname.split('/').at(-1)), { 'set-cookie': 'fixture=private-cookie; Path=/' });
      response.end('private-body');

      return;
    }

    if (url.pathname === '/interstitial') {
      response.writeHead(403, { 'content-type': 'text/html' });
      response.end('<html><head><script>window._cf_chl_opt = {};</script></head><body>Checking your browser</body></html>');

      return;
    }

    if (url.pathname === '/page') {
      response.writeHead(200, { 'content-type': 'text/html', 'set-cookie': 'browsersecret=COOKIEVALUE123; Path=/' });
      response.end(`<html><body><img src="${this.base}/image/plain"><img src="${this.base}/blocked.png"></body></html>`);

      return;
    }

    if (url.pathname.startsWith('/image/')) {
      response.writeHead(200, { 'content-type': 'image/png', 'content-length': String(IMAGE_BYTES) });
      const png = Buffer.alloc(IMAGE_BYTES, 7);

      Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]).copy(png);

      for (let offset = 0; offset < png.byteLength; offset += 16 * 1024) {
        if (url.pathname === '/image/held' && offset === 64 * 1024) {
          await new Promise<void>((resolve) => this.held.push(resolve));
        }

        response.write(png.subarray(offset, offset + 16 * 1024));
        await new Promise((resolve) => setImmediate(resolve));
      }

      response.end();

      return;
    }

    response.writeHead(404).end();
  }
}

/** A runner over a fresh package root, collecting what it publishes and streams. */
export async function fixtureRunner(
  server: { base: string },
  options: Partial<RunnerOptions> = {},
  module = controlledModule(server.base),
) {
  const root = await mkdtemp(join(tmpdir(), 'runner-packages-'));
  const runtime = await mkdtemp(join(tmpdir(), 'runner-runtime-'));
  const hash = await storePackage(root, module);
  const messages: RunnerUpMessage[] = [];
  const images = new Map<string, Buffer[]>();
  const runner = new Runner({
    packagesRoot: root,
    runtimeDirectory: runtime,
    workers: 2,
    userAgent: FIXTURE_USER_AGENT,
    workerScript,
    log: () => {},
    events: { publish: (message) => messages.push(structuredClone(message)) },
    images: {
      stream: async (operationId, _interactive, next) => {
        const chunks: Buffer[] = [];

        images.set(operationId, chunks);
        let bytes = 0;

        for (let chunk = await next(); chunk; chunk = await next()) {
          chunks.push(Buffer.from(chunk));
          bytes += chunk.byteLength;
        }

        return bytes;
      },
    },
    ...options,
  });

  await runner.request({ t: 'request', rid: 2, of: 'configure-network', routes: [{ sourceId: manifest.id, routeId: 'direct' }] });
  const load = (revision = 'rev-1') =>
    runner.request({
      t: 'request',
      rid: 1,
      of: 'load-revision',
      operationId: 'load',
      sourceId: manifest.id,
      revision,
      hash,
      packageVersion: 1,
      manifest,
    });
  const operation = (id: string) =>
    [...messages].reverse().find((message) => message.t === 'operation' && message.operation.operationId === id) as
      { t: 'operation'; operation: OperationSnapshot } | undefined;

  return { runner, root, runtime, hash, messages, images, load, operation };
}

export const search = (operationId: string, query: string, wait: 'interactive' | 'background' = 'interactive') => ({
  t: 'submit' as const,
  operationId,
  sourceId: manifest.id,
  sourceRevision: 'rev-1',
  method: 'getSearchManga' as const,
  input: { page: 1, query },
  wait,
});

export const image = (operationId: string, kind: string, wait: 'interactive' | 'background' = 'background') => ({
  t: 'submit' as const,
  operationId,
  sourceId: manifest.id,
  sourceRevision: 'rev-1',
  method: 'getImage' as const,
  input: {
    page: { sourceId: manifest.id, id: 'c:0', chapterId: 'c', index: 0, url: 'https://example.test/c', metadata: { kind } },
  },
  wait,
});
