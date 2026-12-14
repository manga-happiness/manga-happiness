import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { relative, resolve, sep } from 'node:path';
import { promisify } from 'node:util';
import { prepareContractRelease } from './contract-release.mjs';
import { contractNames, npm } from './package-contracts.mjs';

const directory = await mkdtemp(resolve(tmpdir(), 'manga-contract-consumer-'));
const artifacts = resolve(directory, 'artifacts');
let packages = [];
let base;
const server = createServer(async (request, response) => {
  try {
    const path = decodeURIComponent(new URL(request.url, base).pathname);

    if (path === '/search') {
      response.setHeader('content-type', 'application/json');
      response.end(
        JSON.stringify({
          page: 1,
          hasNextPage: false,
          items: [
            {
              sourceId: 'test.controlled',
              id: '18446744073709551615',
              title: 'External fixture',
              url: `${base}/manga/1`,
              metadata: {},
            },
          ],
        }),
      );

      return;
    }

    const pkg = packages.find((pkg) => path === `/${pkg.name}` || path === `/tarballs/${pkg.filename}`);

    if (!pkg) {
      response.writeHead(404).end();

      return;
    }

    if (path.startsWith('/tarballs/')) {
      response.setHeader('content-type', 'application/octet-stream');
      response.end(await readFile(resolve(artifacts, pkg.filename)));
    } else {
      response.setHeader('content-type', 'application/json');
      response.end(
        JSON.stringify({
          name: pkg.name,
          'dist-tags': { edge: pkg.version },
          versions: {
            [pkg.version]: {
              ...pkg.manifest,
              dist: {
                tarball: `${base}/tarballs/${pkg.filename}`,
                integrity: pkg.integrity,
                shasum: pkg.shasum,
              },
            },
          },
        }),
      );
    }
  } catch {
    response.writeHead(500).end();
  }
});

try {
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${server.address().port}`;
  const release = await prepareContractRelease({ ref: 'refs/heads/master', runNumber: '1', origin: base, output: artifacts });

  packages = release.packages;
  assert.equal(release.tag, 'edge');
  assert.equal(packages.length, contractNames.length);

  for (const pkg of packages) {
    assert.equal(pkg.version, release.version);
    assert.ok(pkg.files.includes('LICENSE'));
    assert.ok(pkg.files.includes('THIRD_PARTY_NOTICES.md'));
    assert.ok(pkg.files.includes('LICENSES/Keiyoushi-Apache-2.0.txt'));
    assert.ok(!pkg.files.some((file) => /(?:^|\/)(?:backend|frontend|extractor-runner|extensions)(?:\/|$)/.test(file)));
    assert.ok(!pkg.manifest.scripts);

    for (const [name, version] of Object.entries(pkg.manifest.dependencies ?? {})) {
      assert.ok(!/runner|frontend|backend|mangalivre|mangaflix/.test(name));

      if (name.startsWith('@manga-happiness/')) {
        assert.ok(packages.some((candidate) => candidate.name === name));
        assert.equal(version, release.version);
      } else {
        assert.match(version, /^\d+\.\d+\.\d+$/);
      }
    }
  }

  await writeFile(resolve(directory, '.npmrc'), `@manga-happiness:registry=${base}\nignore-scripts=true\naudit=false\nfund=false\n`);
  await writeFile(
    resolve(directory, 'package.json'),
    JSON.stringify(
      {
        name: 'external-contract-fixture',
        private: true,
        type: 'module',
        dependencies: Object.fromEntries(packages.map((pkg) => [pkg.name, pkg.version])),
      },
      null,
      2,
    ),
  );
  await npm(['install', '--ignore-scripts', '--no-audit', '--no-fund'], directory);
  await npm(['ci', '--ignore-scripts', '--no-audit', '--no-fund'], directory);
  const lock = JSON.parse(await readFile(resolve(directory, 'package-lock.json'), 'utf8'));

  for (const pkg of packages) {
    assert.equal(lock.packages[`node_modules/${pkg.name}`].version, release.version);
  }

  const consumer = `
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { readFile } from 'node:fs/promises';
import { createDefaultContext } from '@manga-happiness/extractor-sdk';
import * as runtime from '@manga-happiness/source-runtime';
import { invokeSource, loadSource } from '@manga-happiness/extractor-testkit';
const { createStandaloneContext } = runtime;
const require = createRequire(import.meta.url);
for (const name of ['extractor-runner', 'frontend', 'mangalivre', 'mangaflix', 'source-packages', 'source-distribution']) {
  assert.throws(() => require.resolve('@manga-happiness/' + name));
}
for (const name of ['DistributionClient', 'SourcePackageStore', 'LocalSourcePackageStore', 'InstalledSourceCatalog', 'PackageOperationJournal']) {
  assert.equal(name in runtime, false, name + ' is not part of the published runtime contract');
}
const dependencies = JSON.parse(await readFile(new URL('package.json', import.meta.url), 'utf8')).dependencies;
assert.deepEqual(dependencies, ${JSON.stringify(Object.fromEntries(packages.map((pkg) => [pkg.name, pkg.version])))});
assert.equal(typeof createDefaultContext, 'function');
const context = await createStandaloneContext({ sourceId: 'test.controlled', preferences: { baseUrl: ${JSON.stringify(base)} } });
try {
  const source = await loadSource('@manga-happiness/extractor-testkit/example', context);
  const result = await invokeSource(source, 'getSearchManga', { page: 1, query: 'fixture' });
  assert.equal(result.items[0].id, '18446744073709551615');
  assert.equal(result.items[0].title, 'External fixture');
} finally {
  await context.close();
}
console.log('External exact-version consumer installed and invoked the edge contracts without latest.');
`;

  await writeFile(resolve(directory, 'consumer.mjs'), consumer);
  const result = await promisify(execFile)(process.execPath, ['consumer.mjs'], {
    cwd: directory,
    timeout: 30_000,
    windowsHide: true,
  });

  console.log(result.stdout.trim());
} finally {
  server.closeAllConnections();
  await new Promise((resolve) => server.close(resolve));
  const owned = relative(resolve(tmpdir()), directory);

  assert.ok(owned.startsWith('manga-contract-consumer-') && !owned.includes(sep), 'Unexpected consumer path');
  await rm(directory, { recursive: true, force: true });
}
