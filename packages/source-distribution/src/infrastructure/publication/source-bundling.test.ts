import { createHash } from 'node:crypto';
import { mkdir, mkdtemp, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, resolve } from 'node:path';
import { gunzipSync } from 'node:zlib';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type { SourceOffer } from '@manga-happiness/extractor-sdk';
import { LocalSourcePackageStore } from '../packages/local-source-package-store.js';
import { packageManifest } from '../../../test/package-fixtures.js';
import { bundleSource, sourcePackageArchive } from './source-bundling.js';

const manifest = { ...packageManifest, id: 'test.npm-dependency', name: 'Source with an npm dependency' };
const source = `import { defineSource, SourceError } from '@manga-happiness/extractor-sdk';
import slugify from 'fixture-slugify';

export const manifest = ${JSON.stringify(manifest)};
export const createSource = defineSource(manifest, () => ({
  async getSearchManga(input) {
    if (!input.query) throw new SourceError('INVALID_ARGUMENT', 'A query is required');
    return { page: 1, hasNextPage: false, items: [{ sourceId: manifest.id, id: slugify(input.query), title: input.query, url: 'https://example.test/m', metadata: {} }] };
  },
}));
export const sources = { [manifest.id]: { manifest, createSource } };
`;

describe('source publication with bundled npm dependencies', () => {
  let directory: string;
  const write = async (path: string, content: string) => {
    await mkdir(dirname(resolve(directory, path)), { recursive: true });
    await writeFile(resolve(directory, path), content);
  };

  beforeEach(async () => {
    directory = await mkdtemp(resolve(tmpdir(), 'manga-source-bundle-'));
    await write('project/src/index.mjs', source);
    // A CommonJS package depending on a scoped ESM package, laid out as npm installs them.
    await write(
      'project/node_modules/fixture-slugify/package.json',
      JSON.stringify({ name: 'fixture-slugify', version: '1.2.3', license: 'MIT', main: 'index.js', scripts: { postinstall: 'exit 1' } }),
    );
    await write(
      'project/node_modules/fixture-slugify/index.js',
      `const { lower } = require('@fixture/case');
module.exports = (text) => lower(text).trim().replace(/[^a-z0-9]+/g, '-');`,
    );
    await write('project/node_modules/fixture-slugify/LICENSE', 'MIT License\n\nCopyright (c) Fixture Slugify authors\n');
    await write(
      'project/node_modules/@fixture/case/package.json',
      JSON.stringify({ name: '@fixture/case', version: '0.1.0', license: { type: 'ISC' }, type: 'module', exports: './index.js' }),
    );
    await write('project/node_modules/@fixture/case/index.js', 'export const lower = (text) => text.toLocaleLowerCase("en-US");');
    await write('project/node_modules/@fixture/case/NOTICE.md', 'ISC notice of the case fixture\n');
  });
  afterEach(async () => {
    expect(directory.startsWith(resolve(tmpdir(), 'manga-source-bundle-'))).toBe(true);
    await rm(directory, { recursive: true, force: true });
  });

  it('embeds the dependencies with their notices, keeps the host SDK external and runs without installing anything', async () => {
    const bundle = await bundleSource({ entry: resolve(directory, 'project/src/index.mjs'), banner: '/* Original source. MIT. */' });
    const code = new TextDecoder().decode(bundle.files.get('index.mjs'));
    const notices = new TextDecoder().decode(bundle.files.get('DEPENDENCY_NOTICES.txt'));

    expect([...bundle.files.keys()].sort()).toEqual(['DEPENDENCY_NOTICES.txt', 'index.mjs']);
    expect(bundle.dependencies.map(({ name, version, license }) => [name, version, license])).toEqual([
      ['@fixture/case', '0.1.0', 'ISC'],
      ['fixture-slugify', '1.2.3', 'MIT'],
    ]);
    expect(code).toMatch(/from "@manga-happiness\/extractor-sdk"/);
    expect(code).not.toContain('class SourceError');
    expect(code).not.toMatch(/require\(["']@fixture|require\(["']fixture-slugify|from ["']fixture-slugify/);
    expect(notices).toContain('fixture-slugify 1.2.3\nLicense: MIT');
    expect(notices).toContain('Copyright (c) Fixture Slugify authors');
    expect(notices).toContain('@fixture/case 0.1.0\nLicense: ISC');
    expect(notices).toContain('ISC notice of the case fixture');

    const files = new Map(bundle.files).set('sources.json', new TextEncoder().encode(JSON.stringify({ sources: [manifest] })));
    const archive = sourcePackageArchive(files);

    expect(sourcePackageArchive(new Map([...files].reverse()))).toEqual(archive);
    expect(
      (await bundleSource({ entry: resolve(directory, 'project/src/index.mjs'), banner: '/* Original source. MIT. */' })).files,
    ).toEqual(bundle.files);

    // The installed package has no node_modules: the dependencies run from the bundle alone.
    await rm(resolve(directory, 'project/node_modules'), { recursive: true });
    const store = new LocalSourcePackageStore(resolve(directory, 'store'));
    const offer: SourceOffer = {
      manifest,
      package: {
        packageVersion: 1,
        bytes: archive.byteLength,
        sha256: createHash('sha256').update(archive).digest('hex'),
        url: 'https://example.test/package.tar.gz',
      },
    };
    const prepared = await store.prepareBytes(offer, archive);

    expect((await readdir(prepared.directory)).sort()).toEqual(['.archive.tar.gz', 'DEPENDENCY_NOTICES.txt', 'index.mjs', 'sources.json']);
    const created = (await store.import(prepared, 'npm-dependency'))();

    expect((await created.getSearchManga({ page: 1, query: '  Solo Leveling  ' })).items[0]).toMatchObject({
      id: 'solo-leveling',
      title: '  Solo Leveling  ',
    });
    // The source throws the host SDK's own error class, so the SDK it imported is the host's.
    await expect(created.getSearchManga({ page: 1 })).rejects.toBeInstanceOf(SourceError);
  });

  it('refuses a dependency that imports a native addon', async () => {
    await write(
      'project/node_modules/fixture-slugify/index.js',
      `const addon = require('./build/Release/slug.node');
module.exports = (text) => addon.slug(text);`,
    );
    await write('project/node_modules/fixture-slugify/build/Release/slug.node', 'MZ native bytes');

    await expect(bundleSource({ entry: resolve(directory, 'project/src/index.mjs') })).rejects.toMatchObject({
      code: 'INVALID_SOURCE_PACKAGE',
      message: expect.stringContaining('Native addons are forbidden'),
    });
  });

  it.each([
    ['a compiled addon loaded through a computed path', 'prebuilds/win32-x64/slug.node', 'MZ native bytes', {}],
    ['a native build recipe', 'binding.gyp', '{ "targets": [] }', {}],
    ['a gypfile declaration', 'README.md', 'docs', { gypfile: true }],
  ])('refuses a dependency that ships %s', async (_case, path, content, metadata) => {
    await write('project/node_modules/fixture-slugify/' + path, content);
    await write(
      'project/node_modules/fixture-slugify/package.json',
      JSON.stringify({ name: 'fixture-slugify', version: '1.2.3', license: 'MIT', main: 'index.js', ...metadata }),
    );

    await expect(bundleSource({ entry: resolve(directory, 'project/src/index.mjs') })).rejects.toMatchObject({
      code: 'INVALID_SOURCE_PACKAGE',
      message: 'Bundled dependency fixture-slugify ships a native addon',
    });
  });

  it('refuses run-time imports other than the host SDK', async () => {
    await write('project/src/index.mjs', `import { readFile } from 'node:fs/promises';\n${source}\nexport const read = readFile;`);

    await expect(bundleSource({ entry: resolve(directory, 'project/src/index.mjs') })).rejects.toMatchObject({
      code: 'INVALID_SOURCE_PACKAGE',
      message: expect.stringContaining('node:fs/promises'),
    });
  });

  it('refuses to archive a native addon or a path the static validation rejects', () => {
    const body = new Uint8Array([1]);

    for (const path of ['build/Release/addon.NODE', 'node_modules/x/index.js', '../outside', 'a/../b']) {
      expect(() => sourcePackageArchive(new Map([[path, body]]))).toThrowError(
        expect.objectContaining({ code: 'INVALID_SOURCE_PACKAGE' }) as Error,
      );
    }

    const archive = gunzipSync(sourcePackageArchive(new Map([['index.mjs', body]])));

    expect(archive.subarray(0, 9).toString()).toBe('index.mjs');
    expect(archive.length).toBe(512 * 4);
  });
});
