import type { SourceOffer } from '../models/distribution/source-offer.js';
import type { SourceCompatibility } from '../models/distribution/source-compatibility.js';
import { sourceContractSupport } from '../models/distribution/source-contract-support.js';
import { SourceError } from '../models/source/source-error.js';
import type { ContractParseOptions } from '../models/distribution/contract-parse-options.js';
import type { SourceCapabilities } from '../models/source/source-capabilities.js';
import type { SourceManifest } from '../models/source/source-manifest.js';
import { assertJson } from './json-values.js';
import type { SourcePackage } from '../models/distribution/source-package.js';
import type { SourcePackageMetadata } from '../models/distribution/source-package-metadata.js';
import type { SourceRepositoryIndex } from '../models/distribution/source-repository-index.js';
import type { SourcePackageDeclaration } from '../models/distribution/source-package-declaration.js';

type Document = Record<string, unknown>;

type InvalidCode = 'INVALID_SOURCE_MANIFEST' | 'INVALID_SOURCE_PACKAGE' | 'INVALID_SOURCE_INDEX';

export function sourceOfferCompatibility(offer: SourceOffer): SourceCompatibility {
  if (!sourceContractSupport.manifestVersions.includes(offer.manifest.manifestVersion)) {
    return incompatible('manifestVersion');
  }

  if (!sourceContractSupport.packageVersions.includes(offer.package.packageVersion)) {
    return incompatible('packageVersion');
  }

  return { compatible: true };
}

function incompatible(contract: string): SourceCompatibility {
  return { compatible: false, errorCode: 'INCOMPATIBLE_SOURCE_CONTRACT', contract };
}

function object(value: unknown, code: InvalidCode): Document {
  if (!value || typeof value !== 'object' || Array.isArray(value)) {
    throw new SourceError(code, 'Expected a JSON object');
  }

  return value as Document;
}

function text(value: unknown, code: InvalidCode): string {
  if (typeof value !== 'string' || !value.trim() || value.length > 8192) {
    throw new SourceError(code, 'Expected nonempty bounded text');
  }

  return value;
}

function contractVersion(value: unknown, supported: readonly number[], contract: string, checkCompatibility = true): number {
  if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 1 || (checkCompatibility && !supported.includes(value))) {
    throw new SourceError('INCOMPATIBLE_SOURCE_CONTRACT', 'Unsupported source contract', {
      contract,
    });
  }

  return value;
}

/** Strict SemVer 2.0.0, without coercion or version ranges. */
export function isSourceVersion(value: unknown): value is string {
  if (typeof value !== 'string' || value.length > 8192) {
    return false;
  }

  const numeric = '(?:0|[1-9][0-9]*)';
  const prerelease = '(?:0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*)';

  return new RegExp(
    `^${numeric}\\.${numeric}\\.${numeric}(?:-${prerelease}(?:\\.${prerelease})*)?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?$`,
  ).test(value);
}

export function isSourcePackagePath(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    value.length > 0 &&
    value.length <= 512 &&
    value
      .split('/')
      .every(
        (part) =>
          /^[A-Za-z0-9_@.-]+$/.test(part) &&
          part !== '.' &&
          part !== '..' &&
          !part.endsWith('.') &&
          !/^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\.|$)/i.test(part),
      )
  );
}

/**
 * Whether a package path is a native Node addon. Source packages carry only JavaScript: an addon would run
 * machine code outside the SDK contract, so every static package validation refuses it before any loading.
 */
export function isNativeAddonPath(value: string): boolean {
  return /\.node$/i.test(value.split('/').at(-1) ?? '');
}

