import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { spawn } from 'node:child_process';
import type { ChildProcessWithoutNullStreams } from 'node:child_process';
import { mkdtemp } from 'node:fs/promises';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateMessage } from '@manga-happiness/runtime-protocol';
import type { ContractLevel } from '@manga-happiness/runtime-protocol';
import { encodeFrame } from '../stdio/frames.js';
import { DeliveryFiles } from '../../infrastructure/deliveries/delivery-files.js';
import { remoteDisplayAvailable } from '../../infrastructure/display/remote-display-available.js';
import {
  browserManifest,
  browserModule,
  controlledModule,
  manifest,
  search,
  storePackage,
  TestServer,
  FIXTURE_USER_AGENT,
} from '../../../test/stdio-fixtures.js';

const dist = (path: string) => fileURLToPath(new URL(`../../../dist/${path}`, import.meta.url));
const detector = new URL('../../../test/detect-playwright.mjs', import.meta.url).href;
let server: TestServer;
const children: ChildProcessWithoutNullStreams[] = [];

beforeEach(async () => {
  server = await new TestServer().start();
});
afterEach(async () => {
  for (const child of children.splice(0)) {
    child.stdin.end();
    child.kill();
  }

  await server.close();
});

/** A child process speaking frames: validated headers in, frames out. */
function processOf(
  role: 'runner' | 'solver',
  script: string,
  runtime: string,
  onMessage: (header: Record<string, unknown>) => void,
  headless = true,
  level: ContractLevel = '1.0',
) {
  const child = spawn(process.execPath, ['--import', detector, script], {
    env: { ...process.env, MANGA_RUNTIME_DIRECTORY: runtime, MANGA_SOLVER_HEADLESS: String(headless) },
  });
  let buffered = Buffer.alloc(0);
  let stderr = '';

  children.push(child);
  child.stderr.on('data', (data: Buffer) => (stderr += data.toString()));
  child.stdout.on('data', (data: Buffer) => {
    buffered = Buffer.concat([buffered, data]);

    while (buffered.byteLength >= 4 && buffered.byteLength >= 4 + buffered.readUInt32BE(0)) {
      const frame = buffered.subarray(4, 4 + buffered.readUInt32BE(0));
      const header = JSON.parse(frame.subarray(0, frame.indexOf(0x0a)).toString('utf8')) as Record<string, unknown>;

      onMessage(validateMessage(level, role, 'up', header));
      buffered = buffered.subarray(4 + frame.byteLength);
    }
  });

  return {
    child,
    stderr: () => stderr,
    send: (header: object) => {
      validateMessage(level, role, 'down', header);
      child.stdin.write(encodeFrame(header));
    },
  };
}

