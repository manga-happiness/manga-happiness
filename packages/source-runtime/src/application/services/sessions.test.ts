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
      wire: {
        send: async () => {
          started();

          return new Promise<Response>((resolve) => {
            complete = resolve;
          });
        },
        close: async () => {},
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
    // Only whether the User-Agent is the session's own goes public, never the User-Agent itself.
    const { ownUserAgent, ...visible } = restored.publicSnapshot();

    expect(ownUserAgent).toBe(true);
    expect(JSON.stringify(visible)).not.toMatch(/private|token|userAgent|cookies/i);
  });

  it('follows the shared User-Agent unless the session has one of its own', async () => {
    const store = new AtomicFileSessionStore(directory);
    const shared = 'Mozilla/5.0 (X11; Linux x86_64) Chrome/150.0.0.0';
    const fresh = await new SessionManager(store).open(scope, { managedUserAgent: shared });

    expect(fresh.identity).toMatchObject({ userAgent: shared, policy: 'allow-joint-update' });
    expect(fresh.ownUserAgent).toBe(false);
    await fresh.mergeCookies('https://source.test/', ['cf_clearance=one; Path=/'], fresh.generation);

    // The same User-Agent keeps the cookies across a restart; another one starts a new generation without them.
    const kept = await new SessionManager(store).open(scope, { managedUserAgent: shared });

    expect(kept.cookieHeader('https://source.test/')).toBe('cf_clearance=one');
    const updated = await new SessionManager(store).open(scope, { managedUserAgent: 'Mozilla/5.0 Chrome/151.0.0.0' });

    expect(updated.identity.userAgent).toBe('Mozilla/5.0 Chrome/151.0.0.0');
    expect(updated.generation).toBe(kept.generation + 1);
    expect(updated.cookieHeader('https://source.test/')).toBe('');
  });

  it('keeps the IP family its challenge cookies need across a restart, until the network route changes', async () => {
    const store = new AtomicFileSessionStore(directory);
    const open = (networkKey: string, managedUserAgent = 'Shared/1', proxy?: string) =>
      new SessionManager(store).open({ ...scope, networkKey }, { managedUserAgent, managedNetwork: proxy ? { proxy } : {} });
    const session = await open('direct');

    expect(session.addressFamily).toBeUndefined();
    session.addressFamily = 4;
    await session.setStatus('ACTIVE');
    expect((await open('direct')).addressFamily).toBe(4);
    expect((await open('direct', 'Shared/2')).addressFamily).toBe(4);
    expect((await open('route-2', 'Shared/2', 'http://proxy.test:8080')).addressFamily).toBeUndefined();
    expect((await open('direct', 'Shared/2')).addressFamily).toBeUndefined();
  });

  it('moves sessions of the retired MangaHappiness User-Agent to the shared one and keeps an own User-Agent', async () => {
    const store = new AtomicFileSessionStore(directory);
    const shared = 'Mozilla/5.0 (X11; Linux x86_64) Chrome/150.0.0.0';
    const retired = await new SessionManager(store).open(scope, { identity: { userAgent: 'MangaHappiness/0.1', policy: 'fixed' } });
    const ownScope = { ...scope, sourceId: 'test.own' };
    const own = await new SessionManager(store).open(ownScope, { identity: { userAgent: 'Configured/1', policy: 'fixed' } });

    await retired.mergeCookies('https://source.test/', ['cf_clearance=old; Path=/'], retired.generation);
    await own.mergeCookies('https://source.test/', ['cf_clearance=own; Path=/'], own.generation);
    const migrated = await new SessionManager(store).open(scope, { managedUserAgent: shared });
    const kept = await new SessionManager(store).open(ownScope, { managedUserAgent: shared });

    expect(migrated.identity).toMatchObject({ userAgent: shared, policy: 'allow-joint-update' });
    expect(migrated.generation).toBe(retired.generation + 1);
    expect(migrated.cookieHeader('https://source.test/')).toBe('');
    expect(kept.identity).toMatchObject({ userAgent: 'Configured/1', policy: 'fixed' });
    expect(kept.ownUserAgent).toBe(true);
    expect(kept.cookieHeader('https://source.test/')).toBe('cf_clearance=own');
    expect(await readFile(join(directory, `${migrated.id}.json`), 'utf8')).not.toMatch(/MangaHappiness/);
    expect((await store.read(migrated.id))!.state.identity.userAgent).toBe(shared);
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
