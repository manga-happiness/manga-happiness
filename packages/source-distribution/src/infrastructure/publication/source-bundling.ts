import { lstat, readdir, readFile } from 'node:fs/promises';
import { dirname, isAbsolute, join, resolve, sep } from 'node:path';
import { gzipSync } from 'node:zlib';
import { build } from 'esbuild';
import type { Plugin } from 'esbuild';
import { isNativeAddonPath, isSourcePackagePath, SourceError } from '@manga-happiness/extractor-sdk';
import type { BundledDependency } from '../../domain/models/publication/bundled-dependency.js';
import { dependencyNotices, dependencyNoticesPath } from '../../domain/services/dependency-notices.js';
import type { SourceBundle } from './source-bundle.js';
import type { SourceBundleOptions } from './source-bundle-options.js';

/** The only module a source package imports at run time: the host's SDK, never a bundled copy. */
const hostSdk = '@manga-happiness/extractor-sdk';
const licenseFile = /^(?:licen[cs]e|copying|notice)(?:[.-].*)?$/i;
const maxLicenseBytes = 256 * 1024;
const maxScannedEntries = 20_000;

const refuse = (message: string): never => {
  throw new SourceError('INVALID_SOURCE_PACKAGE', message);
};

/** Refuses every `.node` import while bundling; addons loaded through computed paths are caught by the scan. */
const nativeAddons: Plugin = {
  name: 'refuse-native-addons',
  setup(builder) {
    builder.onResolve({ filter: /\.node$/i }, (args) => ({
      errors: [{ text: `Native addons are forbidden in source packages: ${args.path}` }],
    }));
  },
};

/**
 * Bundles a source and its third-party npm dependencies into one ESM entrypoint for publication. Runs only in
 * standalone publication tooling, never on the server: the host SDK stays external, any other external import or
 * native addon is refused, and the notices of every embedded dependency are generated next to the bundle.
 */
export async function bundleSource(options: SourceBundleOptions): Promise<SourceBundle> {
  const entry = resolve(options.entry);
  const workingDirectory = resolve(options.workingDirectory ?? dirname(entry));
  let result;

  try {
    result = await build({
      entryPoints: [entry],
      absWorkingDir: workingDirectory,
      outfile: 'index.mjs',
      bundle: true,
      platform: 'node',
      target: 'node26',
      format: 'esm',
      write: false,
      metafile: true,
      logLevel: 'silent',
      external: [hostSdk],
      legalComments: 'inline',
      plugins: [nativeAddons],
      ...(options.banner ? { banner: { js: options.banner } } : {}),
    });
  } catch (error) {
    const messages = (error as { errors?: { text: string }[] }).errors?.map((message) => message.text) ?? [];

    return refuse(
      messages.find((message) => message.startsWith('Native addons')) ?? `Source bundling failed: ${messages[0] ?? 'unknown error'}`,
    );
  }

  const output = result.outputFiles[0] ?? refuse('Source bundling produced no output');

  for (const meta of Object.values(result.metafile.outputs)) {
    for (const dependency of meta.imports) {
      if (dependency.external && dependency.path !== hostSdk) {
        refuse(`Source packages import only the host SDK at run time, not ${dependency.path}`);
      }
    }
  }

  const roots = new Set<string>();

  for (const input of Object.keys(result.metafile.inputs)) {
    if (/^[a-z][a-z0-9-]+:/i.test(input)) {
      continue;
    }

    const path = isAbsolute(input) ? input : resolve(workingDirectory, input);

    if (isNativeAddonPath(path.replaceAll(sep, '/'))) {
      refuse(`Native addons are forbidden in source packages: ${input}`);
    }

    const root = packageRoot(path);

    if (root) {
      roots.add(root);
    }
  }

  const dependencies: BundledDependency[] = [];

  for (const root of [...roots].sort()) {
    dependencies.push(await bundledDependency(root));
  }

  const files = new Map<string, Uint8Array>([['index.mjs', output.contents]]);

  if (dependencies.length) {
    files.set(dependencyNoticesPath, new TextEncoder().encode(dependencyNotices(dependencies)));
  }

  return { files, dependencies };
}

/**
 * Writes the published ustar format: regular files only, sorted, without timestamps, owners or host bytes, so
 * the same files always give the same immutable archive. Refuses paths the static validation would refuse.
 */
