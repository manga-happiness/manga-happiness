import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { DistributionClient } from './distribution-client.js';
import { FileDistributionCredentialStore } from './file-distribution-credential-store.js';
import { validateDistributionHeaders } from '../../domain/services/distribution-headers.js';
import { mkdir, mkdtemp, rm, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { packageManifest } from '../../../test/package-fixtures.js';

describe('managed private repository credentials', () => {
  let directory: string;
  let store: FileDistributionCredentialStore;
  const endpoint = 'https://api.github.com/repos/manga-happiness/source-repository/contents/repository/';
  const index = endpoint + 'index.json?ref=main';
  const token = 'github_pat_controlled_distribution_secret';

  beforeEach(async () => {
    directory = await mkdtemp(join(tmpdir(), 'managed-distribution-auth-'));
    store = await FileDistributionCredentialStore.open(directory);
  });
  afterEach(async () => {
    await rm(directory, { recursive: true, force: true });
  });

  it('persists, replaces and removes credentials without returning tokens in status', async () => {
    const client = new DistributionClient({ credentialStore: store });

    expect(client.credentialStatus(index)).toBe(false);
    await client.setCredential(index, [{ name: 'Authorization', value: 'Bearer ' + token }]);
    expect(client.credentialStatus(index)).toBe(true);
    const reopened = new DistributionClient({
      credentialStore: await FileDistributionCredentialStore.open(directory),
    });

    expect(reopened.credentialStatus(index)).toBe(true);
    await reopened.setCredential(index, [{ name: 'X-Api-Key', value: 'replacement' }]);
    expect((await FileDistributionCredentialStore.open(directory)).get(index)).toEqual([{ name: 'X-Api-Key', value: 'replacement' }]);
    await reopened.setCredential(index, null);
    expect((await FileDistributionCredentialStore.open(directory)).get(index)).toBeUndefined();
  });

  it('tests draft headers without reading or overwriting saved credentials', async () => {
    const seen: Array<string | null> = [];

    await store.set(index, [{ name: 'X-Api-Key', value: 'saved-secret' }]);
    const client = new DistributionClient({
      credentialStore: store,
      transport: async (_input, init) => {
        const key = new Headers(init?.headers).get('X-Api-Key');

        seen.push(key);

        return key === 'draft-secret'
          ? new Response(
              JSON.stringify({
                indexVersion: 1,
                name: 'Controlled source repository',
                sources: [],
              }),
            )
          : new Response('not authorized', { status: 401 });
      },
    });

    await expect(client.testIndex(index, [{ name: 'X-Api-Key', value: 'draft-secret' }])).resolves.toEqual({
      indexVersion: 1,
      name: 'Controlled source repository',
      sources: [],
    });
    await expect(client.testIndex(index)).rejects.toMatchObject({ code: 'HTTP_ERROR' });
    expect(seen).toEqual(['draft-secret', null]);
    expect(store.get(index)).toEqual([{ name: 'X-Api-Key', value: 'saved-secret' }]);
    expect((await FileDistributionCredentialStore.open(directory)).get(index)).toEqual(store.get(index));
  });

  it('refuses a credential file of another format version', async () => {
    await writeFile(join(directory, 'credentials.json'), JSON.stringify({ version: 2, entries: [] }));

    await expect(FileDistributionCredentialStore.open(directory)).rejects.toMatchObject({ code: 'INVALID_RESPONSE' });
  });

  it('supports arbitrary authentication values and rejects invalid headers before changing saved configuration', async () => {
    const valid = [
      { name: 'Authorization', value: 'Basic dXNlcjpwYXNz' },
      { name: 'X-Api-Key', value: 'private-key' },
      { name: 'Cookie', value: 'access=private' },
    ];

    expect(validateDistributionHeaders(valid)).toEqual(valid);
    await store.set(index, valid);

    for (const invalid of [
      [{ name: 'Bad Name', value: 'x' }],
      [
        { name: 'X-Key', value: 'a' },
        { name: 'x-key', value: 'b' },
      ],
      [{ name: 'Host', value: 'other.test' }],
      [{ name: 'Authorization', value: 'x\r\nInjected: secret' }],
      [{ name: 'X-Key', value: 'x'.repeat(8193) }],
      Array.from({ length: 33 }, (_, i) => ({ name: 'X-' + i, value: 'x' })),
    ]) {
      await expect(async () => store.set(index, invalid)).rejects.toMatchObject({
        code: 'INVALID_ARGUMENT',
      });
      expect(store.get(index)).toEqual(valid);
    }

    const seen: Headers[] = [];
    const client = new DistributionClient({
      credentialStore: store,
      transport: async (_input, init) => {
        seen.push(new Headers(init?.headers));

        return new Response(JSON.stringify({ indexVersion: 1, name: 'Controlled source repository', sources: [] }));
      },
    });

    await client.index(index);
    expect(seen[0]!.get('Authorization')).toBe(valid[0]!.value);
    expect(seen[0]!.get('X-Api-Key')).toBe('private-key');
    expect(seen[0]!.get('Cookie')).toBe('access=private');
  });

  it('authenticates private index and binary packages only using their exact selected origin', async () => {
    const seen: Headers[] = [];
    const client = new DistributionClient({
      credentialStore: store,
      transport: async (input, init) => {
        seen.push(new Headers(init?.headers));

        return new Response(
          String(input).endsWith('.gz')
            ? Uint8Array.of(1, 2)
            : JSON.stringify({
                indexVersion: 1,
                name: 'Controlled source repository',
                sources: [],
              }),
        );
      },
    });

    await client.setCredential(index, [{ name: 'Authorization', value: 'Bearer ' + token }]);
    await client.index(index);
    await expect(client.package(endpoint + 'releases/source.gz', 2, undefined, index)).resolves.toEqual(Uint8Array.of(1, 2));
    await client.package(endpoint + 'releases/source.gz', 2);
    expect(seen[0]!.get('Authorization')).toBe('Bearer ' + token);
    expect(seen[1]!.get('Authorization')).toBe('Bearer ' + token);
    expect(seen[2]!.has('Authorization')).toBe(false);
    expect(seen.every((headers) => headers.get('Accept') === 'application/vnd.github.raw+json')).toBe(true);
  });

  it('does not send tokens to other repositories, hosts or ports after redirects', async () => {
    for (const target of [
      'https://other.test/index.json',
      'https://raw.githubusercontent.com/manga-happiness/source-repository/main/index.json',
      'https://api.github.com/repos/other/repository/contents/index.json',
      'https://api.github.com:444/repos/manga-happiness/source-repository/contents/index.json',
    ]) {
      const seen: Headers[] = [];
      const client = new DistributionClient({
        credentialStore: store,
        transport: async (_input, init) => {
          seen.push(new Headers(init?.headers));

          return seen.length === 1
            ? new Response(null, { status: 302, headers: { Location: target } })
            : new Response(
                JSON.stringify({
                  indexVersion: 1,
                  name: 'Controlled source repository',
                  sources: [],
                }),
              );
        },
      });

      await client.setCredential(index, [{ name: 'Authorization', value: 'Bearer ' + token }]);
      await client.index(index);
      expect(seen[0]!.has('Authorization')).toBe(true);
      expect(seen[1]!.has('Authorization')).toBe(false);
    }
  });

  it('uses a UI token for local index packages only in its single validated GitHub repository', async () => {
    const path = join(directory, 'index.json');
    const local = pathToFileURL(path).href;

    await writeFile(
      path,
      JSON.stringify({
        indexVersion: 1,
        name: 'Controlled source repository',
        sources: [
          {
            manifest: packageManifest,
            package: {
              packageVersion: 1,
              url: endpoint + 'source.gz',
              bytes: 1,
              sha256: 'a'.repeat(64),
            },
          },
        ],
      }),
    );
    const seen: Headers[] = [];
    const client = new DistributionClient({
      credentialStore: store,
      localIndexRoot: directory,
      transport: async (_input, init) => {
        seen.push(new Headers(init?.headers));

        return new Response(Uint8Array.of(1));
      },
    });

    await client.setCredential(local, [{ name: 'Authorization', value: 'Bearer ' + token }]);
    await client.index(local);
    await client.package(endpoint + 'source.gz', 1, undefined, local);
    await client.package('https://api.github.com/repos/other/repository/contents/source.gz', 1, undefined, local);
    expect(seen[0]!.get('Authorization')).toBe('Bearer ' + token);
    expect(seen[1]!.has('Authorization')).toBe(false);
  });

  it('scopes generic bearer tokens to the index origin and directory and sanitizes failures', async () => {
    const root = 'https://repository.test/sources/index.json';
    const seen: Headers[] = [];
    const client = new DistributionClient({
      credentialStore: store,
      transport: async (_input, init) => {
        seen.push(new Headers(init?.headers));

        return new Response(Uint8Array.of(1));
      },
    });

    await client.setCredential(root, [{ name: 'Authorization', value: 'Bearer ' + token }]);
    await client.package('https://repository.test/sources/package.gz', 1, undefined, root);
    await client.package('https://repository.test/other/package.gz', 1, undefined, root);
    expect(seen[0]!.get('Authorization')).toBe('Bearer ' + token);
    expect(seen[1]!.has('Authorization')).toBe(false);
    const failing = new DistributionClient({
      credentialStore: store,
      transport: async () => {
        throw new Error(token);
      },
    });

    await expect(failing.index(root)).rejects.toMatchObject({
      code: 'HTTP_ERROR',
      message: 'Distribution endpoint is unavailable',
    });
    await expect(client.setCredential(root, [{ name: 'X-Api-Key', value: 'invalid\ntoken' }])).rejects.toMatchObject({
      code: 'INVALID_ARGUMENT',
    });
  });
});

describe('explicit local repository indexes', () => {
  let directory: string;

  beforeEach(async () => {
    directory = await mkdtemp(join(tmpdir(), 'local-index-'));
  });
  afterEach(async () => {
    await rm(directory, { recursive: true, force: true });
  });

  it('reads a local JSON file only with an explicit root and never sends it through HTTP', async () => {
    const path = join(directory, 'index.json');

    await writeFile(path, JSON.stringify({ indexVersion: 1, name: 'Controlled source repository', sources: [] }));
    const url = pathToFileURL(path).href;
    const client = new DistributionClient({
      localIndexRoot: directory,
      transport: async () => {
        throw new Error('Unexpected HTTP');
      },
    });

    await expect(client.index(url)).resolves.toEqual({
      indexVersion: 1,
      name: 'Controlled source repository',
      sources: [],
    });
    await expect(new DistributionClient().index(url)).rejects.toMatchObject({
      code: 'INVALID_ARGUMENT',
    });
    await expect(client.package(url, 1)).rejects.toMatchObject({ code: 'INVALID_ARGUMENT' });
    await expect(client.index(url + '?secret=1')).rejects.toMatchObject({
      code: 'INVALID_ARGUMENT',
    });
    await expect(client.index('file://server/share/index.json')).rejects.toMatchObject({
      code: 'INVALID_ARGUMENT',
    });
  });

  it('bounds local reads, preserves parsing errors and respects cancellation', async () => {
    const path = join(directory, 'index.json');
    const url = pathToFileURL(path).href;
    const client = new DistributionClient({ localIndexRoot: directory });

    await expect(client.index(url)).rejects.toMatchObject({ code: 'HTTP_ERROR' });
    await writeFile(path, '<html>invalid</html>');
    await expect(client.index(url)).rejects.toMatchObject({ code: 'INVALID_SOURCE_INDEX' });
    await expect(new DistributionClient({ localIndexRoot: directory, maxIndexBytes: 2 }).index(url)).rejects.toMatchObject({
      code: 'INVALID_RESPONSE',
    });
    await expect(client.index(url, AbortSignal.abort())).rejects.toMatchObject({
      code: 'CANCELLED',
    });
  });

  it('rejects paths and directory junctions escaping the configured root', async () => {
    const root = join(directory, 'allowed');
    const outside = join(directory, 'outside');

    await mkdir(root);
    await mkdir(outside);
    const path = join(outside, 'index.json');

    await writeFile(path, JSON.stringify({ indexVersion: 1, name: 'Controlled source repository', sources: [] }));
    const client = new DistributionClient({ localIndexRoot: root });

    await expect(client.index(pathToFileURL(path).href)).rejects.toMatchObject({
      code: 'INVALID_ARGUMENT',
    });
    await symlink(outside, join(root, 'escape'), process.platform === 'win32' ? 'junction' : 'dir');
    await expect(client.index(pathToFileURL(join(root, 'escape/index.json')).href)).rejects.toMatchObject({ code: 'INVALID_ARGUMENT' });
  });
});

describe('distribution HTTP separate from manga sessions', () => {
  let server: ReturnType<typeof createServer>;
  let base: string;
  let seen: Array<{ cookie?: string; authorization?: string; agent?: string }>;

  beforeEach(async () => {
    seen = [];
    server = createServer((request, response) => {
      seen.push({
        ...(request.headers.cookie ? { cookie: request.headers.cookie } : {}),
        ...(request.headers.authorization ? { authorization: request.headers.authorization } : {}),
        ...(request.headers['user-agent'] ? { agent: request.headers['user-agent'] } : {}),
      });

      if (request.url === '/slow') {
        return;
      }

      if (request.url === '/redirect') {
        response.writeHead(302, { location: '/valid', 'set-cookie': 'source-identity=must-not-follow' }).end();

        return;
      }

      if (request.url === '/loop') {
        response.writeHead(302, { location: '/loop' }).end();

        return;
      }

      if (request.url === '/credentials') {
        response
          .writeHead(302, {
            location: `http://user:private@127.0.0.1:${(server.address() as AddressInfo).port}/valid`,
          })
          .end();

        return;
      }

      if (request.url === '/unavailable') {
        response.writeHead(503).end('private upstream content');

        return;
      }

      response.setHeader('content-type', 'application/json');
      response.end(
        request.url === '/bad'
          ? '<html>verification</html>'
          : JSON.stringify({
              indexVersion: request.url === '/incompatible' ? 2 : 1,
              name: 'Controlled source repository',
              sources: [],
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

  it('isolates repository failures and redirects without sending source cookies or identity', async () => {
    const client = new DistributionClient({ allowLocalHttp: true });
    const results = await Promise.allSettled([client.index(base + '/redirect'), client.index(base + '/unavailable')]);

    expect(results[0]).toEqual({
      status: 'fulfilled',
      value: { indexVersion: 1, name: 'Controlled source repository', sources: [] },
    });
    expect(results[1]).toMatchObject({
      status: 'rejected',
      reason: { code: 'HTTP_ERROR', details: { status: 503 } },
    });
    expect(seen).toHaveLength(3);
    expect(seen.every((request) => !request.cookie && !request.authorization && request.agent === 'MangaHappiness-Distribution/1')).toBe(
      true,
    );
  });

  it('distinguishes incompatible/invalid indexes and bounded redirects from empty catalogs', async () => {
    const client = new DistributionClient({
      allowLocalHttp: true,
      maxRedirects: 1,
    });

    await expect(client.index(base + '/bad')).rejects.toMatchObject({
      code: 'INVALID_SOURCE_INDEX',
    });
    await expect(client.index(base + '/incompatible')).rejects.toMatchObject({
      code: 'INCOMPATIBLE_SOURCE_CONTRACT',
    });
    await expect(client.index(base + '/loop')).rejects.toMatchObject({ code: 'HTTP_ERROR' });
    await expect(client.index(base + '/credentials')).rejects.toMatchObject({
      code: 'INVALID_ARGUMENT',
    });
    await expect(new DistributionClient({ allowLocalHttp: true, maxIndexBytes: 2 }).index(base + '/valid')).rejects.toMatchObject({
      code: 'INVALID_RESPONSE',
    });
  });

  it('times out when the repository never responds', async () => {
    const client = new DistributionClient({ allowLocalHttp: true, timeoutMs: 100 });

    await expect(client.index(base + '/slow')).rejects.toMatchObject({ code: 'CANCELLED' });
  });

  it('requires production HTTPS and rejects credentials before any request', async () => {
    const client = new DistributionClient();

    await expect(client.index(base + '/valid')).rejects.toMatchObject({ code: 'INVALID_ARGUMENT' });
    expect(() => client.validateUrl('https://user:secret@example.test/index.json')).toThrow();
    expect(() => new DistributionClient({ allowLocalHttp: true }).validateUrl('http://example.test/index.json')).toThrow();
    expect(seen).toEqual([]);
  });
});