export function parseSourceManifest(input: unknown, options: ContractParseOptions = {}): SourceManifest {
  const code = 'INVALID_SOURCE_MANIFEST';

  try {
    assertJson(input);
  } catch {
    throw new SourceError(code, 'Manifest must contain JSON values');
  }

  const value = object(input, code);

  contractVersion(value.manifestVersion, sourceContractSupport.manifestVersions, 'manifestVersion', options.checkCompatibility ?? true);

  const id = text(value.id, code);

  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$/.test(id) || id === 'unknown') {
    throw new SourceError(code, 'Source ID must be stable text and cannot be reserved');
  }

  text(value.name, code);
  text(value.language, code);

  if (value.nsfw !== undefined && typeof value.nsfw !== 'boolean') {
    throw new SourceError(code, 'NSFW must be a boolean when declared');
  }

  if (!isSourceVersion(value.version)) {
    throw new SourceError(code, 'Invalid source SemVer');
  }

  const minimumSdk = value.minimumSdk;

  if (
    minimumSdk !== undefined &&
    (!isSourceVersion(minimumSdk) || minimumSdk.trim() !== minimumSdk || minimumSdk.split('+', 1)[0]!.includes('-'))
  ) {
    throw new SourceError(code, 'Minimum SDK must be a SemVer without a pre-release');
  }

  if (!isSourcePackagePath(value.entrypoint) || !/\.(?:mjs|js)$/.test(value.entrypoint)) {
    throw new SourceError(code, 'Entrypoint must be a relative compiled ESM path');
  }

  const capabilities = object(value.capabilities, code);

  for (const key of [
    'popular',
    'latestUpdates',
    'filters',
    'dynamicFilters',
    'preferences',
    'browserVerification',
    'imageUrlResolution',
  ] satisfies Array<keyof SourceCapabilities>) {
    if (typeof capabilities[key] !== 'boolean') {
      throw new SourceError(code, 'Capabilities must be explicit booleans');
    }
  }

  if ('upstreamIdentity' in capabilities && capabilities.upstreamIdentity !== 'offline' && capabilities.upstreamIdentity !== 'online') {
    throw new SourceError(code, 'Invalid upstreamIdentity mode');
  }

  if ('browserAutomation' in capabilities) {
    if (typeof capabilities.browserAutomation !== 'boolean') {
      throw new SourceError(code, 'browserAutomation must be a boolean when declared');
    }

    // Hosts before SDK 1.2.0 cannot run automatic browser tasks; the minimum blocks installing there.
    if (
      capabilities.browserAutomation &&
      (typeof minimumSdk !== 'string' || compareSourceVersions(minimumSdk, BROWSER_AUTOMATION_SDK) < 0)
    ) {
      throw new SourceError(code, `browserAutomation requires a minimumSdk of at least ${BROWSER_AUTOMATION_SDK}`);
    }
  }

  if (value.upstream !== undefined) {
    const upstream = object(value.upstream, code);

    for (const field of ['repository', 'revision', 'path', 'license']) {
      text(upstream[field], code);
    }

    if (upstream.sourceId !== undefined) {
      text(upstream.sourceId, code);
    }
  }

  if (value.acceptedUpstreamSourceIds !== undefined) {
    assertAcceptedUpstreamSourceIds(value.acceptedUpstreamSourceIds, (value.upstream as Document | undefined)?.sourceId);
  }

  return structuredClone(value) as unknown as SourceManifest;
}

/** First SDK version whose hosts run automatic browser tasks (`browserAutomation`). */
export const BROWSER_AUTOMATION_SDK = '1.2.0';
const MAX_ACCEPTED_UPSTREAM_SOURCE_IDS = 16;
const SIGNED_64_BIT_DECIMAL = /^(0|-?[1-9][0-9]{0,18})$/;
const SIGNED_64_BIT_MIN = -(2n ** 63n);
const SIGNED_64_BIT_MAX = 2n ** 63n - 1n;

/** Whether a text is the canonical decimal of a signed 64-bit integer: no leading zeros and no plus sign. */
function isUpstreamSourceIdText(value: unknown): value is string {
  if (typeof value !== 'string' || !SIGNED_64_BIT_DECIMAL.test(value)) {
    return false;
  }

  const number = BigInt(value);

  return number >= SIGNED_64_BIT_MIN && number <= SIGNED_64_BIT_MAX;
}

