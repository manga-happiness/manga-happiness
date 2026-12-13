import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { mkdtemp, readdir, readFile, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import type { SessionSnapshot } from '@manga-happiness/runtime-protocol';
import {
  controlledModule,
  fixtureRunner,
  IMAGE_BYTES,
  image,
  manifest,
  search,
  storePackage,
  TestServer,
} from '../../test/stdio-fixtures.js';

let server: TestServer;

beforeEach(async () => {
  server = await new TestServer().start();
});
afterEach(async () => {
  await server.close();
});

describe('runner over the worker pool', () => {
  it('uses the configured proxy and interrupts an operation when the route changes', async () => {
    const attempts: { target: string | undefined; auth: string | undefined }[] = [];
    const proxy = createServer((request) => {
      attempts.push({ target: request.url, auth: request.headers['proxy-authorization'] });
    });
    const origin = new URL(server.base);

    await new Promise<void>((ready) => proxy.listen(0, '127.0.0.1', ready));
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();
      await runner.request({
        t: 'request',
        rid: 3,
        of: 'configure-network',
        routes: [
          {
            sourceId: manifest.id,
            routeId: 'private-route',
            proxy: { host: '127.0.0.1', port: (proxy.address() as AddressInfo).port, username: 'proxy-user', password: 'proxy-password' },
          },
        ],
      });
      await runner.submit(search('proxied', 'slow'));
      await expect.poll(() => attempts.length).toBe(1);
      const expected = [
        { target: new URL('/search?q=slow', origin).href, auth: 'Basic ' + Buffer.from('proxy-user:proxy-password').toString('base64') },
      ];

      expect(attempts).toEqual(expected);
      await runner.request({ t: 'request', rid: 4, of: 'configure-network', routes: [{ sourceId: manifest.id, routeId: 'direct' }] });
      expect(operation('proxied')?.operation).toMatchObject({ state: 'FAILED', error: { code: 'SESSION_INVALIDATED', retryable: true } });
      await runner.submit(search('direct', 'new'));
      await expect.poll(() => operation('direct')?.operation.state).toBe('SUCCEEDED');
      expect(attempts).toEqual(expected);
    } finally {
      proxy.closeAllConnections();
      await runner.close();
      await new Promise<void>((done) => proxy.close(() => done()));
    }
  }, 15000);

  it('waits for the shared User-Agent, follows a new one and keeps a session User-Agent of its own', async () => {
    const { runner, load, operation, messages } = await fixtureRunner(server, { userAgent: '' });
    const settings = { workers: 2, heartbeatMs: 1000, maxChunkBytes: 65536 };
    const session = () =>
      [...messages].reverse().find((message) => message.t === 'session') as { t: 'session'; session: SessionSnapshot } | undefined;
    const run = async (id: string) => {
      await runner.submit(search(id, id));
      await expect.poll(() => operation(id)?.operation.state).toBe('SUCCEEDED');

      return server.userAgents.at(-1);
    };

    try {
      await load();
      await expect(runner.submit(search('early', 'x'))).rejects.toMatchObject({ code: 'RUNTIME_UNAVAILABLE' });
      await runner.request({ t: 'request', rid: 3, of: 'configure', settings: { ...settings, userAgent: 'Shared/1' } });
      expect(await run('first')).toBe('Shared/1');
      expect(session()?.session.ownUserAgent).toBe(false);
      const before = session()!.session.generation;

      // A new shared User-Agent changes the session in place, with a new generation.
      await runner.request({ t: 'request', rid: 4, of: 'configure', settings: { ...settings, userAgent: 'Shared/2' } });
      expect(await run('second')).toBe('Shared/2');
      expect(session()!.session.generation).toBe(before + 1);

      // A User-Agent of its own stays when the shared one changes, until the session follows it again.
      await runner.request({
        t: 'request',
        rid: 5,
        of: 'configure-session',
        sessionId: session()!.session.id,
        expectedGeneration: session()!.session.generation,
        identity: { userAgent: 'Own/1', policy: 'fixed' },
        cookies: [],
      });
      expect(session()?.session.ownUserAgent).toBe(true);
      await runner.request({ t: 'request', rid: 6, of: 'configure', settings: { ...settings, userAgent: 'Shared/3' } });
      expect(await run('own')).toBe('Own/1');
      await runner.request({
        t: 'request',
        rid: 7,
        of: 'configure-session',
        sessionId: session()!.session.id,
        expectedGeneration: session()!.session.generation,
        identity: { userAgent: 'Ignored/1', policy: 'allow-joint-update' },
        cookies: [],
      });
      expect(await run('shared')).toBe('Shared/3');
      expect(session()?.session.ownUserAgent).toBe(false);
    } finally {
      await runner.close();
    }
  }, 15000);

  it('runs a source loaded from the read-only store and keeps references on the main thread', async () => {
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();
      await runner.submit(search('one', 'manga'));
      await expect.poll(() => operation('one')?.operation.state).toBe('SUCCEEDED');
      const result = operation('one')!.operation.result as { items: { title: string; metadata: { ref: string } }[] };

      expect(result.items[0]!.title).toBe('Found manga:');
      expect(JSON.stringify(result)).not.toContain('private-token');
      expect(server.requests).toContain('/search?q=manga');
    } finally {
      await runner.close();
    }
  });
  it('answers a resubmitted operation with its known state and refuses a conflicting one', async () => {
    const { runner, load } = await fixtureRunner(server);

    try {
      await load();
      const first = await runner.submit(search('same', 'slow'));
      const again = await runner.submit(search('same', 'slow'));

      expect(again.operationId).toBe(first.operationId);
      await expect.poll(() => server.waiting).toBe(1);
      await expect(runner.submit(search('same', 'other'))).rejects.toMatchObject({ code: 'OPERATION_CONFLICT' });
    } finally {
      await runner.close();
    }
  });
  it('runs two operations of the same source in parallel', async () => {
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();
      await runner.submit(search('a', 'slow', 'background'));
      await runner.submit(search('b', 'slow', 'interactive'));
      await expect.poll(() => server.waiting).toBe(2);
      server.release();
      await expect.poll(() => [operation('a')?.operation.state, operation('b')?.operation.state]).toEqual(['SUCCEEDED', 'SUCCEEDED']);
    } finally {
      await runner.close();
    }
  });
  it('replaces a worker stuck in synchronous source code without affecting another worker', async () => {
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();
      await runner.submit(search('slow', 'slow', 'interactive'));
      await expect.poll(() => server.waiting).toBe(1);
      await runner.submit({ ...search('loop', 'loop', 'background'), timeoutMs: 500 });
      await expect.poll(() => operation('loop')?.operation.state, { timeout: 5000 }).toMatch(/EXPIRED|FAILED/);
      server.release();
      await expect.poll(() => operation('slow')?.operation.state).toBe('SUCCEEDED');
      await runner.submit(search('after', 'again', 'background'));
      await expect.poll(() => operation('after')?.operation.state, { timeout: 5000 }).toBe('SUCCEEDED');
      expect(runner.workers).toBe(2);
    } finally {
      await runner.close();
    }
  }, 20000);
  it('runs interactive work on an idle general worker while the reserved one is busy', async () => {
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();
      // The first interactive operation takes the reserved worker and blocks it.
      await runner.submit({ ...search('stuck', 'loop', 'interactive'), timeoutMs: 4000 });
      await runner.submit(image('page', 'plain', 'interactive'));
      await expect.poll(() => operation('page')?.operation.state, { timeout: 2500 }).toBe('STREAMED');
      expect(operation('stuck')?.operation.state).toBe('RUNNING');
    } finally {
      await runner.close();
    }
  }, 20000);
  it('never runs background work on the reserved worker', async () => {
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();
      // Background work blocks the only general worker; more background work waits behind it.
      await runner.submit({ ...search('stuck', 'loop', 'background'), timeoutMs: 4000 });
      await runner.submit(search('queued', 'slow', 'background'));
      await new Promise((resolve) => setTimeout(resolve, 1000));
      expect(server.waiting).toBe(0);
      // The reserved worker is free for interactive work.
      await runner.submit(search('reader', 'slow', 'interactive'));
      await expect.poll(() => server.waiting).toBe(1);
      expect(server.requests).toEqual(['/search?q=slow']);
      expect(operation('stuck')?.operation.state).toBe('RUNNING');
    } finally {
      await runner.close();
    }
  }, 20000);
  it('gives a freed source slot to an interactive image before waiting background work', async () => {
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();

      // Four background requests hold every slot of the origin.
      for (const id of ['b1', 'b2', 'b3', 'b4']) {
        await runner.submit(search(id, 'slow', 'background'));
      }

      await expect.poll(() => server.waiting).toBe(4);
      await runner.submit(search('queued', 'after', 'background'));
      await new Promise((resolve) => setTimeout(resolve, 200));
      await runner.submit(image('page', 'plain', 'interactive'));
      await new Promise((resolve) => setTimeout(resolve, 200));
      server.releaseOne();
      await expect.poll(() => operation('page')?.operation.state).toBe('STREAMED');
      await expect.poll(() => operation('queued')?.operation.state).toBe('SUCCEEDED');

      expect(server.requests.slice(4)).toEqual(['/image/plain', '/search?q=after']);
    } finally {
      await runner.close();
    }
  });
  it('keeps the class of a background operation whose source marks a request interactive', async () => {
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();

      for (const id of ['b1', 'b2', 'b3', 'b4']) {
        await runner.submit(search(id, 'slow', 'background'));
      }

      await expect.poll(() => server.waiting).toBe(4);
      await runner.submit(search('queued', 'after', 'background'));
      await new Promise((resolve) => setTimeout(resolve, 200));
      await runner.submit(search('claimer', 'claim', 'background'));
      await new Promise((resolve) => setTimeout(resolve, 200));
      server.releaseOne();
      await expect
        .poll(() => [operation('queued')?.operation.state, operation('claimer')?.operation.state])
        .toEqual(['SUCCEEDED', 'SUCCEEDED']);

      // Both are background: arrival order, the claim changes nothing.
      expect(server.requests.slice(4)).toEqual(['/search?q=after', '/search?q=claim']);
    } finally {
      await runner.close();
    }
  });
  it('shrinks the pool only after the work of surplus workers ends', async () => {
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();
      await runner.submit(search('i', 'slow', 'interactive'));
      await runner.submit(search('b', 'slow', 'background'));
      await expect.poll(() => server.waiting).toBe(2);
      runner.resize(1);
      expect(runner.workers).toBe(1);
      server.release();
      await expect.poll(() => [operation('i')?.operation.state, operation('b')?.operation.state]).toEqual(['SUCCEEDED', 'SUCCEEDED']);
    } finally {
      await runner.close();
    }
  });
  it('relays an unchanged image response without passing its bytes through the worker', async () => {
    const { runner, load, operation, images } = await fixtureRunner(server);

    try {
      await load();
      await runner.submit(image('relayed', 'plain'));
      await expect.poll(() => operation('relayed')?.operation.state).toBe('STREAMED');
      const relayed = runner.diagnostics().bodyChunksToWorkers;

      expect(Buffer.concat(images.get('relayed')!).byteLength).toBe(IMAGE_BYTES);
      // Validation reads only the first chunks; the rest goes straight from the main thread.
      expect(relayed, 'chunks read by the worker to validate a relayed image').toBeLessThan(4);
      await runner.submit(image('transformed', 'transformed'));
      await expect.poll(() => operation('transformed')?.operation.state).toBe('STREAMED');
      expect(Buffer.concat(images.get('transformed')!).byteLength).toBe(IMAGE_BYTES);
      // Every chunk of a transformed image goes through the worker. The HTTP client reads at most about 400 KiB at a
      // time, so the image arrives in no fewer than IMAGE_BYTES / 512 KiB chunks, well above a relayed image's.
      expect(runner.diagnostics().bodyChunksToWorkers - relayed, 'chunks of a transformed image through the worker').toBeGreaterThanOrEqual(
        IMAGE_BYTES / (512 * 1024),
      );
    } finally {
      await runner.close();
    }
  });
  it('carries the declared destination of a source request through the worker bridge', async () => {
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();
      await runner.submit(search('intent', 'navigate'));
      await expect.poll(() => operation('intent')?.operation.state).toBe('SUCCEEDED');
      // The Chrome-like client sends the navigation metadata the transport built from the destination.
      expect(server.fetchModes.at(-1)).toBe('navigate');
    } finally {
      await runner.close();
    }
  });
  it('applies saved preferences by rebuilding worker instances', async () => {
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();
      const saved = (await runner.request({
        t: 'request',
        rid: 2,
        of: 'save-preferences',
        sourceId: manifest.id,
        revision: 'rev-1',
        values: { suffix: 'custom' },
      })) as { values: { suffix: string } };

      expect(saved.values.suffix).toBe('custom');
      await runner.submit(search('pref', 'x'));
      await expect.poll(() => operation('pref')?.operation.state).toBe('SUCCEEDED');
      expect(JSON.stringify(operation('pref')!.operation.result)).toContain('Found x:custom');
    } finally {
      await runner.close();
    }
  });
  it('runs offline identity conversions and checks the returned keys', async () => {
    const { runner, load, operation } = await fixtureRunner(server);

    try {
      await load();
      await runner.submit({
        t: 'submit',
        operationId: 'identity',
        sourceId: manifest.id,
        sourceRevision: 'rev-1',
        method: 'upstream-identity',
        input: { mode: 'offline', direction: 'toLocal', works: [{ key: 'w1', url: 'https://example.test/w1', chapters: [] }] },
        wait: 'background',
      });
      await expect.poll(() => operation('identity')?.operation.state).toBe('SUCCEEDED');
      expect(operation('identity')!.operation.result).toEqual({ direction: 'toLocal', works: [{ key: 'w1', manga: null, chapters: [] }] });
    } finally {
      await runner.close();
    }
  });
  it.each(['offline', 'online'] as const)(
    'loads a source with accepted upstream IDs and passes the backup ID to its %s conversion',
    async (mode) => {
      const { runner, root, operation } = await fixtureRunner(server);
      const accepting = {
        ...manifest,
        capabilities: { ...manifest.capabilities, upstreamIdentity: mode },
        acceptedUpstreamSourceIds: ['784276282691018699', '2254206691424219256'],
      };
      const hash = await storePackage(root, controlledModule(server.base, accepting), accepting);
      const convert = (operationId: string, upstreamSourceId?: string) =>
        runner.submit({
          t: 'submit',
          operationId,
          sourceId: manifest.id,
          sourceRevision: 'rev-2',
          method: 'upstream-identity',
          input: {
            mode,
            direction: 'toLocal',
            ...(upstreamSourceId === undefined ? {} : { upstreamSourceId }),
            works: [{ key: 'w1', url: 'https://example.test/w1', chapters: [] }],
          },
          wait: 'background',
        });
      const converted = (operationId: string) =>
        (operation(operationId)!.operation.result as { works: { manga: unknown }[] }).works[0]!.manga;

      try {
        await runner.request({
          t: 'request',
          rid: 1,
          of: 'load-revision',
          operationId: 'load',
          sourceId: manifest.id,
          revision: 'rev-2',
          hash,
          packageVersion: 1,
          manifest: accepting,
        });
        await convert('current', '784276282691018699');
        await convert('renamed', '2254206691424219256');
        await convert('without');
        await expect
          .poll(() => ['current', 'renamed', 'without'].map((id) => operation(id)?.operation.state))
          .toEqual(['SUCCEEDED', 'SUCCEEDED', 'SUCCEEDED']);
        expect(converted('current')).toEqual({ id: 'from-784276282691018699' });
        expect(converted('renamed')).toEqual({ id: 'from-2254206691424219256' });
        expect(converted('without')).toBeNull();
      } finally {
        await runner.close();
      }
    },
  );
});

