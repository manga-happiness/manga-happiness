import { access, cp, mkdir, readFile, readdir, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';

const root = fileURLToPath(new URL('../', import.meta.url));
const destination = process.argv[2];

if (!destination) {
  throw new Error('Usage: node scripts/package-notices.mjs <distribution-directory>');
}

const required = [
  'LICENSE',
  'THIRD_PARTY_NOTICES.md',
  'LICENSES/Keiyoushi-Apache-2.0.txt',
  'LICENSES/Komikku-Apache-2.0.txt',
  'LICENSES/EPL-2.0.txt',
  'LICENSES/Logback-NOTICE.txt',
  'LICENSES/JsonSchemaValidator-MIT.txt',
  'LICENSES/Karacteristics-MIT.txt',
  'LICENSES/KotlinCodepoints-MIT.txt',
  'LICENSES/DoistxNormalize-MIT.txt',
  'LICENSES/Impit-Apache-2.0.txt',
];

for (const file of required) {
  await access(resolve(root, file));
}

await mkdir(resolve(destination), { recursive: true });

for (const file of ['LICENSE', 'THIRD_PARTY_NOTICES.md', 'LICENSES']) {
  await cp(resolve(root, file), resolve(destination, file), { recursive: true });
}

// Production workspaces are shipped together; include every external production
// lockfile entry, including nested versions, without copying credentials or caches.
const lock = JSON.parse(await readFile(resolve(root, 'package-lock.json'), 'utf8'));
const inventory = [];

for (const [location, entry] of Object.entries(lock.packages)) {
  if (!location.includes('node_modules/') || entry.dev || entry.link) {
    continue;
  }

  const directory = resolve(root, location);
  const installed = await readFile(resolve(directory, 'package.json'), 'utf8').catch((error) => {
    // Optional platform packages (e.g. esbuild's per-OS binaries) exist only on their platform.
    if (error.code === 'ENOENT' && entry.optional) {
      return undefined;
    }

    throw error;
  });

  if (installed === undefined) {
    continue;
  }

  const manifest = JSON.parse(installed);

  if (manifest.version !== entry.version || !entry.license) {
    throw new Error('Production dependency license/version is missing or differs from lockfile');
  }

  let files = (await readdir(directory)).filter((name) => /^(licen[cs]e|copying|notice|mit-license(?:\.|$))/i.test(name));
  let licenseDirectory = directory;

  // esbuild's per-platform binary packages declare its MIT license without copying the text;
  // it lives in the main `esbuild` package of the same release.
  if (files.length === 0 && manifest.name.startsWith('@esbuild/')) {
    licenseDirectory = resolve(root, 'node_modules/esbuild');
    files = (await readdir(licenseDirectory)).filter((name) => /^licen[cs]e/i.test(name));
  }

  // impit and its per-platform binary packages declare Apache-2.0 without shipping the text; the
  // upstream LICENSE.md of the same release is pinned in `LICENSES/`.
  if (files.length === 0 && (manifest.name === 'impit' || manifest.name.startsWith('impit-'))) {
    licenseDirectory = resolve(root, 'LICENSES');
    files = ['Impit-Apache-2.0.txt'];
  }

  if (files.length === 0) {
    throw new Error(`License text missing for ${manifest.name}`);
  }

  const target = resolve(destination, 'third-party/npm', manifest.name.replaceAll('/', '__') + '@' + entry.version);

  await mkdir(target, { recursive: true });

  for (const name of files) {
    await cp(resolve(licenseDirectory, name), resolve(target, name), { recursive: true });
  }

  if (manifest.name === '@novnc/novnc') {
    // MPL corresponding source and all nested terms remain available offline.
    await cp(directory, resolve(destination, 'third-party/novnc-source'), { recursive: true });
  }

  inventory.push({ name: manifest.name, version: entry.version, license: entry.license, files });
}

await writeFile(resolve(destination, 'third-party/npm-inventory.json'), JSON.stringify(inventory, null, 2));
const sourceArchives = [
  {
    artifact: 'logback-core',
    version: '1.6.6',
    sha256: '2da2e76aa79f98770ffba58311b495e0e710b8bc6f46504249d039262668fe96',
  },
  {
    artifact: 'logback-classic',
    version: '1.6.6',
    sha256: 'e3a8a1a00701c54f0b23c2c1427c307e9481da6c0696a7abf3a38a77322288d0',
  },
];
const sourcesDirectory = resolve(destination, 'third-party/jvm-sources');
const mavenCentral = ['https://repo.maven.apache.org/maven2/', 'https://repo1.maven.org/maven2/'];

async function fetchJvmSource(entry, name) {
  const failures = [];

  for (const origin of mavenCentral) {
    const url = new URL(`ch/qos/logback/${entry.artifact}/${entry.version}/${name}`, origin);

    try {
      const response = await fetch(url, { signal: AbortSignal.timeout(30000) });

      if (response.ok) return Buffer.from(await response.arrayBuffer());

      failures.push(`${url.hostname}: HTTP ${response.status}`);
      await response.body?.cancel();
    } catch (error) {
      failures.push(`${url.hostname}: ${error.name}`);
    }
  }

  throw new Error(`Corresponding JVM source archive ${name} is unavailable (${failures.join(', ')})`);
}

await mkdir(sourcesDirectory, { recursive: true });

for (const entry of sourceArchives) {
  const name = `${entry.artifact}-${entry.version}-sources.jar`;
  const target = resolve(sourcesDirectory, name);
  let bytes;

  try {
    bytes = await readFile(target);
  } catch (error) {
    if (error.code !== 'ENOENT') {
      throw error;
    }
  }

  if (!bytes || createHash('sha256').update(bytes).digest('hex') !== entry.sha256) {
    bytes = await fetchJvmSource(entry, name);

    if (bytes.length > 2 * 1024 * 1024 || createHash('sha256').update(bytes).digest('hex') !== entry.sha256) {
      throw new Error('Corresponding JVM source archive checksum differs');
    }

    await writeFile(target, bytes);
  }
}

await writeFile(resolve(sourcesDirectory, 'inventory.json'), JSON.stringify(sourceArchives, null, 2));
console.log(`Packaged original/upstream terms and licenses for ${inventory.length} production npm entries.`);
