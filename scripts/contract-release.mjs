import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { contractNames, npm, packageContracts, readContractManifests } from './package-contracts.mjs';

const registry = 'https://registry.npmjs.org/';
const destination = fileURLToPath(new URL('../.build/contract-release/', import.meta.url));
const names = contractNames.map((name) => `@manga-happiness/${name}`);

export function contractReleaseVersion(base, ref, runNumber) {
  if (ref === 'refs/heads/master') {
    if (!/^[1-9]\d*$/.test(runNumber ?? '')) {
      throw new Error('An edge release requires a positive GitHub Actions run number');
    }

    return { version: `${base}-edge.${runNumber}`, tag: 'edge' };
  }

  if (ref === `refs/tags/sdk-v${base}`) {
    return { version: base, tag: 'latest' };
  }

  throw new Error(`Contract release ref must be master or refs/tags/sdk-v${base}`);
}

async function publishedManifest(origin, name, selector) {
  const url = new URL(`${encodeURIComponent(name)}/${selector}`, origin);
  const response = await fetch(url, { signal: AbortSignal.timeout(15_000) });

  if (response.status === 404) {
    return undefined;
  }

  if (!response.ok) {
    throw new Error(`npm registry returned HTTP ${response.status} for ${name}@${selector}`);
  }

  const manifest = await response.json();

  if (manifest?.name !== name || typeof manifest.version !== 'string') {
    throw new Error(`Invalid npm registry response for ${name}@${selector}`);
  }

  return manifest;
}

async function releaseManifest(manifest, directory, version) {
  const { stdout } = await npm(['pack', '--dry-run', '--json', '--ignore-scripts'], directory);
  const [{ files }] = Object.values(JSON.parse(stdout));
  const normalized = { ...manifest, dependencies: { ...manifest.dependencies } };

  delete normalized.version;
  const dependencies = { ...manifest.dependencies };

  for (const name of names) {
    if (Object.hasOwn(dependencies, name)) {
      dependencies[name] = version;
      normalized.dependencies[name] = '<contract-version>';
    }
  }

  const inventory = [];

  for (const path of files.map((file) => file.path).sort()) {
    const bytes = path === 'package.json' ? JSON.stringify(normalized) : await readFile(resolve(directory, path));

    inventory.push([path, createHash('sha256').update(bytes).digest('hex')]);
  }

  const contentHash = createHash('sha256').update(JSON.stringify(inventory)).digest('hex');

  return { ...manifest, version, dependencies, 'manga-happiness': { contentHash } };
}

export async function prepareContractRelease({ ref, runNumber, output = destination, origin = registry }) {
  const [{ version: base }] = await readContractManifests();
  const { version, tag } = contractReleaseVersion(base, ref, runNumber);
  const existing = await Promise.all(names.map((name) => publishedManifest(origin, name, version)));
  const duplicate = existing.find(Boolean);

  if (duplicate) {
    throw new Error(`Contract release already exists: ${duplicate.name}@${version}`);
  }

  const packages = await packageContracts(output, (manifest, directory) => releaseManifest(manifest, directory, version));

  if (tag === 'edge') {
    const previous = await Promise.all(names.map((name) => publishedManifest(origin, name, 'edge')));
    const previousVersion = previous[0]?.version;
    // A locally approved stage does not validate Trusted Publishing. The first CI release needs its own provenance.
    const unchanged = packages.every(
      (pkg, index) =>
        previous[index]?.version === previousVersion &&
        previous[index]?.dist?.attestations?.provenance?.predicateType &&
        previous[index]?.['manga-happiness']?.contentHash === pkg.manifest['manga-happiness'].contentHash,
    );

    if (unchanged) {
      return { version, tag, packages: [] };
    }
  }

  return { version, tag, packages };
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  const args = process.argv.slice(2);
  const dryRun = args.includes('--dry-run');

  if (args.some((arg) => arg !== '--dry-run')) {
    throw new Error('Usage: npm run contract-release -- [--dry-run]');
  }

  const { version, tag, packages } = await prepareContractRelease({
    ref: dryRun ? (process.env.CONTRACT_RELEASE_REF ?? process.env.GITHUB_REF) : process.env.GITHUB_REF,
    runNumber: process.env.GITHUB_RUN_NUMBER,
  });

  if (packages.length === 0) {
    console.log('Contract packages did not change since the latest edge release.');
  }

  for (const { name, filename } of packages) {
    await npm(
      [
        'publish',
        resolve(destination, filename),
        '--registry',
        registry,
        '--tag',
        tag,
        '--access',
        'public',
        '--ignore-scripts',
        ...(dryRun ? ['--dry-run'] : ['--provenance']),
      ],
      destination,
    );
    console.log(`${dryRun ? 'Checked' : 'Published'} ${name}@${version} with tag ${tag}.`);
  }
}