describe('sessions across generations', () => {
  it('resets a session lost with its previous generation before the source runs again', async () => {
    const first = await fixtureRunner(server);

    await first.load();
    await first.runner.submit(search('warm', 'x'));
    await expect.poll(() => first.operation('warm')?.operation.state).toBe('SUCCEEDED');
    await first.runner.close();
    // The previous generation was killed while a person was solving an intervention.
    const sessions = join(first.runtime, 'sources', (await readdir(join(first.runtime, 'sources')))[0]!, 'sessions');

    for (const name of (await readdir(sessions)).filter((file) => file.endsWith('.json'))) {
      const stored = JSON.parse(await readFile(join(sessions, name), 'utf8')) as { status: string };

      await writeFile(join(sessions, name), JSON.stringify({ ...stored, status: 'WAITING_FOR_HUMAN' }));
    }

    const second = await fixtureRunner(server, { runtimeDirectory: first.runtime, packagesRoot: first.root });

    try {
      await second.load();
      const lost = second.messages.find((message) => message.t === 'session');

      expect(lost).toBeUndefined();
      const reset = (await second.runner.request({
        t: 'request',
        rid: 9,
        of: 'retry-source',
        sourceId: manifest.id,
        revision: 'rev-1',
      })) as {
        status: string;
      };

      expect(reset.status).toBe('UNVALIDATED');
      expect(second.messages.some((message) => message.t === 'session' && message.session.status === 'BROWSER_LOST')).toBe(true);
    } finally {
      await second.runner.close();
    }
  });
});

