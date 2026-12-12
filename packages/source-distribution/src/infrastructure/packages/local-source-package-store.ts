import { createHash } from 'node:crypto';
import { lstat, mkdir, mkdtemp, readFile, rename, rm, writeFile } from 'node:fs/promises';
import { dirname, relative, resolve, sep } from 'node:path';
import { gunzipSync } from 'node:zlib';
import {
  declaredManifests,
  importPackageFactory,
  manifestIdentity,
  packageDeclarationPath,
  provideHostSdk,
} from '@manga-happiness/source-packages';
import type { PackageFileStore, PackageLimits, PreparedSourcePackage } from '@manga-happiness/source-packages';
import {
  isNativeAddonPath,
  isSourcePackagePath,
  parseSourceManifest,
  parseSourcePackageMetadata,
  SourceError,
  sourceContractSupport,
} from '@manga-happiness/extractor-sdk';
import type { ReceivedSourceOffer, SourceFactory, SourceManifest } from '@manga-happiness/extractor-sdk';

const invalid = (message: string): never => {
  throw new SourceError('INVALID_SOURCE_PACKAGE', message);
};
const hash = (bytes: Uint8Array) => createHash('sha256').update(bytes).digest('hex');

function filesInArchive(compressed: Uint8Array, limits: PackageLimits): Map<string, Uint8Array> {
  let bytes: Buffer;

  try {
    bytes = gunzipSync(compressed, {
      maxOutputLength: limits.maxExpandedBytes ?? 128 * 1024 * 1024,
    });
  } catch {
    return invalid('Package decompression failed or exceeded its limit');
  }

  if (bytes.length % 512 !== 0) {
    invalid('Truncated archive');
  }

  const files = new Map<string, Uint8Array>();
  const paths = new Map<string, boolean>();
  const decoder = new TextDecoder('utf-8', { fatal: true });
  const string = (field: Uint8Array): string => {
    const zero = field.indexOf(0);

    try {
      return decoder.decode(field.subarray(0, zero < 0 ? undefined : zero));
    } catch {
      return invalid('Archive path is not UTF-8');
    }
  };
  const octal = (field: Uint8Array): number => {
    const text = string(field).trim();

    if (!/^[0-7]+$/.test(text)) {
      return invalid('Invalid archive number');
    }

    const number = Number.parseInt(text, 8);

    if (!Number.isSafeInteger(number)) {
      return invalid('Unsafe archive number');
    }

    return number;
  };
  let count = 0;
  let ended = false;

  for (let offset = 0; offset < bytes.length;) {
    const header = bytes.subarray(offset, offset + 512);

    if (header.every((byte) => byte === 0)) {
      if (bytes.length - offset < 1024 || !bytes.subarray(offset).every((byte) => byte === 0)) {
        invalid('Invalid archive terminator');
      }

      ended = true;
      break;
    }

    if (++count > (limits.maxEntries ?? 512)) {
      invalid('Archive has too many entries');
    }

    const checksum = header.reduce((sum, byte, index) => sum + (index >= 148 && index < 156 ? 32 : byte), 0);

    if (checksum !== octal(header.subarray(148, 156)) || string(header.subarray(257, 262)) !== 'ustar') {
      invalid('Invalid archive header');
    }

    const type = header[156];

    if (type !== 48 && type !== 0 && type !== 53) {
      invalid('Archive links and special entries are forbidden');
    }

    const prefix = string(header.subarray(345, 500));
    let name = (prefix ? prefix + '/' : '') + string(header.subarray(0, 100));

    if (type === 53 && name.endsWith('/')) {
      name = name.slice(0, -1);
    }

    if (
      !isSourcePackagePath(name) ||
      name.toLowerCase() === '.archive.tar.gz' ||
      name.split('/').some((segment) => segment.toLowerCase() === 'node_modules')
    ) {
      invalid('Unsafe archive path');
    }

    if (type !== 53 && isNativeAddonPath(name)) {
      invalid('Native addons are forbidden in source packages');
    }

    const key = name.toLowerCase();

    if (paths.has(key)) {
      invalid('Conflicting archive paths');
    }

    for (const [existing, directory] of paths) {
      if ((!directory && key.startsWith(existing + '/')) || (type !== 53 && existing.startsWith(key + '/'))) {
        invalid('Archive file/directory collision');
      }
    }

    const length = octal(header.subarray(124, 136));

    if (length > (limits.maxFileBytes ?? 32 * 1024 * 1024) || (type === 53 && length !== 0)) {
      invalid('Archive file exceeds its limit');
    }

    const end = offset + 512 + length;
    const next = offset + 512 + Math.ceil(length / 512) * 512;

    if (next > bytes.length) {
      invalid('Truncated archive entry');
    }

    paths.set(key, type === 53);

    if (type !== 53) {
      files.set(name, bytes.subarray(offset + 512, end));
    }

    offset = next;
  }

  if (!ended) {
    invalid('Archive terminator is missing');
  }

  return files;
}

