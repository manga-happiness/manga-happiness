import { execFile } from 'node:child_process';
import assert from 'node:assert/strict';
import { cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { relative, resolve, sep } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { promisify } from 'node:util';

const execute = promisify(execFile);
const root = fileURLToPath(new URL('../', import.meta.url));

export const contractNames = ['extractor-sdk', 'source-runtime', 'extractor-testkit'];

export async function npm(args, cwd) {
  if (!process.env.npm_execpath) {
    throw new Error('Run this script through npm');
  }

  return execute(process.execPath, [process.env.npm_execpath, ...args], {
    cwd,
    timeout: 120_000,
    maxBuffer: 4 * 1024 * 1024,
    windowsHide: true,
  });
}

export async function packageContracts(destination = resolve(root, '.build/contracts')) {
  await mkdir(destination, { recursive: true });
  const staging = await mkdtemp(resolve(destination, 'staging-'));
  const packages = [];

  try {
    for (const name of contractNames) {
      const source = resolve(root, 'packages', name);
      const directory = resolve(staging, name);

      await mkdir(directory);
      const manifest = JSON.parse(await readFile(resolve(source, 'package.json'), 'utf8'));

      delete manifest.private;
      delete manifest.scripts;
      delete manifest.devDependencies;
      await cp(resolve(source, 'dist'), resolve(directory, 'dist'), { recursive: true });

      for (const file of ['LICENSE', 'THIRD_PARTY_NOTICES.md', 'LICENSES']) {
        await cp(resolve(root, file), resolve(directory, file), { recursive: true });
      }

      await cp(resolve(source, 'README.md'), resolve(directory, 'README.md'));
      await writeFile(resolve(directory, 'package.json'), JSON.stringify(manifest, null, 2) + '\n');
      const result = await npm(['pack', '--json', '--ignore-scripts', '--pack-destination', destination], directory);
      const packed = Object.values(JSON.parse(result.stdout))[0];

      packages.push({
        name: manifest.name,
        version: manifest.version,
        filename: packed.filename,
        integrity: packed.integrity,
        shasum: packed.shasum,
        manifest,
        files: packed.files.map((file) => file.path),
      });
    }

    await writeFile(resolve(destination, 'packages.json'), JSON.stringify(packages, null, 2) + '\n');

    return packages;
  } finally {
    const owned = relative(resolve(destination), staging);

    assert.ok(owned.startsWith('staging-') && !owned.includes(sep), 'Unexpected staging path');
    await rm(staging, { recursive: true, force: true });
  }
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  const packages = await packageContracts(process.argv[2] ? resolve(process.argv[2]) : undefined);

  console.log(`Packed ${packages.map((pkg) => `${pkg.name}@${pkg.version}`).join(', ')}.`);
}