describe('revisions read from the package store', () => {
  it('refuses hashes outside the root, missing content and divergent exports', async () => {
    const { runner, root } = await fixtureRunner(server);
    const loadHash = (hash: string, revision = 'rev-x') =>
      runner.request({
        t: 'request',
        rid: 3,
        of: 'load-revision',
        operationId: 'l',
        sourceId: manifest.id,
        revision,
        hash,
        packageVersion: 1,
        manifest,
      });

    try {
      await expect(loadHash('../../outside')).rejects.toMatchObject({ code: 'INVALID_SOURCE_PACKAGE' });
      await expect(loadHash('f'.repeat(64))).rejects.toMatchObject({ code: 'PACKAGE_CONTENT_MISSING' });
      const divergent = await storePackage(root, controlledModule(server.base, { ...manifest, version: '9.9.9' }));

      await expect(loadHash(divergent)).rejects.toMatchObject({ code: 'INVALID_SOURCE_PACKAGE' });
      await expect(runner.submit(search('unloaded', 'x'))).rejects.toMatchObject({ code: 'SOURCE_NOT_LOADED' });
    } finally {
      await runner.close();
    }
  });
  it('revokes a loaded revision and refuses new work for it', async () => {
    const { runner, load } = await fixtureRunner(server);

    try {
      await load();
      await runner.request({
        t: 'request',
        rid: 4,
        of: 'revoke-revision',
        operationId: 'r',
        sourceId: manifest.id,
        revision: 'rev-1',
        uninstall: true,
      });
      await expect(runner.submit(search('gone', 'x'))).rejects.toMatchObject({ code: 'SOURCE_NOT_LOADED' });
    } finally {
      await runner.close();
    }
  });
  it('loads a revision whose declaration file differs from the requested manifest only after refusing it', async () => {
    const { runner, root } = await fixtureRunner(server);
    const hash = await storePackage(root, controlledModule(server.base));
    const other = await mkdtemp(join(tmpdir(), 'unused-'));

    await writeFile(join(other, 'x'), 'x');

    try {
      await expect(
        runner.request({
          t: 'request',
          rid: 5,
          of: 'load-revision',
          operationId: 'l',
          sourceId: manifest.id,
          revision: 'rev-2',
          hash,
          packageVersion: 1,
          manifest: { ...manifest, name: 'Another name' },
        }),
      ).rejects.toMatchObject({ code: 'INVALID_SOURCE_PACKAGE' });
    } finally {
      await runner.close();
    }
  });
});
