import { createHash } from 'node:crypto';
import { access, mkdtemp, readFile, readdir, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import { tmpdir } from 'node:os';
import { resolve } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { SourceOffer } from '@manga-happiness/extractor-sdk';
import { DistributionClient } from '../distribution/distribution-client.js';
import { SourcePackageStore } from './source-package-store.js';
import { packageEntries, packageManifest, staticPackageCases, tarFixture } from '../../../test/package-fixtures.js';

describe('static source package validation and immutable preparation', () => {
  let directory: string;
  let server: ReturnType<typeof createServer>;
  let compressed: Buffer;
  let offer: SourceOffer;
  const setArchive = (bytes: Buffer) => {
    compressed = bytes;
    offer.package.bytes = bytes.length;
    offer.package.sha256 = createHash('sha256').update(bytes).digest('hex');
  };
  const store = (limits = {}) => new SourcePackageStore(directory, new DistributionClient({ allowLocalHttp: true }), limits);

  beforeEach(async () => {
    Reflect.set(globalThis, 'mangaPackageExecutions', 0);
    directory = await mkdtemp(resolve(tmpdir(), 'manga-package-store-'));
    server = createServer((_request, response) => response.end(compressed));
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    offer = {
      manifest: structuredClone(packageManifest),
      package: {
        packageVersion: 1,
        url: `http://127.0.0.1:${(server.address() as AddressInfo).port}/package`,
        bytes: 1,
        sha256: '',
      },
    };
    setArchive(tarFixture(packageEntries()));
  });
  afterEach(async () => {
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
    expect(directory.startsWith(resolve(tmpdir(), 'manga-package-store-'))).toBe(true);
    await rm(directory, { recursive: true, force: true });
  });

  it.each(staticPackageCases())('checks the shared static package case $name', async ({ manifest, entries, accepted }) => {
    offer.manifest = manifest;
    setArchive(tarFixture(entries));
    const result = store().prepareBytes(offer, compressed);

    if (accepted) {
      await expect(result).resolves.toMatchObject({ hash: offer.package.sha256 });
    } else {
      await expect(result).rejects.toMatchObject({ code: 'INVALID_SOURCE_PACKAGE' });
    }
  });

  it('prepares without executing, reuses immutable bytes and then runs the public factory from an external runtime directory', async () => {
    const packages = store();
    const prepared = await packages.prepare(offer);

    await expect(access(resolve(prepared.directory, 'node_modules'))).rejects.toMatchObject({
      code: 'ENOENT',
    });
    expect(Reflect.get(globalThis, 'mangaPackageExecutions')).toBe(0);
    expect(await packages.prepare(offer)).toEqual(prepared);
    expect(await readFile(resolve(prepared.directory, '.archive.tar.gz'))).toEqual(compressed);
    const factory = await packages.import(prepared, 'revision-1');
    const result = await factory().getSearchManga({ page: 1 });

    expect(result.items[0]).toMatchObject({ id: '18446744073709551615', title: 'Version A' });
    expect(Reflect.get(globalThis, 'mangaPackageExecutions')).toBe(1);
    expect((await readdir(directory)).filter((name) => name.startsWith('.prepare-'))).toEqual([]);
  });

  it('prepares two sources of one shared package and runs each from the same stored bytes', async () => {
    const manifests = ['en', 'pt'].map((language) => ({ ...packageManifest, id: `${language}.shared`, language }));
    const module = `import { defineSource } from '@manga-happiness/extractor-sdk';
const manifests = ${JSON.stringify(manifests)};
export const sources = Object.fromEntries(manifests.map((manifest) => [manifest.id, { manifest, createSource: defineSource(manifest, () => ({
  async getSearchManga() { return { page: 1, hasNextPage: false, items: [{ sourceId: manifest.id, id: '1', title: manifest.language, url: 'https://example.test/m', metadata: {} }] }; },
})) }]));`;

    setArchive(
      tarFixture([
        { name: 'sources.json', data: JSON.stringify({ sources: manifests }) },
        { name: 'index.mjs', data: module },
      ]),
    );
    const packages = store();
    const prepared = await Promise.all(
      manifests.map((manifest) => packages.prepareBytes({ manifest, package: offer.package }, compressed)),
    );

    expect(new Set(prepared.map((entry) => entry.directory)).size).toBe(1);

    for (const [index, entry] of prepared.entries()) {
      const source = (await packages.import(entry, `shared-${index}`))();
      const page = await source.getSearchManga({ page: 1 });

      expect(page.items[0]).toMatchObject({ sourceId: manifests[index]!.id, title: manifests[index]!.language });
    }

    await expect(
      packages.prepareBytes({ manifest: { ...packageManifest, id: 'fr.shared', language: 'fr' }, package: offer.package }, compressed),
    ).rejects.toMatchObject({ code: 'INVALID_SOURCE_PACKAGE' });
  });

  it('rejects corrupt, oversized and mismatched artifacts before import', async () => {
    offer.package.sha256 = '0'.repeat(64);
    await expect(store().prepare(offer)).rejects.toMatchObject({ code: 'INVALID_SOURCE_PACKAGE' });
    setArchive(tarFixture(packageEntries()));
    offer.manifest.version = '2.0.0';
    await expect(store().prepare(offer)).rejects.toMatchObject({ code: 'INVALID_SOURCE_PACKAGE' });
    offer.manifest = structuredClone(packageManifest);
    await expect(store({ maxExpandedBytes: 512 }).prepare(offer)).rejects.toMatchObject({
      code: 'INVALID_SOURCE_PACKAGE',
    });
    await expect(store({ maxEntries: 1 }).prepare(offer)).rejects.toMatchObject({
      code: 'INVALID_SOURCE_PACKAGE',
    });
    await expect(store({ maxFileBytes: 10 }).prepare(offer)).rejects.toMatchObject({
      code: 'INVALID_SOURCE_PACKAGE',
    });
    expect(Reflect.get(globalThis, 'mangaPackageExecutions')).toBe(0);
  });

  it.each(['../outside.mjs', '/absolute.mjs', 'C:/absolute.mjs', 'dir\\entry.mjs', 'node_modules/injected.js', 'CON.txt', 'trailing.'])(
    'rejects archive path %s before import',
    async (name) => {
      setArchive(tarFixture([...packageEntries(), { name, data: 'must not execute' }]));
      await expect(store().prepare(offer)).rejects.toMatchObject({ code: 'INVALID_SOURCE_PACKAGE' });
      expect(Reflect.get(globalThis, 'mangaPackageExecutions')).toBe(0);
    },
  );

  it.each(['1', '2', '3', '4', '6', 'x', 'g', 'L'])('rejects archive link or special type %s', async (type) => {
    setArchive(tarFixture([...packageEntries(), { name: 'link', data: '', type }]));
    await expect(store().prepare(offer)).rejects.toMatchObject({
      code: 'INVALID_SOURCE_PACKAGE',
    });
  });

  it('rejects duplicate/case-colliding entries, missing entrypoints, invalid gzip and unknown inner contracts', async () => {
    for (const entries of [
      [...packageEntries(), { name: 'INDEX.MJS', data: 'collision' }],
      [packageEntries()[0]!],
      packageEntries({ ...packageManifest, manifestVersion: 2 }),
      packageEntries({ ...packageManifest, entrypoint: '/absolute.mjs' }),
    ]) {
      setArchive(tarFixture(entries));
      await expect(store().prepare(offer)).rejects.toBeInstanceOf(Error);
    }

    setArchive(Buffer.from('not a gzip archive'));
    await expect(store().prepare(offer)).rejects.toMatchObject({ code: 'INVALID_SOURCE_PACKAGE' });
    expect(Reflect.get(globalThis, 'mangaPackageExecutions')).toBe(0);
  });
});