function assertAcceptedUpstreamSourceIds(value: unknown, primary: unknown): void {
  const code = 'INVALID_SOURCE_MANIFEST';

  if (!Array.isArray(value) || value.length < 1 || value.length > MAX_ACCEPTED_UPSTREAM_SOURCE_IDS) {
    throw new SourceError(code, 'Accepted upstream source IDs must list between 1 and 16 IDs');
  }

  if (!value.every(isUpstreamSourceIdText)) {
    throw new SourceError(code, 'Accepted upstream source IDs must be signed 64-bit decimal text');
  }

  if (new Set(value).size !== value.length || (typeof primary === 'string' && value.includes(primary))) {
    throw new SourceError(code, 'Accepted upstream source IDs must be unique and differ from upstream.sourceId');
  }
}

export function parseSourcePackage(input: unknown, options: ContractParseOptions = {}): SourcePackage {
  const code = 'INVALID_SOURCE_PACKAGE';
  const value = object(input, code);
  const metadata = parseSourcePackageMetadata(value, options);
  let url: URL;

  try {
    url = new URL(text(value.url, code));
  } catch {
    throw new SourceError(code, 'Invalid package URL');
  }

  if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password || url.hash) {
    throw new SourceError(code, 'Package URL must use HTTP(S) without credentials or fragments');
  }

  return {
    packageVersion: metadata.packageVersion,
    url: url.href,
    bytes: metadata.bytes,
    sha256: metadata.sha256,
  };
}

export function parseSourcePackageMetadata(input: unknown, options: ContractParseOptions = {}): SourcePackageMetadata {
  const code = 'INVALID_SOURCE_PACKAGE';
  const value = object(input, code);
  const packageVersion = contractVersion(
    value.packageVersion,
    sourceContractSupport.packageVersions,
    'packageVersion',
    options.checkCompatibility ?? true,
  );

  if (!Number.isSafeInteger(value.bytes) || (value.bytes as number) <= 0) {
    throw new SourceError(code, 'Package size must be a positive safe integer');
  }

  if (typeof value.sha256 !== 'string' || !/^[0-9a-f]{64}$/.test(value.sha256)) {
    throw new SourceError(code, 'Package must declare a lowercase SHA-256');
  }

  return { packageVersion, bytes: value.bytes as number, sha256: value.sha256 };
}

export function parseSourceRepositoryIndex(input: unknown): SourceRepositoryIndex {
  const code = 'INVALID_SOURCE_INDEX';
  const value = object(input, code);

  contractVersion(value.indexVersion, sourceContractSupport.indexVersions, 'indexVersion');

  if (typeof value.name !== 'string' || !value.name.trim() || value.name.length > 160 || /[\r\n]/.test(value.name)) {
    throw new SourceError(code, 'Repository name must be a nonempty string of at most 160 characters');
  }

  if (!Array.isArray(value.sources) || value.sources.length > 10_000) {
    throw new SourceError(code, 'Index sources must be a bounded array');
  }

  const ids = new Set<string>();
  const sources = value.sources.map((input) => {
    const offer = object(input, code);
    const manifest = parseSourceManifest(offer.manifest, { checkCompatibility: false });

    if (ids.has(manifest.id)) {
      throw new SourceError(code, 'Conflicting offers for a source ID');
    }

    ids.add(manifest.id);

    return { manifest, package: parseSourcePackage(offer.package, { checkCompatibility: false }) };
  });

  assertSharedPackagesAgree(sources);

  return { indexVersion: value.indexVersion as number, name: value.name.trim(), sources };
}

/**
 * Offers of one multi-source package point at the same archive, so every offer that shares its URL or
 * hash must declare the same archive and the same source version and entrypoint.
 */
