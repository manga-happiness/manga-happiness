import { mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { tmpdir } from 'node:os';
import { join, resolve, sep } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { DefaultHttpTransport } from '@manga-happiness/extractor-sdk';
import { AtomicFileSessionStore, InMemorySessionStore, SessionManager } from '../../index.js';

const scope = { sourceId: 'test.source', accountId: 'default', networkKey: 'direct' };

describe('single TypeScript session authority', () => {
  let directory: string;

  beforeEach(async () => {
    directory = await mkdtemp(join(tmpdir(), 'manga-happiness-sessions-'));
  });
  afterEach(async () => {
    if (!directory.startsWith(`${resolve(tmpdir())}${sep}manga-happiness-sessions-`)) {
      throw new Error('Unexpected temporary path');
    }

    await rm(directory, { recursive: true });
  });

  it('reapplies managed credentials only in memory and drops cookies when the route changes', async () => {
    const store = new AtomicFileSessionStore(directory);
    const firstScope = { ...scope, networkKey: 'route-first' };
    const managedNetwork = { proxy: 'http://private-user:private-password@localhost:3128/' };
    const first = await new SessionManager(store).open(firstScope, { managedNetwork });

    await first.mergeCookies('https://example.test/', ['session=one; Path=/'], first.generation);
    const firstFile = join(directory, first.id + '.json');

    expect(await readFile(firstFile, 'utf8')).not.toMatch(/private-user|private-password|localhost/);
    const restarted = await new SessionManager(store).open(firstScope, { managedNetwork });

    expect(restarted.cookieHeader('https://example.test/')).toBe('session=one');
    expect(restarted.identity.proxy).toBe(managedNetwork.proxy);
    const changed = await new SessionManager(store).open({ ...firstScope, networkKey: 'route-second' }, { managedNetwork: {} });

    expect(changed.id).toBe(first.id);
    expect(changed.generation).toBeGreaterThan(first.generation);
    expect(changed.cookieHeader('https://example.test/')).toBe('');
    expect(changed.identity.proxy).toBeUndefined();
    expect(JSON.parse(await readFile(firstFile, 'utf8')).scope.networkKey).toBe('route-second');
  });

  it('merges concurrent Set-Cookie responses and persists each update before returning it', async () => {
    const store = new AtomicFileSessionStore(directory);
    const session = await new SessionManager(store).open(scope);
    const server = createServer((request, response) => {
      const cookie = request.url === '/a' ? 'a=one; Path=/; HttpOnly' : 'b=two; Path=/';

      setTimeout(
        () => {
          response.writeHead(200, { 'set-cookie': cookie });
          response.end('ok');
        },
        request.url === '/a' ? 20 : 0,
      );
    });

    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;

    try {
      const http = new DefaultHttpTransport({ session, requestsPerSecond: 10000 });

      await Promise.all(
        ['/a', '/b'].map(async (path) => {
          const response = await http.request({ url: `${base}${path}` });

          expect((await store.read(session.id))!.state.revision).toBeGreaterThan(0);
          await response.text();
        }),
      );
      expect(session.cookieHeader(base)).toContain('a=one');
      expect(session.cookieHeader(base)).toContain('b=two');
      expect(session.revision).toBe(2);
      const saved = JSON.parse(await readFile(join(directory, `${session.id}.json`), 'utf8'));

      expect(saved.state.revision).toBe(2);
      expect(saved.state.cookies.cookies).toHaveLength(2);
      expect((await readdir(directory)).filter((name) => name.endsWith('.tmp'))).toEqual([]);
    } finally {
      server.closeAllConnections();
      await new Promise<void>((resolve) => server.close(() => resolve()));
    }
  });

  it('rejects cookies arriving from an older identity generation', async () => {
    const store = new AtomicFileSessionStore(directory);
    const session = await new SessionManager(store).open(scope, {
      identity: { userAgent: 'Old/1', policy: 'fixed' },
    });
    let complete!: (response: Response) => void;
    let started!: () => void;
    const inFlight = new Promise<void>((resolve) => {
      started = resolve;
    });
    const http = new DefaultHttpTransport({
      session,
      fetch: async () => {
        started();

        return new Promise<Response>((resolve) => {
          complete = resolve;
        });
      },
    });
    const request = http.request({ url: 'https://source.test/late' });

    await inFlight;
    await session.updateIdentity({ userAgent: 'New/2', policy: 'fixed' });
    complete(new Response('ok', { headers: { 'set-cookie': 'old=must-not-survive; Path=/' } }));
    await (await request).text();
    expect(session.generation).toBe(2);
    expect(session.revision).toBe(0);
    expect(session.cookieHeader('https://source.test/')).toBe('');
    expect((await store.read(session.id))!.state.identity.userAgent).toBe('New/2');
  });

  it('restores private cookies with scope and marks restored access unvalidated', async () => {
    const store = new AtomicFileSessionStore(directory);
    const manager = new SessionManager(store);
    const session = await manager.open(scope, {
      identity: { userAgent: 'Configured/1', policy: 'fixed' },
    });

    await session.mergeCookies(
      'https://source.test/area',
      ['token=private; Path=/area; Secure; HttpOnly', 'old=expired; Path=/; Max-Age=0'],
      session.generation,
    );
    await session.setStatus('ACTIVE');
    await writeFile(join(directory, 'interrupted-write.tmp'), '{partial');
    const restored = await new SessionManager(new AtomicFileSessionStore(directory)).open(scope, {
      id: session.id,
    });

    expect(restored.identity.userAgent).toBe('Configured/1');
    expect(restored.cookieHeader('https://source.test/area')).toBe('token=private');
    expect(restored.cookieHeader('https://source.test/other')).toBe('');
    expect(restored.cookieHeader('https://unrelated.test/area')).toBe('');
    expect(restored.status).toBe('UNVALIDATED');
    expect(JSON.stringify(restored.publicSnapshot())).not.toMatch(/private|token|userAgent|cookies/i);
  });

  it('deduplicates opens, isolates scopes and prevents implicit identity replacement', async () => {
    const manager = new SessionManager(new InMemorySessionStore());
    const [first, second] = await Promise.all([manager.open(scope), manager.open(scope)]);

    expect(first).toBe(second);
    expect((await manager.open({ ...scope, accountId: 'other' })).id).not.toBe(first.id);
    await expect(manager.open(scope, { identity: { userAgent: 'Changed/1', policy: 'fixed' } })).rejects.toMatchObject({
      code: 'IDENTITY_CONFLICT',
    });
    await expect(manager.open(scope, { id: '../escape' })).rejects.toMatchObject({
      code: 'INVALID_RESPONSE',
    });
  });
});
