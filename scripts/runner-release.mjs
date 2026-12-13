// Builds a runner release: the `runner` and `solver` entry points (and the worker) bundled with
// esbuild, the host SDK as its own module (sources import it by name), notices of every bundled
// dependency, a deterministic archive and `runner-release.json` signed with Ed25519.
//
//   node scripts/runner-release.mjs build --out <dir> [--version x.y.z] [--key <pkcs8.pem>]
//   node scripts/runner-release.mjs verify --dir <dir> --public-key <spki.pem>
//
// Playwright and impit are not bundled: the image provides them (Playwright with its Chromium, impit with
// the native binary of its architecture), and releases declare the Chromium, impit and Node they need in
// `engines`.
import { createHash, createPrivateKey, createPublicKey, sign, verify } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { mkdir, readFile, readdir, writeFile } from 'node:fs/promises';
import { join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';
import { sourceArchive } from './source-archive.mjs';

const root = fileURLToPath(new URL('../', import.meta.url));
const runner = resolve(root, 'packages/extractor-runner');

/** Contract levels and source manifest versions this tree speaks; the backend checks them. */
async function capabilities() {
  const { CONTRACT_LEVELS } = await import(new URL('../packages/runtime-protocol/dist/index.js', import.meta.url).href);
  const { sourceContractSupport } = await import(new URL('../packages/extractor-sdk/dist/index.js', import.meta.url).href);

  return { contract: [...CONTRACT_LEVELS], manifestVersions: [...sourceContractSupport.manifestVersions] };
}

function chromium() {
  const browsers = JSON.parse(readFileSync(resolve(root, 'node_modules/playwright-core/browsers.json'), 'utf8')).browsers;

  return browsers.find((browser) => browser.name === 'chromium').browserVersion.split('.')[0];
}

/** The impit versions a release accepts: those of the installed minor, whose profiles and API it was built for. */
function impit() {
  const version = JSON.parse(readFileSync(resolve(root, 'node_modules/impit/package.json'), 'utf8')).version;
  const [major, minor] = version.split('.').map(Number);

  return `>=${version} <${major}.${minor + 1}.0`;
}

/** Name, version, license and license texts of every node_modules package in a metafile. */
async function dependencies(metafiles) {
  const packages = new Map();

  for (const metafile of metafiles) {
    for (const input of Object.keys(metafile.inputs)) {
      const match = /^(.*node_modules[\\/](?:@[^\\/]+[\\/])?[^\\/]+)[\\/]/.exec(input);

      if (!match) {
        continue;
      }

      const directory = resolve(root, match[1]);
      const manifest = JSON.parse(await readFile(join(directory, 'package.json'), 'utf8'));
      const key = `${manifest.name}@${manifest.version}`;

      if (packages.has(key)) {
        continue;
      }

      const texts = [];

      for (const entry of (await readdir(directory)).sort()) {
        if (/^(licen[cs]e|copying|notice)/i.test(entry)) {
          texts.push((await readFile(join(directory, entry), 'utf8')).slice(0, 256 * 1024));
        }
      }

      packages.set(key, {
        name: manifest.name,
        version: manifest.version,
        license: typeof manifest.license === 'string' ? manifest.license : (manifest.license?.type ?? 'UNKNOWN'),
        texts,
      });
    }
  }

  return [...packages.values()].sort((left, right) => left.name.localeCompare(right.name));
}

function notices(packages) {
  const header = [
    'Third-party software bundled in this runner release.',
    'The original runner code is MIT; see the repository THIRD_PARTY_NOTICES.md for adapted code.',
    '',
  ];

  return (
    header
      .concat(
        packages.flatMap((entry) => [
          '-'.repeat(72),
          `${entry.name} ${entry.version}`,
          `License: ${entry.license}`,
          '',
          ...entry.texts.map((text) => text.trimEnd()),
          '',
        ]),
      )
      .join('\n')
      .replaceAll('\r\n', '\n') + '\n'
  );
}

/** Canonical bytes a signature covers: the release manifest without its signature, keys sorted. */
export function signedBytes(release) {
  const sorted = (value) =>
    Array.isArray(value)
      ? value.map(sorted)
      : value && typeof value === 'object'
        ? Object.fromEntries(
            Object.keys(value)
              .sort()
              .map((key) => [key, sorted(value[key])]),
          )
        : value;
  const unsigned = { ...release };

  delete unsigned.signature;

  return Buffer.from(JSON.stringify(sorted(unsigned)), 'utf8');
}

export async function buildRelease({ out, version, key }) {
  const common = {
    bundle: true,
    platform: 'node',
    format: 'esm',
    target: 'node26',
    write: false,
    metafile: true,
    legalComments: 'none',
    logLevel: 'silent',
    // Bundled CommonJS dependencies require Node built-ins at run time.
    banner: { js: "import { createRequire as __runnerRequire } from 'node:module'; const require = __runnerRequire(import.meta.url);" },
  };
  const entries = {
    'dist/composition/main': resolve(runner, 'src/composition/main.ts'),
    'dist/composition/worker/source-worker': resolve(runner, 'src/composition/worker/source-worker.ts'),
    'dist/composition/solver/main': resolve(runner, 'src/composition/solver/main.ts'),
  };
  const runnerBuild = await build({
    ...common,
    entryPoints: entries,
    outdir: 'runner',
    external: ['@manga-happiness/extractor-sdk', 'playwright', 'impit'],
  });
  const sdkBuild = await build({
    ...common,
    entryPoints: { 'node_modules/@manga-happiness/extractor-sdk/dist/index': resolve(root, 'packages/extractor-sdk/dist/index.js') },
    outdir: 'runner',
  });
  const files = new Map();

  for (const output of [...runnerBuild.outputFiles, ...sdkBuild.outputFiles]) {
    files.set(`runner/${relative(resolve('runner'), output.path).replaceAll('\\', '/')}`, Buffer.from(output.contents));
  }

  files.set(
    'runner/package.json',
    Buffer.from(JSON.stringify({ name: 'manga-happiness-runner', version, private: true, type: 'module' }, null, 2) + '\n'),
  );
  files.set(
    'runner/node_modules/@manga-happiness/extractor-sdk/package.json',
    Buffer.from(
      JSON.stringify(
        {
          name: '@manga-happiness/extractor-sdk',
          version: JSON.parse(readFileSync(resolve(root, 'packages/extractor-sdk/package.json'), 'utf8')).version,
          type: 'module',
          exports: { '.': './dist/index.js' },
        },
        null,
        2,
      ) + '\n',
    ),
  );
  files.set('runner/LICENSE', readFileSync(resolve(root, 'LICENSE')));
  files.set('runner/THIRD_PARTY_NOTICES.md', readFileSync(resolve(root, 'THIRD_PARTY_NOTICES.md')));
  files.set('runner/DEPENDENCY_NOTICES.txt', Buffer.from(notices(await dependencies([runnerBuild.metafile, sdkBuild.metafile]))));

  const ordered = new Map([...files].sort(([left], [right]) => left.localeCompare(right)));
  const archive = sourceArchive(ordered);
  const node = JSON.parse(readFileSync(resolve(root, 'package.json'), 'utf8')).engines.node;
  const release = {
    version,
    ...(await capabilities()),
    engines: { node: `>=${node}`, chromium: `>=${chromium()}`, impit: impit() },
    archive: `runner-${version}.tar.gz`,
    sha256: createHash('sha256').update(archive).digest('hex'),
    bytes: archive.byteLength,
  };

  if (key) {
    release.signature = sign(null, signedBytes(release), createPrivateKey(readFileSync(key))).toString('base64');
  }

  await mkdir(out, { recursive: true });
  await writeFile(join(out, release.archive), archive);
  await writeFile(join(out, 'runner-release.json'), JSON.stringify(release, null, 2) + '\n');

  return release;
}

export async function verifyRelease({ dir, publicKey }) {
  const release = JSON.parse(await readFile(join(dir, 'runner-release.json'), 'utf8'));
  const archive = await readFile(join(dir, release.archive));

  if (createHash('sha256').update(archive).digest('hex') !== release.sha256 || archive.byteLength !== release.bytes) {
    throw new Error('Release archive does not match its manifest');
  }

  if (
    !release.signature ||
    !verify(null, signedBytes(release), createPublicKey(readFileSync(publicKey)), Buffer.from(release.signature, 'base64'))
  ) {
    throw new Error('Release signature is invalid');
  }

  return release;
}

function option(name) {
  const index = process.argv.indexOf(`--${name}`);

  return index > 0 ? process.argv[index + 1] : undefined;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const command = process.argv[2];

  if (command === 'build') {
    const version = option('version') ?? JSON.parse(readFileSync(resolve(runner, 'package.json'), 'utf8')).version;
    const key = option('key');

    if (key && !existsSync(key)) {
      throw new Error('Signing key file not found');
    }

    const release = await buildRelease({ out: resolve(option('out') ?? '.build/runner-release'), version, ...(key ? { key } : {}) });

    console.log(
      `Runner release ${release.version}: ${release.archive} sha256=${release.sha256}${release.signature ? ' signed' : ' UNSIGNED'}`,
    );
  } else if (command === 'verify') {
    const release = await verifyRelease({ dir: resolve(option('dir')), publicKey: resolve(option('public-key')) });

    console.log(`Runner release ${release.version} verified`);
  } else {
    console.error(
      'Usage: runner-release.mjs build --out <dir> [--version x.y.z] [--key <pkcs8.pem>] | verify --dir <dir> --public-key <spki.pem>',
    );
    process.exitCode = 64;
  }
}
