import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { generateKeyPairSync } from 'node:crypto';
import { mkdtemp, readFile, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { gunzipSync } from 'node:zlib';
import test from 'node:test';
import { buildRelease, verifyRelease } from './runner-release.mjs';

const root = fileURLToPath(new URL('../', import.meta.url));
/** The module URL the backend passes to a release for the image's impit. */
const impitEntry = pathToFileURL(resolve(root, 'node_modules/impit/index.wrapper.js')).href;

/** Paths of a ustar archive. */
function entries(archive) {
  const tar = gunzipSync(archive);
  const names = [];

  for (let offset = 0; offset + 512 <= tar.length;) {
    const name = tar
      .subarray(offset, offset + 100)
      .toString('utf8')
      .replace(/\0.*$/s, '');

    if (!name) {
      break;
    }

    const size = parseInt(
      tar
        .subarray(offset + 124, offset + 136)
        .toString('utf8')
        .replace(/\0.*$/s, '')
        .trim(),
      8,
    );

    names.push(name);
    offset += 512 + Math.ceil(size / 512) * 512;
  }

  return names;
}

test('a signed release verifies with the test key and runs its runner', async () => {
  const directory = await mkdtemp(join(tmpdir(), 'runner-release-'));
  const { privateKey, publicKey } = generateKeyPairSync('ed25519');
  const keyFile = join(directory, 'test-key.pem');
  const publicFile = join(directory, 'test-key.pub.pem');

  await writeFile(keyFile, privateKey.export({ type: 'pkcs8', format: 'pem' }));
  await writeFile(publicFile, publicKey.export({ type: 'spki', format: 'pem' }));
  const out = join(directory, 'out');
  const release = await buildRelease({ out, version: '1.2.3', key: keyFile });

  assert.equal(release.version, '1.2.3');
  assert.deepEqual(release.contract, ['1.0', '1.1', '1.2', '1.3', '1.4', '1.5']);
  assert.match(release.engines.chromium, /^>=\d+$/);
  assert.equal(release.engines.impit, '>=0.14.10 <0.15.0');
  assert.equal((await verifyRelease({ dir: out, publicKey: publicFile })).sha256, release.sha256);

  const names = entries(await readFile(join(out, release.archive)));

  for (const expected of [
    'runner/dist/composition/main.js',
    'runner/dist/composition/solver/main.js',
    'runner/dist/composition/worker/source-worker.js',
    'runner/node_modules/@manga-happiness/extractor-sdk/dist/index.js',
    'runner/DEPENDENCY_NOTICES.txt',
    'runner/THIRD_PARTY_NOTICES.md',
  ]) {
    assert.ok(names.includes(expected), expected);
  }

  // Building twice gives the same bytes.
  const again = await buildRelease({ out: join(directory, 'again'), version: '1.2.3', key: keyFile });

  assert.equal(again.sha256, release.sha256);

  // A tampered manifest or another key is refused.
  const manifest = JSON.parse(await readFile(join(out, 'runner-release.json'), 'utf8'));

  await writeFile(join(out, 'runner-release.json'), JSON.stringify({ ...manifest, manifestVersions: [1, 2] }));
  await assert.rejects(verifyRelease({ dir: out, publicKey: publicFile }), /signature/);
  await writeFile(join(out, 'runner-release.json'), JSON.stringify(manifest));
  const other = generateKeyPairSync('ed25519').publicKey;
  const otherFile = join(directory, 'other.pub.pem');

  await writeFile(otherFile, other.export({ type: 'spki', format: 'pem' }));
  await assert.rejects(verifyRelease({ dir: out, publicKey: otherFile }), /signature/);
});

test('the bundled runner of a release completes the handshake', async () => {
  const directory = await mkdtemp(join(tmpdir(), 'runner-release-run-'));
  const release = await buildRelease({ out: directory, version: '1.0.0' });
  const extracted = join(directory, 'x');
  const tar = gunzipSync(await readFile(join(directory, release.archive)));
  const { mkdir } = await import('node:fs/promises');

  for (let offset = 0; offset + 512 <= tar.length;) {
    const name = tar
      .subarray(offset, offset + 100)
      .toString('utf8')
      .replace(/\0.*$/s, '');

    if (!name) {
      break;
    }

    const size = parseInt(
      tar
        .subarray(offset + 124, offset + 136)
        .toString('utf8')
        .replace(/\0.*$/s, '')
        .trim(),
      8,
    );
    const target = join(extracted, name);

    await mkdir(join(target, '..'), { recursive: true });
    await writeFile(target, tar.subarray(offset + 512, offset + 512 + size));
    offset += 512 + Math.ceil(size / 512) * 512;
  }

  // Outside the image's /opt/manga the release finds impit only through the module URL the backend passes.
  const missing = spawn(process.execPath, [join(extracted, 'runner/dist/composition/main.js')], {
    stdio: ['pipe', 'ignore', 'pipe'],
    env: { ...process.env, MANGA_IMPIT_ENTRY: '' },
    cwd: directory,
  });
  let missingLog = '';

  missing.stderr.on('data', (data) => (missingLog += data));
  assert.equal(await new Promise((resolve) => missing.once('exit', resolve)), 70);
  assert.match(missingLog, /impit 0\.14\.10, did not load/);

  const child = spawn(process.execPath, [join(extracted, 'runner/dist/composition/main.js')], {
    stdio: ['pipe', 'pipe', 'pipe'],
    env: { ...process.env, MANGA_IMPIT_ENTRY: impitEntry },
  });
  const hello = await new Promise((resolve, reject) => {
    let buffered = Buffer.alloc(0);

    child.stdout.on('data', (data) => {
      buffered = Buffer.concat([buffered, data]);

      if (buffered.length >= 4 && buffered.length >= 4 + buffered.readUInt32BE(0)) {
        resolve(JSON.parse(buffered.subarray(4, 4 + buffered.readUInt32BE(0)).toString('utf8')));
      }
    });
    child.once('exit', () => reject(new Error('runner exited before hello')));
  });

  child.stdin.end();
  assert.equal(hello.t, 'hello');
  assert.equal(hello.version, '1.0.0');

  // The same entry point starts the solver process.
  const solver = spawn(process.execPath, [join(extracted, 'runner/dist/composition/main.js'), 'solver'], {
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  const solverHello = await new Promise((resolve, reject) => {
    let buffered = Buffer.alloc(0);

    solver.stdout.on('data', (data) => {
      buffered = Buffer.concat([buffered, data]);

      if (buffered.length >= 4 && buffered.length >= 4 + buffered.readUInt32BE(0)) {
        resolve(JSON.parse(buffered.subarray(4, 4 + buffered.readUInt32BE(0)).toString('utf8')));
      }
    });
    solver.once('exit', () => reject(new Error('solver exited before hello')));
  });

  solver.stdin.end();
  assert.equal(solverHello.role, 'solver');
  assert.equal(solverHello.version, '1.0.0');

  // A stored source runs in a worker of the release, importing the release's own SDK.
  const manifest = {
    manifestVersion: 1,
    id: 'test.release',
    name: 'Release check',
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
  const hash = 'a'.repeat(64);
  const files = join(directory, 'store', hash, 'files');

  await mkdir(files, { recursive: true });
  await writeFile(join(files, 'sources.json'), JSON.stringify({ sources: [manifest] }));
  await writeFile(
    join(files, 'index.mjs'),
    `import { defineSource } from '@manga-happiness/extractor-sdk';
export const manifest = ${JSON.stringify(manifest)};
export const createSource = defineSource(manifest, () => ({
  async getSearchManga(input) { return { page: 1, hasNextPage: false, items: [{ sourceId: manifest.id, id: '1', title: 'Release ' + input.query, url: 'https://example.test/1', metadata: {} }] }; },
  async getMangaUpdate(input) { return { manga: input.manga }; },
  async getPageList() { return []; },
  async getImage() { throw new Error('none'); },
}));
export const sources = { [manifest.id]: { manifest, createSource } };`,
  );
  await writeFile(join(directory, 'manifest.json'), JSON.stringify(manifest));
  const search = spawn(
    process.execPath,
    [
      join(extracted, 'runner/dist/composition/main.js'),
      'search',
      '--packages-root',
      join(directory, 'store'),
      '--hash',
      hash,
      '--manifest',
      join(directory, 'manifest.json'),
      '--query',
      'ok',
    ],
    { stdio: ['ignore', 'pipe', 'pipe'], env: { ...process.env, MANGA_IMPIT_ENTRY: impitEntry } },
  );
  let output = '';

  search.stdout.on('data', (data) => (output += data));
  await new Promise((resolve) => search.once('exit', resolve));
  assert.equal(search.exitCode, 0, output);
  assert.match(output, /Release ok/);
});