export function sourcePackageArchive(files: ReadonlyMap<string, Uint8Array>): Uint8Array {
  const blocks: Buffer[] = [];
  const names = [...files.keys()].sort((left, right) => (left < right ? -1 : left > right ? 1 : 0));

  for (const name of names) {
    if (
      !isSourcePackagePath(name) ||
      Buffer.byteLength(name) > 100 ||
      name.split('/').some((segment) => segment.toLowerCase() === 'node_modules')
    ) {
      refuse(`Unsafe package path: ${name}`);
    }

    if (isNativeAddonPath(name)) {
      refuse(`Native addons are forbidden in source packages: ${name}`);
    }

    const data = Buffer.from(files.get(name)!);
    const header = Buffer.alloc(512);

    header.write(name, 0, 100);

    for (const [offset, length, value] of [
      [100, 8, 0o644],
      [108, 8, 0],
      [116, 8, 0],
      [124, 12, data.length],
      [136, 12, 0],
    ] as const) {
      header.write(value.toString(8).padStart(length - 1, '0') + '\0', offset, length);
    }

    header.fill(32, 148, 156);
    header.write('0', 156);
    header.write('ustar\0', 257);
    header.write('00', 263);
    header.write(
      header
        .reduce((sum, byte) => sum + byte, 0)
        .toString(8)
        .padStart(6, '0') + '\0 ',
      148,
      8,
    );
    blocks.push(header, data, Buffer.alloc((512 - (data.length % 512)) % 512));
  }

  const archive = gzipSync(Buffer.concat([...blocks, Buffer.alloc(1024)]), { level: 9 });

  // Pin the RFC 1952 OS byte, which zlib sets from the host, so every platform gives the same bytes.
  archive[9] = 0xff;

  return new Uint8Array(archive);
}

/** Root directory of the npm package that owns a bundled file, or undefined for the source's own files. */
function packageRoot(path: string): string | undefined {
  const parts = path.split(sep);
  const index = parts.lastIndexOf('node_modules');

  if (index < 0 || index + 1 >= parts.length) {
    return undefined;
  }

  const length = parts[index + 1]!.startsWith('@') ? index + 3 : index + 2;

  return parts.slice(0, length).join(sep);
}

async function bundledDependency(root: string): Promise<BundledDependency> {
  let metadata: Record<string, unknown>;

  try {
    metadata = JSON.parse(await readFile(join(root, 'package.json'), 'utf8')) as Record<string, unknown>;
  } catch {
    return refuse(`Bundled dependency has no readable package.json: ${root}`);
  }

  const name = typeof metadata.name === 'string' ? metadata.name : refuse(`Bundled dependency has no name: ${root}`);
  const version = typeof metadata.version === 'string' ? metadata.version : refuse(`Bundled dependency ${name} has no version`);

  if (name === hostSdk) {
    refuse('The SDK is provided by the host and is never bundled');
  }

  if (metadata.gypfile === true || (await nativeFile(root))) {
    refuse(`Bundled dependency ${name} ships a native addon`);
  }

  const declared = metadata.license;
  const license =
    typeof declared === 'string'
      ? declared
      : declared && typeof declared === 'object' && typeof (declared as { type?: unknown }).type === 'string'
        ? (declared as { type: string }).type
        : 'UNKNOWN';
  const licenseFiles: BundledDependency['licenseFiles'] = [];

  for (const entry of await readdir(root, { withFileTypes: true })) {
    if (entry.isFile() && licenseFile.test(entry.name)) {
      const bytes = await readFile(join(root, entry.name));

      if (bytes.length > maxLicenseBytes) {
        refuse(`License file of ${name} exceeds its limit`);
      }

      licenseFiles.push({ name: entry.name, text: bytes.toString('utf8') });
    }
  }

  return { name, version, license, licenseFiles };
}

/**
 * Whether the package ships a native addon or its build recipe. Nested `node_modules` are other packages, checked
 * only when their code is bundled; links are not followed.
 */
async function nativeFile(root: string): Promise<boolean> {
  const pending = [root];
  let scanned = 0;

  while (pending.length) {
    const directory = pending.pop()!;

    for (const entry of await readdir(directory, { withFileTypes: true })) {
      if (++scanned > maxScannedEntries) {
        refuse(`Bundled dependency at ${root} has too many files to inspect`);
      }

      const path = join(directory, entry.name);

      if (entry.isDirectory() && entry.name !== 'node_modules' && !(await lstat(path)).isSymbolicLink()) {
        pending.push(path);
      } else if (entry.isFile() && (isNativeAddonPath(entry.name) || entry.name.toLowerCase() === 'binding.gyp')) {
        return true;
      }
    }
  }

  return false;
}