describe('solver process', () => {
  it('starts the runner and runs a source without loading Playwright', async () => {
    const root = await mkdtemp(join(tmpdir(), 'np-packages-'));
    const hash = await storePackage(root, controlledModule(server.base));
    const seen: Record<string, unknown>[] = [];
    const runner = processOf('runner', dist('composition/main.js'), await mkdtemp(join(tmpdir(), 'np-runtime-')), (header) =>
      seen.push(header),
    );

    await expect.poll(() => seen[0], { timeout: 10000 }).toMatchObject({ t: 'hello' });
    runner.send({
      t: 'welcome',
      level: '1.0',
      generation: 1,
      packagesRoot: root,
      settings: { workers: 1, heartbeatMs: 1000, maxChunkBytes: 65536, userAgent: FIXTURE_USER_AGENT },
    });
    runner.send({
      t: 'request',
      rid: 2,
      of: 'configure-network',
      routes: [{ sourceId: manifest.id, routeId: 'direct' }],
    });
    runner.send({
      t: 'request',
      rid: 1,
      of: 'load-revision',
      operationId: 'l',
      sourceId: manifest.id,
      revision: 'rev-1',
      hash,
      packageVersion: 1,
      manifest,
    });
    await expect.poll(() => seen.find((header) => header.t === 'reply' && header.rid === 1), { timeout: 10000 }).toBeDefined();
    runner.send(search('s', 'q'));
    await expect
      .poll(() => seen.find((header) => header.t === 'operation' && (header.operation as { state: string }).state === 'SUCCEEDED'), {
        timeout: 10000,
      })
      .toBeDefined();
    expect(runner.stderr()).not.toContain('PLAYWRIGHT_LOADED');
  }, 30000);
  it('calls the solver each request names, for solutions and for pages', async () => {
    const asked: { cmd: string; url: string; postData?: string; cookies: { name: string }[] }[] = [];
    const flare = createServer((request, response) => {
      const parts: Buffer[] = [];

      request.on('data', (part: Buffer) => parts.push(part));
      request.on('end', () => {
        asked.push(JSON.parse(Buffer.concat(parts).toString()) as (typeof asked)[number]);
        response.writeHead(200, { 'content-type': 'application/json' });
        response.end(
          JSON.stringify({
            status: 'ok',
            solution: {
              url: 'https://source.test/work',
              status: 200,
              userAgent: 'Firefox/159',
              cookies: [{ name: 'seen', value: '1' }],
              response: '<html><body>Private work page</body></html>',
            },
          }),
        );
      });
    });

    await new Promise<void>((done) => flare.listen(0, '127.0.0.1', done));
    const runtime = await mkdtemp(join(tmpdir(), 'solver-pages-runtime-'));
    const deliveries = new DeliveryFiles(runtime);
    const seen: Record<string, unknown>[] = [];
    const solver = processOf('solver', dist('composition/solver/main.js'), runtime, (header) => seen.push(header), true, '1.4');
    const reply = (rid: number) =>
      seen.find((header) => header.rid === rid) as { t: string; data: { page: string; delivery: string } } | undefined;
    const common = {
      t: 'request',
      sourceId: manifest.id,
      url: 'https://source.test/work',
      identity: { userAgent: 'Chrome/159', policy: 'allow-joint-update' },
      timeoutMs: 5000,
    };

    try {
      await expect.poll(() => seen[0], { timeout: 10000 }).toMatchObject({ t: 'hello' });
      // Since level 1.4 the handshake names no solver.
      solver.send({ t: 'welcome', level: '1.4' });
      const endpoint = `http://127.0.0.1:${(flare.address() as AddressInfo).port}`;
      const seed = () => deliveries.write([{ url: common.url, cookie: 'theme=dark; Path=/' }]);

      solver.send({ ...common, rid: 1, of: 'solve', endpoint, seed: await seed() });
      await expect
        .poll(() => reply(1), { timeout: 10000 })
        .toMatchObject({ t: 'reply', data: { userAgent: 'Firefox/159', challenge: false } });

      solver.send({ ...common, rid: 2, of: 'deliver-page', method: 'POST', form: 'action=chapters', endpoint, seed: await seed() });
      await expect.poll(() => reply(2), { timeout: 10000 }).toMatchObject({ t: 'reply' });
      expect(asked).toMatchObject([
        { cmd: 'request.get', cookies: [{ name: 'theme' }] },
        { cmd: 'request.post', postData: 'action=chapters', cookies: [{ name: 'theme' }] },
      ]);
      // The page travels only in its one-use file: no frame or log line carries it.
      expect(JSON.stringify(seen) + solver.stderr()).not.toContain('Private work page');
      await expect(deliveries.takePage(reply(2)!.data.page)).resolves.toMatchObject({
        url: common.url,
        status: 200,
        body: '<html><body>Private work page</body></html>',
      });
      await expect(deliveries.takePage(reply(2)!.data.page)).rejects.toThrow();
      await expect(deliveries.take(reply(2)!.data.delivery)).resolves.toMatchObject([{ cookie: 'seen=1; Path=/' }]);

      solver.send({ ...common, rid: 3, of: 'deliver-page', method: 'GET', endpoint: 'http://127.0.0.1:1', timeoutMs: 1000 });
      await expect.poll(() => reply(3), { timeout: 10000 }).toMatchObject({ t: 'error' });
    } finally {
      flare.closeAllConnections();
      await new Promise<void>((done) => flare.close(() => done()));
    }
  }, 30000);
  it('uses the structured proxy and Basic credentials to open a browser page', async () => {
    const target = 'http://source.invalid/page';
    const expected = 'Basic ' + Buffer.from('proxy-user:fixture%password').toString('base64');
    const authenticated: string[] = [];
    const proxy = createServer((request, response) => {
      if (request.url !== target) {
        response.writeHead(404).end();
      } else if (request.headers['proxy-authorization'] !== expected) {
        response.writeHead(407, { 'Proxy-Authenticate': 'Basic realm="fixture"' }).end();
      } else {
        authenticated.push(request.url);
        response.writeHead(200, { 'Content-Type': 'text/html' }).end('<title>Proxy fixture</title>');
      }
    });

    await new Promise<void>((done) => proxy.listen(0, '127.0.0.1', done));
    const runtime = await mkdtemp(join(tmpdir(), 'solver-proxy-runtime-'));
    const seen: Record<string, unknown>[] = [];
    const solver = processOf('solver', dist('composition/solver/main.js'), runtime, (header) => seen.push(header));

    try {
      await expect.poll(() => seen[0], { timeout: 10000 }).toMatchObject({ t: 'hello', role: 'solver' });
      solver.send({ t: 'welcome', level: '1.0', settings: { flareSolverrTimeoutMs: 60000 } });
      solver.send({
        t: 'request',
        rid: 1,
        of: 'open-browser',
        browser: 'b1',
        sourceId: 'test.browser',
        sessionId: 's1',
        sessionGeneration: 1,
        interventionId: 'i1',
        url: target,
        human: false,
        timeoutMs: 30000,
        identity: {
          userAgent: 'SolverTest/1',
          policy: 'fixed',
          proxy: { host: '127.0.0.1', port: (proxy.address() as AddressInfo).port, username: 'proxy-user', password: 'fixture%password' },
        },
      });
      await expect.poll(() => seen.find((header) => header.rid === 1), { timeout: 15000 }).toMatchObject({ t: 'reply' });
      solver.send({ t: 'request', rid: 2, of: 'browser', browser: 'b1', request: { action: 'goto', url: target } });
      await expect.poll(() => seen.find((header) => header.rid === 2), { timeout: 15000 }).toMatchObject({ t: 'reply' });
      expect(authenticated).toContain(target);
      expect(solver.stderr()).not.toContain('fixture%password');
    } finally {
      solver.child.kill();
      proxy.closeAllConnections();
      await new Promise<void>((done) => proxy.close(() => done()));
    }
  }, 60000);

  it("reports FlareSolverr's User-Agent, and its own Chromium's without FlareSolverr", async () => {
    const flareSolverr = createServer((request, response) => {
      response.writeHead(200, { 'Content-Type': 'application/json' });
      response.end(JSON.stringify({ msg: 'FlareSolverr is ready!', version: '3.5.2', userAgent: 'FlareSolverrTest/3 Chrome/150.0.0.0' }));
    });

    await new Promise<void>((done) => flareSolverr.listen(0, '127.0.0.1', done));
    const seen: Record<string, unknown>[] = [];
    const reply = (rid: number) => seen.find((header) => header.rid === rid) as { t: string; data?: Record<string, unknown> } | undefined;
    const solver = processOf('solver', dist('composition/solver/main.js'), await mkdtemp(join(tmpdir(), 'solver-ua-runtime-')), (header) =>
      seen.push(header),
    );
    const flareSolverrUrl = `http://127.0.0.1:${(flareSolverr.address() as AddressInfo).port}`;

    try {
      await expect.poll(() => seen[0], { timeout: 10000 }).toMatchObject({ t: 'hello', role: 'solver' });
      solver.send({ t: 'welcome', level: '1.0', settings: { flareSolverrUrl, flareSolverrTimeoutMs: 5000 } });
      solver.send({ t: 'request', rid: 1, of: 'user-agent' });
      await expect
        .poll(() => reply(1), { timeout: 15000 })
        .toMatchObject({ t: 'reply', data: { userAgent: 'FlareSolverrTest/3 Chrome/150.0.0.0', origin: 'flaresolverr' } });
    } finally {
      solver.child.kill();
      flareSolverr.closeAllConnections();
      await new Promise<void>((done) => flareSolverr.close(() => done()));
    }

    const browserSeen: Record<string, unknown>[] = [];
    const browserOnly = processOf(
      'solver',
      dist('composition/solver/main.js'),
      await mkdtemp(join(tmpdir(), 'solver-ua-runtime-')),
      (header) => browserSeen.push(header),
    );

    try {
      await expect.poll(() => browserSeen[0], { timeout: 10000 }).toMatchObject({ t: 'hello', role: 'solver' });
      browserOnly.send({ t: 'welcome', level: '1.0', settings: { flareSolverrTimeoutMs: 5000 } });
      browserOnly.send({ t: 'request', rid: 1, of: 'user-agent' });
      await expect
        .poll(() => browserSeen.find((header) => header.rid === 1), { timeout: 30000 })
        .toMatchObject({
          t: 'reply',
          data: {
            origin: 'browser',
            userAgent: expect.stringMatching(/^Mozilla\/5\.0 \(X11; Linux x86_64\).* Chrome\/\d+\.0\.0\.0 Safari\/537\.36$/),
          },
        });
    } finally {
      browserOnly.child.kill();
    }
  }, 60000);

  it('opens a browser with the identity the runner sends after a resolution with another User-Agent', async () => {
    // FlareSolverr answers with its own User-Agent; the runner session adopts it before it asks for a browser.
    const flareSolverr = createServer((request, response) => {
      response.writeHead(200, { 'Content-Type': 'application/json' });
      response.end(JSON.stringify({ status: 'ok', solution: { userAgent: 'FlareSolverrTest/3 Chrome/150.0.0.0', cookies: [] } }));
    });

    await new Promise<void>((done) => flareSolverr.listen(0, '127.0.0.1', done));
    const seen: Record<string, unknown>[] = [];
    const answer = (rid: number) => seen.find((header) => header.rid === rid) as { t: string; error?: { code: string } } | undefined;
    const solver = processOf(
      'solver',
      dist('composition/solver/main.js'),
      await mkdtemp(join(tmpdir(), 'solver-identity-runtime-')),
      (header) => seen.push(header),
    );
    const source = { sourceId: 'test.identity', url: server.base + '/page' };

    try {
      await expect.poll(() => seen[0], { timeout: 10000 }).toMatchObject({ t: 'hello', role: 'solver' });
      solver.send({
        t: 'welcome',
        level: '1.0',
        settings: { flareSolverrUrl: `http://127.0.0.1:${(flareSolverr.address() as AddressInfo).port}`, flareSolverrTimeoutMs: 5000 },
      });
      solver.send({
        t: 'request',
        rid: 1,
        of: 'solve',
        ...source,
        identity: { userAgent: 'Image/159', policy: 'allow-joint-update' },
        timeoutMs: 5000,
      });
      await expect.poll(() => answer(1), { timeout: 15000 }).toMatchObject({ t: 'reply' });
      solver.send({
        t: 'request',
        rid: 2,
        of: 'open-browser',
        browser: 'b1',
        ...source,
        sessionId: 's1',
        sessionGeneration: 2,
        interventionId: 'i1',
        identity: { userAgent: 'FlareSolverrTest/3 Chrome/150.0.0.0', policy: 'allow-joint-update' },
        human: false,
        timeoutMs: 30000,
      });
      await expect.poll(() => answer(2), { timeout: 30000 }).toBeDefined();
      expect(answer(2)).toMatchObject({ t: 'reply' });
    } finally {
      solver.child.kill();
      flareSolverr.closeAllConnections();
      await new Promise<void>((done) => flareSolverr.close(() => done()));
    }
  }, 60000);

  it('drives a local page and hands cookies over only as a delivery file', async () => {
    const runtime = await mkdtemp(join(tmpdir(), 'solver-runtime-'));
    const seen: Record<string, unknown>[] = [];
    const solver = processOf('solver', dist('composition/solver/main.js'), runtime, (header) => seen.push(header));
    const reply = (rid: number) =>
      seen.find((header) => header.t === 'reply' && header.rid === rid) as { data: Record<string, unknown> } | undefined;

    await expect.poll(() => seen[0], { timeout: 10000 }).toMatchObject({ t: 'hello', role: 'solver' });
    solver.send({ t: 'welcome', level: '1.0', settings: { flareSolverrTimeoutMs: 60000 } });
    const seed = await new DeliveryFiles(runtime).write([{ url: server.base + '/', cookie: 'seeded=SEEDVALUE; Path=/' }]);

    solver.send({
      t: 'request',
      rid: 1,
      of: 'open-browser',
      browser: 'b1',
      sourceId: 'test.browser',
      sessionId: 's1',
      sessionGeneration: 1,
      interventionId: 'i1',
      url: server.base + '/page',
      identity: { userAgent: 'SolverTest/1', policy: 'fixed' },
      human: false,
      timeoutMs: 30000,
      seed,
    });
    await expect.poll(() => seen.find((h) => h.rid === 1), { timeout: 30000 }).toBeDefined();
    solver.send({ t: 'request', rid: 2, of: 'browser', browser: 'b1', request: { action: 'goto', url: server.base + '/page' } });
    await expect.poll(() => reply(2), { timeout: 15000 }).toBeDefined();
    solver.send({ t: 'request', rid: 3, of: 'browser', browser: 'b1', request: { action: 'imageUrls' } });
    await expect
      .poll(() => reply(3), { timeout: 10000 })
      .toMatchObject({ data: { urls: [server.base + '/image/plain', server.base + '/blocked.png'] } });
    solver.send({ t: 'request', rid: 4, of: 'browser', browser: 'b1', request: { action: 'cookies' } });
    await expect.poll(() => reply(4), { timeout: 10000 }).toBeDefined();
    const cookies = await new DeliveryFiles(runtime).take(reply(4)!.data.delivery as string);

    // The site's own page shows no challenge; the Cloudflare interstitial does.
    solver.send({ t: 'request', rid: 6, of: 'browser', browser: 'b1', request: { action: 'challenge' } });
    await expect.poll(() => reply(6), { timeout: 10000 }).toMatchObject({ data: { challenge: false } });
    solver.send({ t: 'request', rid: 7, of: 'browser', browser: 'b1', request: { action: 'goto', url: server.base + '/interstitial' } });
    await expect.poll(() => reply(7), { timeout: 15000 }).toBeDefined();
    solver.send({ t: 'request', rid: 8, of: 'browser', browser: 'b1', request: { action: 'challenge' } });
    await expect.poll(() => reply(8), { timeout: 10000 }).toMatchObject({ data: { challenge: true } });

    expect(JSON.stringify(cookies)).toContain('COOKIEVALUE123');
    expect(JSON.stringify(cookies)).toContain('SEEDVALUE');
    expect(JSON.stringify(seen)).not.toMatch(/COOKIEVALUE123|SEEDVALUE/);
    solver.send({ t: 'request', rid: 5, of: 'close-browser', browser: 'b1', collectCookies: false });
    await expect.poll(() => reply(5), { timeout: 10000 }).toMatchObject({ data: { browser: 'b1', delivery: null } });
    expect(solver.stderr()).not.toMatch(/COOKIEVALUE123|SEEDVALUE/);
  }, 60000);
  it.each(remoteDisplayAvailable() ? [true, false] : [true])(
    'admits source browser collection only with a display (headless=%s)',
    async (headless) => {
      const root = await mkdtemp(join(tmpdir(), 'bridge-packages-'));
      const runtime = await mkdtemp(join(tmpdir(), 'bridge-runtime-'));
      const declared = browserManifest;
      const hash = await storePackage(root, browserModule(server.base), declared);
      const frames: Record<string, unknown>[] = [];
      const fromRunner: Record<string, unknown>[] = [];
      let rid = 100;
      const pending = new Map<number, (header: Record<string, unknown>) => void>();
      // eslint-disable-next-line prefer-const
      let runner: ReturnType<typeof processOf>;
      const solver = processOf(
        'solver',
        dist('composition/solver/main.js'),
        runtime,
        (header) => {
          frames.push(header);

          if (header.t === 'reply' || header.t === 'error') {
            pending.get(header.rid as number)?.(header);
          } else if (header.t === 'browser-observation') {
            runner.send({ ...header, t: 'browser-observation' });
          } else if (header.t === 'browser-lost') {
            runner.send({ t: 'browser-closed', browser: header.browser, delivery: null, lost: true });
          }
        },
        headless,
      );
      const ask = (request: Record<string, unknown>) =>
        new Promise<Record<string, unknown>>((resolve) => {
          const id = rid++;

          pending.set(id, resolve);
          solver.send({ t: 'request', rid: id, ...request });
        });

      // The test plays the backend: it relays between both processes and only sees frame headers.
      runner = processOf(
        'runner',
        dist('composition/main.js'),
        runtime,
        (header) => {
          frames.push(header);
          fromRunner.push(header);
          const { t, ...rest } = header;

          if (t === 'open-browser') {
            void ask({ of: 'open-browser', ...rest }).then((answer) =>
              runner.send(
                answer.t === 'reply'
                  ? { t: 'browser-opened', browser: rest.browser }
                  : { t: 'browser-closed', browser: rest.browser, delivery: null, lost: true },
              ),
            );
          } else if (t === 'browser-call') {
            void ask({ of: 'browser', browser: rest.browser, request: rest.request }).then((answer) =>
              runner.send(
                answer.t === 'reply'
                  ? { t: 'browser-result', call: rest.call, result: answer.data }
                  : { t: 'browser-error', call: rest.call, error: answer.error },
              ),
            );
          } else if (t === 'browser-decision') {
            solver.send(header);
          } else if (t === 'close-browser') {
            void ask({ of: 'close-browser', browser: rest.browser, collectCookies: false }).then(() =>
              runner.send({ t: 'browser-closed', browser: rest.browser, delivery: null, lost: false }),
            );
          }
        },
        headless,
      );
      await expect.poll(() => fromRunner[0], { timeout: 10000 }).toMatchObject({ t: 'hello' });
      await expect.poll(() => frames.find((header) => header.role === 'solver'), { timeout: 10000 }).toBeDefined();
      solver.send({ t: 'welcome', level: '1.0', settings: { flareSolverrTimeoutMs: 60000 } });
      runner.send({
        t: 'welcome',
        level: '1.0',
        generation: 1,
        packagesRoot: root,
        settings: { workers: 1, heartbeatMs: 1000, maxChunkBytes: 65536, userAgent: FIXTURE_USER_AGENT },
      });
      runner.send({
        t: 'request',
        rid: 1,
        of: 'load-revision',
        operationId: 'l',
        sourceId: 'test.browser',
        revision: 'rev-1',
        hash,
        packageVersion: 1,
        manifest: declared,
      });
      runner.send({ t: 'request', rid: 2, of: 'configure-network', routes: [{ sourceId: 'test.browser', routeId: 'direct' }] });
      await expect.poll(() => fromRunner.find((header) => header.rid === 1), { timeout: 10000 }).toBeDefined();
      runner.send({
        t: 'submit',
        operationId: 'collect',
        sourceId: 'test.browser',
        sourceRevision: 'rev-1',
        method: 'getPageList',
        input: { chapter: { sourceId: 'test.browser', id: 'c1', mangaId: 'm1', name: '1', url: server.base + '/page', metadata: {} } },
        wait: 'interactive',
        timeoutMs: 60000,
      });
      const done = () =>
        fromRunner.find(
          (header) =>
            header.t === 'operation' &&
            ['SUCCEEDED', 'FAILED', 'EXPIRED'].includes((header.operation as { state: string }).state) &&
            (header.operation as { operationId: string }).operationId === 'collect',
        ) as { operation: { state: string; result?: { imageUrl: string }[]; error?: { code: string } } } | undefined;

      await expect.poll(done, { timeout: 60000 }).toBeDefined();

      if (headless) {
        expect(done()!.operation).toMatchObject({ state: 'FAILED', error: { code: 'BROWSER_UNAVAILABLE' } });
        expect(fromRunner.some((header) => ['intervention', 'open-browser', 'need-solver'].includes(String(header.t)))).toBe(false);
      } else {
        expect(done()!.operation.state).toBe('SUCCEEDED');
        expect(done()!.operation.result?.map((page) => page.imageUrl)).toContain(server.base + '/image/plain');
        expect(fromRunner.some((header) => header.t === 'open-browser')).toBe(true);
      }

      expect(JSON.stringify(frames)).not.toContain('COOKIEVALUE123');
      expect(runner.stderr()).not.toContain('PLAYWRIGHT_LOADED');
    },
    90000,
  );
});
