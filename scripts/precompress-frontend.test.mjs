import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdir, mkdtemp, readFile, readdir, realpath, rm, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { brotliDecompressSync, gunzipSync } from 'node:zlib';
import { precompressFrontend } from './precompress-frontend.mjs';

async function fixture(context) {
  const directory = await mkdtemp(join(await realpath(tmpdir()), 'frontend-compression-'));

  context.after(() => rm(directory, { recursive: true, force: true }));

  return directory;
}

test('precompresses only text files of at least 1 KiB when the result is smaller', async (context) => {
  const directory = await fixture(context);
  const nested = join(directory, 'nested');

  await mkdir(nested);
  const original = Buffer.from('<p>Frontend</p>'.repeat(128));

  await writeFile(join(nested, 'index.html'), original);
  await writeFile(join(directory, 'small.txt'), 'x'.repeat(1023));
  await writeFile(join(directory, 'image.png'), original);
  const incompressible = Buffer.concat(Array.from({ length: 32 }, (_, index) => createHash('sha256').update(String(index)).digest()));

  await writeFile(join(directory, 'incompressible.txt'), incompressible);

  await precompressFrontend(directory);
  assert.deepEqual(brotliDecompressSync(await readFile(join(nested, 'index.html.br'))), original);
  assert.deepEqual(gunzipSync(await readFile(join(nested, 'index.html.gz'))), original);
  assert.deepEqual((await readdir(directory)).sort(), ['image.png', 'incompressible.txt', 'nested', 'small.txt']);

  await writeFile(join(nested, 'index.html'), 'short');
  await precompressFrontend(directory);
  assert.deepEqual(await readdir(nested), ['index.html']);
});

test('refuses links inside the output and a linked output directory', async (context) => {
  const directory = await fixture(context);
  const output = join(directory, 'browser');
  const target = join(directory, 'outside');

  await mkdir(output);
  await mkdir(target);
  await writeFile(join(output, 'index.html'), 'a'.repeat(1024));
  await symlink(target, join(output, 'linked'), 'junction');
  await assert.rejects(precompressFrontend(output), /Invalid frontend output/);
  await assert.rejects(precompressFrontend(join(output, 'linked')), /Invalid frontend output directory/);
  assert.deepEqual((await readdir(output)).sort(), ['index.html', 'linked']);
  assert.deepEqual(await readdir(target), []);
});
