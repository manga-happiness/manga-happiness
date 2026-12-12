import { gzipSync } from 'node:zlib';
import type { SourceManifest } from '@manga-happiness/extractor-sdk';

export const packageManifest: SourceManifest = {
  manifestVersion: 1,
  id: 'test.package',
  name: 'Controlled package',
  language: 'en-us',
  version: '1.0.0',
  entrypoint: 'index.mjs',
  capabilities: {
    popular: false,
    latestUpdates: false,
    filters: false,
    dynamicFilters: false,
    preferences: false,
    browserVerification: false,
    imageUrlResolution: false,
  },
};

export function packageModule(manifest = packageManifest, title = 'Version A'): string {
  return `
import { defineSource } from '@manga-happiness/extractor-sdk';
globalThis.mangaPackageExecutions = (globalThis.mangaPackageExecutions ?? 0) + 1;
export const manifest = ${JSON.stringify(manifest)};
export const createSource = defineSource(manifest, () => ({
  async getSearchManga() { return { page: 1, hasNextPage: false, items: [{ sourceId: manifest.id, id: '18446744073709551615', title: ${JSON.stringify(title)}, url: 'https://example.test/manga', metadata: {} }] }; },
  async getMangaUpdate(input) { return { manga: input.manga }; },
  async getPageList() { return []; },
  async getImage() { throw new Error('No image in this controlled fixture'); }
}));
export const sources = { [manifest.id]: { manifest, createSource } };`;
}

export interface TarFixtureEntry {
  name: string;
  data: string;
  type?: string;
}

/** Test data writer also permits intentionally hostile paths/link types. */
export function tarFixture(entries: TarFixtureEntry[]): Buffer {
  const blocks: Buffer[] = [];

  for (const entry of entries) {
    const data = Buffer.from(entry.data);
    const header = Buffer.alloc(512);

    header.write(entry.name, 0, 100);
    header.write('0000644\0', 100);
    header.write('0000000\0', 108);
    header.write('0000000\0', 116);
    header.write(data.length.toString(8).padStart(11, '0') + '\0', 124);
    header.write('00000000000\0', 136);
    header.fill(32, 148, 156);
    header.write(entry.type ?? '0', 156);
    header.write('ustar\0', 257);
    header.write('00', 263);
    header.write(
      header
        .reduce((sum, byte) => sum + byte, 0)
        .toString(8)
        .padStart(6, '0') + '\0 ',
      148,
    );
    blocks.push(header, data, Buffer.alloc((512 - (data.length % 512)) % 512));
  }

  return gzipSync(Buffer.concat([...blocks, Buffer.alloc(1024)]));
}

export function packageEntries(manifest = packageManifest): TarFixtureEntry[] {
  return [
    { name: 'sources.json', data: JSON.stringify({ sources: [manifest] }) },
    { name: 'index.mjs', data: packageModule(manifest) },
  ];
}

export function staticPackageCases() {
  const js = { ...packageManifest, entrypoint: 'compiled.js' };

  return [
    { name: 'current', manifest: packageManifest, entries: packageEntries(), accepted: true },
    {
      name: 'esm',
      manifest: js,
      entries: [
        { name: 'sources.json', data: JSON.stringify({ sources: [js] }) },
        { name: 'compiled.js', data: packageModule(js) },
        { name: 'package.json', data: '{"type":"module"}' },
      ],
      accepted: true,
    },
    {
      name: 'divergent-manifest',
      manifest: packageManifest,
      entries: packageEntries({ ...packageManifest, version: '2.0.0' }),
      accepted: false,
    },
    ...[
      { name: 'traversal', entries: [{ name: '../outside', data: 'body' }] },
      { name: 'absolute-path', entries: [{ name: '/outside', data: 'body' }] },
      { name: 'conflict', entries: [{ name: 'SOURCES.JSON', data: 'other declaration' }] },
      { name: 'file-directory-conflict', entries: [{ name: 'index.mjs/sub', data: 'body' }] },
      { name: 'link', entries: [{ name: 'link', data: '', type: '2' }] },
      { name: 'special', entries: [{ name: 'device', data: '', type: '3' }] },
      { name: 'native-addon', entries: [{ name: 'build/Release/addon.node', data: 'MZ native bytes' }] },
      {
        name: 'metadata',
        entries: [{ name: 'package.json', data: '{"type":"module","scripts":{"install":"false"}}' }],
      },
    ].map(({ name, entries }) => ({
      name,
      manifest: packageManifest,
      entries: [...packageEntries(), ...entries],
      accepted: false,
    })),
  ];
}
