import assert from 'node:assert/strict';
import { mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { dirname, resolve } from 'node:path';
import { test } from 'node:test';
import { contractReleaseVersion, prepareContractRelease } from './contract-release.mjs';
import { readContractManifests } from './package-contracts.mjs';

test('release refs use the workspace base and Actions run number', () => {
  assert.deepEqual(contractReleaseVersion('1.2.0', 'refs/heads/master', '42'), { version: '1.2.0-edge.42', tag: 'edge' });
  assert.deepEqual(contractReleaseVersion('1.2.0', 'refs/tags/sdk-v1.2.0'), { version: '1.2.0', tag: 'latest' });
  assert.throws(() => contractReleaseVersion('1.2.0', 'refs/tags/sdk-v1.1.0'), /release ref/);
  assert.throws(() => contractReleaseVersion('1.2.0', 'refs/heads/master', '01'), /run number/);
  assert.throws(() => contractReleaseVersion('1.2.0', 'refs/heads/feature', '42'), /release ref/);
});

test('publishes all three on a content change or to establish provenance and refuses an existing version', async (t) => {
  const tempRoot = resolve(tmpdir());
  const output = await mkdtemp(resolve(tempRoot, 'contract-release-'));
  const manifests = new Map();
  const requests = [];
  const server = createServer((request, response) => {
    requests.push(request.method);
    const manifest = manifests.get(decodeURIComponent(request.url));

    response.writeHead(manifest ? 200 : 404, { 'content-type': 'application/json' });
    response.end(JSON.stringify(manifest ?? { error: 'not found' }));
  });

  t.after(async () => {
    await new Promise((done) => server.close(done));
    assert.equal(dirname(output), tempRoot);
    await rm(output, { recursive: true, force: true });
  });
  await new Promise((done) => server.listen(0, '127.0.0.1', done));
  const origin = `http://127.0.0.1:${server.address().port}/`;
  const [{ version: base }] = await readContractManifests();
  const prepare = (runNumber) => prepareContractRelease({ ref: 'refs/heads/master', runNumber, origin, output });

  const initial = await prepare('42');

  assert.equal(initial.packages.length, 3);

  for (const { name, manifest, files } of initial.packages) {
    assert.equal(manifest.version, `${base}-edge.42`);
    assert.equal(manifest.publishConfig.access, 'public');
    assert.match(manifest['manga-happiness'].contentHash, /^[a-f0-9]{64}$/);
    assert.ok(files.includes('dist/index.js'));
    assert.ok(files.includes('LICENSE'));

    for (const [dependency, version] of Object.entries(manifest.dependencies)) {
      if (dependency.startsWith('@manga-happiness/')) {
        assert.equal(version, initial.version);
      }
    }

    manifests.set(`/${name}/edge`, manifest);
    manifests.set(`/${name}/${initial.version}`, manifest);
  }

  assert.equal((await prepare('43')).packages.length, 3);
  await assert.rejects(prepare('42'), /already exists/);

  const dist = { attestations: { provenance: { predicateType: 'https://slsa.dev/provenance/v1' } } };

  for (const { name, manifest } of initial.packages) {
    manifests.set(`/${name}/edge`, { ...manifest, dist });
  }

  assert.deepEqual(await prepare('44'), { version: `${base}-edge.44`, tag: 'edge', packages: [] });

  const first = { ...initial.packages[0].manifest, dist };

  manifests.set(`/${first.name}/edge`, { ...first, 'manga-happiness': { contentHash: '0'.repeat(64) } });
  assert.equal((await prepare('45')).packages.length, 3);
  manifests.set(`/${first.name}/edge`, { ...first, version: `${base}-edge.41` });
  assert.equal((await prepare('46')).packages.length, 3);
  const stable = await prepareContractRelease({ ref: `refs/tags/sdk-v${base}`, output, origin });

  assert.equal(stable.version, base);
  assert.equal(stable.tag, 'latest');
  assert.equal(stable.packages.length, 3);
  assert.ok(requests.every((method) => method === 'GET'));
});