/** Finds the offer's manifest in the `sources.json` list of the package declaration. */
function declaredManifest(
  files: Map<string, Uint8Array>,
  packageVersion: number,
  expected: SourceManifest,
  mismatch: string,
): SourceManifest {
  let declaration: unknown;

  try {
    declaration = JSON.parse(
      new TextDecoder('utf-8', { fatal: true }).decode(files.get(packageDeclarationPath(packageVersion)) ?? new Uint8Array()),
    );
  } catch (error) {
    if (error instanceof SourceError) {
      throw error;
    }

    return invalid('Package manifest is missing or invalid');
  }

  const identity = manifestIdentity(expected);
  // Return the package's own declaration.
  const declared = declaredManifests(packageVersion, declaration).find((manifest) => manifestIdentity(manifest) === identity);

  return declared ?? invalid(mismatch);
}

/** Validates all static bytes before writing files or importing any source code. */
export class LocalSourcePackageStore implements PackageFileStore {
  readonly root: string;

  constructor(
    root: string,
    private readonly limits: PackageLimits = {},
  ) {
    this.root = resolve(root);
    provideHostSdk(resolve(this.root, 'packages'));
  }

  /** Offline import uses exactly the same static package validator as distribution HTTP. */
  async prepareBytes(input: ReceivedSourceOffer, bytes: Uint8Array, signal?: AbortSignal): Promise<PreparedSourcePackage> {
    const manifest = parseSourceManifest(input.manifest);
    const artifact = parseSourcePackageMetadata(input.package);

    if (bytes.byteLength !== artifact.bytes || bytes.byteLength > 64 * 1024 * 1024) {
      invalid('Package size differs from offer or exceeds its limit');
    }

    if (hash(bytes) !== artifact.sha256) {
      invalid('Package integrity differs from offer');
    }

    const files = filesInArchive(bytes, this.limits);
    const actual = declaredManifest(files, artifact.packageVersion, manifest, 'Package manifest differs from offer');

    if (!files.has(actual.entrypoint)) {
      invalid('Package entrypoint is missing');
    }

    if (files.has('package.json')) {
      let metadata: Record<string, unknown>;

      try {
        metadata = JSON.parse(new TextDecoder().decode(files.get('package.json'))) as Record<string, unknown>;
      } catch {
        return invalid('Invalid ESM package metadata');
      }

      if (!metadata || metadata.type !== 'module' || metadata.scripts || metadata.dependencies) {
        invalid('Package metadata must declare only ESM without install scripts/dependencies');
      }
    } else if (actual.entrypoint.endsWith('.js')) {
      invalid('A .js entrypoint requires ESM package metadata');
    }

    const directory = resolve(this.root, 'packages', artifact.sha256);

    await mkdir(resolve(this.root, 'packages'), { recursive: true });
    const staging = await mkdtemp(resolve(this.root, '.prepare-'));

    try {
      signal?.throwIfAborted();

      for (const [name, content] of files) {
        const path = resolve(staging, name);

        await mkdir(dirname(path), { recursive: true });
        await writeFile(path, content, { flag: 'wx' });
      }

      await writeFile(resolve(staging, '.archive.tar.gz'), bytes, { flag: 'wx' });
      signal?.throwIfAborted();

      try {
        await rename(staging, directory);
      } catch (error) {
        if (!['EEXIST', 'ENOTEMPTY', 'EPERM'].includes((error as NodeJS.ErrnoException).code ?? '')) {
          throw error;
        }

        if (hash(await readFile(resolve(directory, '.archive.tar.gz'))) !== artifact.sha256) {
          invalid('Stored package integrity differs');
        }

        for (const [name, content] of files) {
          if (hash(await readFile(resolve(directory, name))) !== hash(content)) {
            invalid('Stored package files differ');
          }
        }
      }

      return {
        packageVersion: artifact.packageVersion,
        hash: artifact.sha256,
        directory,
        manifest: actual,
      };
    } finally {
      const owned = relative(this.root, staging);

      if (owned.startsWith('.prepare-') && !owned.includes(sep)) {
        await rm(staging, { recursive: true, force: true });
      }
    }
  }