function assertSharedPackagesAgree(sources: SourceOffer[]): void {
  const byUrl = new Map<string, SourceOffer>();
  const byHash = new Map<string, SourceOffer>();

  for (const offer of sources) {
    for (const [groups, key] of [
      [byUrl, offer.package.url],
      [byHash, offer.package.sha256],
    ] as const) {
      const first = groups.get(key);

      if (!first) {
        groups.set(key, offer);
        continue;
      }

      if (
        first.package.packageVersion !== offer.package.packageVersion ||
        first.package.url !== offer.package.url ||
        first.package.sha256 !== offer.package.sha256 ||
        first.package.bytes !== offer.package.bytes ||
        first.manifest.version !== offer.manifest.version ||
        first.manifest.entrypoint !== offer.manifest.entrypoint
      ) {
        throw new SourceError('INVALID_SOURCE_INDEX', 'Offers sharing a package must declare the same multi-source archive');
      }
    }
  }
}

/** Parses the `sources.json` of a package: 1–256 manifests with unique IDs, one version and one entrypoint. */
export function parseSourcePackageDeclaration(input: unknown, options: ContractParseOptions = {}): SourcePackageDeclaration {
  const code = 'INVALID_SOURCE_PACKAGE';

  try {
    assertJson(input);
  } catch {
    throw new SourceError(code, 'Package declaration must contain JSON values');
  }

  const value = object(input, code);

  if (!Array.isArray(value.sources) || value.sources.length < 1 || value.sources.length > 256) {
    throw new SourceError(code, 'Package declaration must list between 1 and 256 sources');
  }

  const sources = value.sources.map((manifest) => parseSourceManifest(manifest, options));
  const [first] = sources;

  if (new Set(sources.map((manifest) => manifest.id)).size !== sources.length) {
    throw new SourceError(code, 'Package declaration repeats a source ID');
  }

  if (sources.some((manifest) => manifest.version !== first!.version || manifest.entrypoint !== first!.entrypoint)) {
    throw new SourceError(code, 'Sources of one package must share version and entrypoint');
  }

  return { sources };
}

/** Compares manifests as published contracts, ignoring the order of object keys. */
export function sameSourceManifest(left: SourceManifest, right: SourceManifest): boolean {
  const canonical = (value: unknown): unknown => {
    if (Array.isArray(value)) {
      return value.map(canonical);
    }

    if (value && typeof value === 'object') {
      return Object.fromEntries(
        Object.entries(value)
          .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))
          .map(([key, entry]) => [key, canonical(entry)]),
      );
    }

    return value;
  };
  const identity = (manifest: SourceManifest) => JSON.stringify(canonical(manifest));

  return identity(left) === identity(right);
}

/** SemVer precedence stays in TypeScript and never coerces large components to Number. */
export function compareSourceVersions(left: string, right: string): -1 | 0 | 1 {
  const split = (input: string) => {
    if (!isSourceVersion(input)) {
      throw new SourceError('INVALID_SOURCE_MANIFEST', 'Invalid source SemVer');
    }

    const value = input.split('+')[0]!;
    const separator = value.indexOf('-');

    return {
      core: (separator < 0 ? value : value.slice(0, separator)).split('.').map(BigInt),
      prerelease: separator < 0 ? [] : value.slice(separator + 1).split('.'),
    };
  };
  const a = split(left);
  const b = split(right);

  for (let index = 0; index < 3; index++) {
    if (a.core[index] !== b.core[index]) {
      return a.core[index]! < b.core[index]! ? -1 : 1;
    }
  }

  if (!a.prerelease.length || !b.prerelease.length) {
    return a.prerelease.length === b.prerelease.length ? 0 : a.prerelease.length ? -1 : 1;
  }

  for (let index = 0; index < Math.max(a.prerelease.length, b.prerelease.length); index++) {
    const x = a.prerelease[index];
    const y = b.prerelease[index];

    if (x === y) {
      continue;
    }

    if (x === undefined || y === undefined) {
      return x === undefined ? -1 : 1;
    }

    const xn = /^\d+$/.test(x);
    const yn = /^\d+$/.test(y);

    if (xn && yn) {
      return BigInt(x) < BigInt(y) ? -1 : 1;
    }

    if (xn !== yn) {
      return xn ? -1 : 1;
    }

    return x < y ? -1 : 1;
  }

  return 0;
}
