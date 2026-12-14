import { createServer } from 'node:http';
import { createHash } from 'node:crypto';
import { existsSync } from 'node:fs';
import { readFile } from 'node:fs/promises';

const png = await readFile(new URL('./fixtures/tall.png', import.meta.url));

import { packageManifest, packageModule, tarFixture } from './package-fixtures.ts';

const archives = new Map();
const makeOffer = (version, id = packageManifest.id, manifestVersion, privateOrigin = false, metadata = {}) => {
  const manifest = {
    ...packageManifest,
    id,
    ...(manifestVersion === undefined ? {} : { manifestVersion }),
    version,
    ...(metadata.name ? { name: metadata.name } : {}),
    ...(metadata.language ? { language: metadata.language } : {}),
    ...(metadata.nsfw !== undefined ? { nsfw: metadata.nsfw } : {}),
    ...(metadata.minimumSdk !== undefined ? { minimumSdk: metadata.minimumSdk } : {}),
    capabilities: { ...packageManifest.capabilities, ...metadata.capabilities },
    upstream: {
      repository: 'https://example.test/upstream',
      revision: 'controlled-pinned-reference',
      path: 'controlled/source',
      sourceId: metadata.upstreamSourceId ?? '18446744073709551615',
      license: 'MIT',
    },
    ...(metadata.acceptedUpstreamSourceIds ? { acceptedUpstreamSourceIds: metadata.acceptedUpstreamSourceIds } : {}),
  };
  const bytes = tarFixture([
    { name: 'sources.json', data: JSON.stringify({ sources: [manifest] }) },
    {
      name: 'index.mjs',
      data:
        process.env.MANGA_PACKAGE_IMAGES === 'true'
          ? `
import { defineSource, readImageResponse } from '@manga-happiness/extractor-sdk';
export const manifest = ${JSON.stringify(manifest)};
export const createSource = defineSource(manifest, (context) => ({
  async getSearchManga(input) { return {page: input.page, hasNextPage: input.page === 1, items:[{sourceId:manifest.id,id:'18446744073709551615',title:'Packaged ${version}',url:'${base}/manga',metadata:{}}]}; },
  async getMangaUpdate(input) { return {manga:input.manga,chapters:[1,2,3].map(n=>({sourceId:manifest.id,id:'chapter-'+n,mangaId:input.manga.id,name:'Chapter '+n,url:'${base}/chapter/'+n,metadata:{}}))}; },
  async getPageList(chapter) { return [{sourceId:manifest.id,id:chapter.id+':0',chapterId:chapter.id,index:0,url:'${base}/fixture.png',metadata:{}}]; },
  async getImage(page, options) { return readImageResponse(await context.http.request({url:page.url,signal:options?.signal}), page.url); }
}));
export const sources = { [manifest.id]: { manifest, createSource } };
`
          : packageModule(manifest, 'Packaged ' + version).replace(
              'return { manga: input.manga };',
              'return { manga: input.manga, chapters: [] };',
            ),
    },
  ]);
  const artifactPath = (privateOrigin ? '/private' : '') + '/releases/' + id + '/' + version + '/source.tar.gz';

  archives.set(artifactPath, bytes);

  return {
    manifest,
    package: {
      packageVersion: 1,
      url: base + artifactPath,
      bytes: bytes.length,
      sha256: createHash('sha256').update(bytes).digest('hex'),
    },
  };
};
/** One multi-source archive with a source per ID; every offer points at the same bytes. */
const makeSharedOffers = (version, ids, privateOrigin = false, label = '') => {
  const manifests = ids.map((id) => ({ ...packageManifest, id, language: id.split('.')[0], version }));
  const bytes = tarFixture([
    { name: 'sources.json', data: JSON.stringify({ sources: manifests }) },
    {
      name: 'index.mjs',
      data: `
import { defineSource } from '@manga-happiness/extractor-sdk';
const manifests = ${JSON.stringify(manifests)};
export const sources = Object.fromEntries(manifests.map((manifest) => [manifest.id, { manifest, createSource: defineSource(manifest, () => ({
  async getSearchManga(input) { return { page: input.page, hasNextPage: false, items: [{ sourceId: manifest.id, id: '18446744073709551615', title: 'Shared ' + manifest.language + ' ${version}${label}', url: '${base}/manga', metadata: {} }] }; },
  async getMangaUpdate(input) { return { manga: input.manga, chapters: [] }; },
  async getPageList() { return []; },
  async getImage() { throw new Error('No image in this controlled fixture'); }
})) }]));
`,
    },
  ]);
  const artifactPath = (privateOrigin ? '/private' : '') + '/releases/all.shared/' + version + '/source.tar.gz';

  archives.set(artifactPath, bytes);
  const archive = {
    packageVersion: 1,
    url: base + artifactPath,
    bytes: bytes.length,
    sha256: createHash('sha256').update(bytes).digest('hex'),
  };

  return manifests.map((manifest) => ({ manifest, package: archive }));
};
const distribution = createServer(async (request, response) => {
  try {
    if (request.url === '/fixture.png') {
      if (request.headers.authorization || request.headers['x-api-key']) {
        response.writeHead(403).end();

        return;
      }

      // A test can hold transfers until an admitted job is paused. Cancellation closes the request.
      const gate = process.env.MANGA_PACKAGE_IMAGE_GATE;

      if (gate && existsSync(gate)) return;

      response.setHeader('content-type', 'image/png');
      response.end(png);

      return;
    }

    const url = new URL(request.url, base);
    const privateOrigin = url.pathname.startsWith('/private/');
    const authorized =
      privateOrigin &&
      request.headers[process.env.MANGA_REPOSITORY_TEST_HEADER ?? 'authorization'] ===
        (process.env.MANGA_REPOSITORY_TEST_HEADER
          ? process.env.MANGA_REPOSITORY_TEST_TOKEN
          : 'Bearer ' + process.env.MANGA_REPOSITORY_TEST_TOKEN) &&
      (!process.env.MANGA_REPOSITORY_TEST_BASIC_AUTH || request.headers.authorization === process.env.MANGA_REPOSITORY_TEST_BASIC_AUTH);

    if (request.headers.cookie || (privateOrigin ? !authorized : request.headers.authorization)) {
      response.writeHead(403).end();

      return;
    }

    if (url.pathname === '/index.json' || url.pathname === '/private/index.json') {
      const control = JSON.parse(await readFile(process.env.MANGA_PACKAGE_CONTROL, 'utf8'));

      if (control.unavailable) {
        response.writeHead(503).end();

        return;
      }

      if (control.invalidIndex) {
        response.setHeader('content-type', 'text/html');
        response.end('<html>private upstream diagnostic</html>');

        return;
      }

      response.setHeader('content-type', 'application/json');
      response.end(
        JSON.stringify({
          indexVersion: 1,
          name: 'Controlled source repository',
          sources: control.empty
            ? []
            : control.shared
              ? makeSharedOffers(control.shared.version, control.shared.ids, privateOrigin, control.shared.label)
              : control.sources
                ? control.sources.map((entry) => makeOffer(entry.version, entry.id, entry.manifestVersion, privateOrigin, entry))
                : [makeOffer(control.version)],
        }),
      );
    } else {
      const bytes = archives.get(url.pathname);

      if (!bytes) {
        response.writeHead(404).end();
      } else {
        response.end(
          JSON.parse(await readFile(process.env.MANGA_PACKAGE_CONTROL, 'utf8')).corrupt ? Buffer.from('corrupt fixture archive') : bytes,
        );
      }
    }
  } catch {
    response.writeHead(503).end();
  }
});

await new Promise((resolve) => distribution.listen(0, '127.0.0.1', resolve));
const base = 'http://127.0.0.1:' + distribution.address().port;

// Only the repository: the backend verifies and runs these packages with the real runner over stdio.
console.log(
  JSON.stringify({
    indexUrl: base + (process.env.MANGA_REPOSITORY_TEST_TOKEN ? '/private' : '') + '/index.json',
  }),
);
let stopping = false;
const close = async () => {
  if (stopping) {
    return;
  }

  stopping = true;
  distribution.closeAllConnections();
  await new Promise((resolve) => distribution.close(resolve));
  process.exit(0);
};

process.stdin.once('data', () => {
  void close();
});
process.once('SIGTERM', () => {
  void close();
});