  async prepareArtifact(offer: ReceivedSourceOffer, archive: string, signal?: AbortSignal): Promise<PreparedSourcePackage> {
    const stat = await lstat(archive);

    if (!stat.isFile() || stat.size !== offer.package.bytes || stat.size > 32 * 1024 * 1024) {
      invalid('Received artifact length differs from offer');
    }

    return this.prepareBytes(offer, await readFile(archive, { signal }), signal);
  }

  async import(prepared: PreparedSourcePackage, revision: string): Promise<SourceFactory> {
    if (!revision || prepared.directory !== resolve(this.root, 'packages', prepared.hash) || !/^[a-f0-9]{64}$/.test(prepared.hash)) {
      invalid('Invalid prepared package reference');
    }

    const stored = await this.restore(prepared.hash, prepared.manifest, prepared.packageVersion);

    return importPackageFactory(stored, revision);
  }

  async restore(digest: string, expected: SourceManifest, packageVersion = 1): Promise<PreparedSourcePackage> {
    if (!sourceContractSupport.packageVersions.includes(packageVersion)) {
      throw new SourceError('INCOMPATIBLE_SOURCE_CONTRACT', 'Unsupported installed package contract', { contract: 'packageVersion' });
    }

    if (!/^[a-f0-9]{64}$/.test(digest)) {
      invalid('Invalid stored package hash');
    }

    const directory = resolve(this.root, 'packages', digest);
    const directoryInfo = await lstat(directory);

    if (!directoryInfo.isDirectory() || directoryInfo.isSymbolicLink()) {
      invalid('Stored package directory is invalid');
    }

    const archive = await readFile(resolve(directory, '.archive.tar.gz'));

    if (hash(archive) !== digest) {
      invalid('Stored archive integrity differs');
    }

    const files = filesInArchive(archive, this.limits);
    const manifest = declaredManifest(files, packageVersion, parseSourceManifest(expected), 'Stored package identity differs');

    if (!files.has(manifest.entrypoint)) {
      invalid('Stored package identity differs');
    }

    for (const [name, content] of files) {
      if (hash(await readFile(resolve(directory, name))) !== hash(content)) {
        invalid('Stored package files differ');
      }
    }

    return { packageVersion, hash: digest, directory, manifest };
  }

  /** The revision owner must first close contexts and release all operation/image leases. */
  async discard(digest: string): Promise<void> {
    if (!/^[a-f0-9]{64}$/.test(digest)) {
      invalid('Invalid package hash');
    }

    const directory = resolve(this.root, 'packages', digest);

    try {
      const entry = await lstat(directory);

      if (!entry.isDirectory() || entry.isSymbolicLink()) {
        invalid('Stored package directory is invalid');
      }
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code === 'ENOENT') {
        return;
      }

      throw error;
    }

    // The target is the exact content-hash child of this store's package root.
    await rm(directory, { recursive: true });
  }
}
