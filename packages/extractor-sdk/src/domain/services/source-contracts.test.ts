import { describe, expect, it } from 'vitest';
import {
  compareSourceVersions,
  isNativeAddonPath,
  isSourcePackagePath,
  isSourceVersion,
  parseSourceManifest,
  parseSourcePackage,
  parseSourcePackageDeclaration,
  parseSourceRepositoryIndex,
  sameSourceManifest,
  sourceOfferCompatibility,
} from './source-contracts.js';
import { parseChapter, serializeChapter } from './chapter-references.js';
import type { SourceManifest } from '../models/source/source-manifest.js';

const manifest: SourceManifest = {
  manifestVersion: 1,
  id: '18446744073709551615',
  name: 'Controlled source',
  language: 'pt-br',
  version: '2.3.4-rc.1+build.7',
  entrypoint: 'dist/index.mjs',
  capabilities: {
    popular: true,
    latestUpdates: false,
    filters: false,
    dynamicFilters: false,
    preferences: false,
    browserVerification: false,
    imageUrlResolution: false,
  },
  upstream: {
    repository: 'https://example.test/upstream',
    revision: 'pinned-revision',
    path: 'pt/controlled',
    sourceId: '18446744073709551615',
    license: 'Apache-2.0',
  },
};
const artifact = {
  packageVersion: 1,
  url: 'https://example.test/controlled/2.3.4/source.tar.gz',
  bytes: 2048,
  sha256: 'a'.repeat(64),
};
const index = {
  indexVersion: 1,
  name: 'Controlled source repository',
  sources: [{ manifest, package: artifact }],
};

describe('upstream identity manifest capability', () => {
  it('keeps omission and preserves either declared mode on manifest version 1', () => {
    expect(parseSourceManifest(manifest).capabilities.upstreamIdentity).toBeUndefined();

    for (const mode of ['offline', 'online'] as const) {
      const withIdentity = { ...manifest, capabilities: { ...manifest.capabilities, upstreamIdentity: mode } };

      expect(parseSourceManifest(withIdentity)).toEqual(withIdentity);
      expect(sourceOfferCompatibility({ manifest: withIdentity, package: artifact })).toEqual({ compatible: true });
    }
  });

  it.each(['cached', true, null, ['offline']])('rejects the invalid mode %j', (upstreamIdentity) => {
    expect(() => parseSourceManifest({ ...manifest, capabilities: { ...manifest.capabilities, upstreamIdentity } })).toThrowError(
      expect.objectContaining({ code: 'INVALID_SOURCE_MANIFEST' }),
    );
  });
});

describe('accepted upstream source IDs', () => {
  const original: SourceManifest = { ...manifest, upstream: undefined };

  delete original.upstream;

  it('accepts them on an adaptation and keeps upstream.sourceId as declared', () => {
    const adapted = {
      ...manifest,
      upstream: { ...manifest.upstream!, sourceId: '3930085636692943299' },
      acceptedUpstreamSourceIds: ['3636158728504296715', '-9223372036854775808', '9223372036854775807', '0'],
    };

    expect(parseSourceManifest(adapted)).toEqual(adapted);
  });

  it('accepts them on an original source without making it an adaptation', () => {
    const accepting = { ...original, acceptedUpstreamSourceIds: ['784276282691018699', '2254206691424219256'] };
    const parsed = parseSourceManifest(accepting);

    expect(parsed).toEqual(accepting);
    expect(parsed.upstream).toBeUndefined();
    expect(parseSourcePackageDeclaration({ sources: [accepting] }).sources[0]).toEqual(accepting);
  });

  it('takes part in manifest comparison', () => {
    const accepting = { ...original, acceptedUpstreamSourceIds: ['784276282691018699'] };

    expect(sameSourceManifest(accepting, { ...accepting })).toBe(true);
    expect(sameSourceManifest(accepting, original)).toBe(false);
    expect(sameSourceManifest(accepting, { ...original, acceptedUpstreamSourceIds: ['2254206691424219256'] })).toBe(false);
  });

  it.each([
    ['an empty list', []],
    ['a repeated ID', ['784276282691018699', '784276282691018699']],
    ['the primary ID', ['18446744073709551615']],
    ['non-numeric text', ['tao-sect']],
    ['a leading zero', ['0784276282691018699']],
    ['a plus sign', ['+784276282691018699']],
    ['negative zero', ['-0']],
    ['a value above 64 bits', ['9223372036854775808']],
    ['a value below 64 bits', ['-9223372036854775809']],
    ['a number', [7]],
    ['more than 16 IDs', Array.from({ length: 17 }, (_, index) => String(index + 1))],
    ['a non-array', '784276282691018699'],
  ])('rejects %s', (_, acceptedUpstreamSourceIds) => {
    const invalid = { ...manifest, acceptedUpstreamSourceIds };

    expect(() => parseSourceManifest(invalid)).toThrowError(expect.objectContaining({ code: 'INVALID_SOURCE_MANIFEST' }));
    expect(() => parseSourcePackageDeclaration({ sources: [invalid] })).toThrowError(
      expect.objectContaining({ code: 'INVALID_SOURCE_MANIFEST' }),
    );
  });

  it('accepts exactly 16 IDs', () => {
    const accepting = { ...original, acceptedUpstreamSourceIds: Array.from({ length: 16 }, (_, index) => String(index + 1)) };

    expect(parseSourceManifest(accepting)).toEqual(accepting);
  });
});

describe('independent distribution contracts', () => {
  it('round-trips JSON while preserving source/upstream/chapter 64-bit IDs as text', () => {
    const parsed = parseSourceRepositoryIndex(JSON.parse(JSON.stringify(index)));

    expect(parsed).toEqual(index);
    expect(parsed.sources[0]!.manifest.id).toBe('18446744073709551615');
    expect(parsed.sources[0]!.manifest.upstream!.sourceId).toBe('18446744073709551615');
    const chapter = {
      sourceId: manifest.id,
      id: '18446744073709551615',
      mangaId: '18446744073709551614',
      name: 'Chapter',
      url: 'https://example.test/chapter',
      metadata: { opaque: { id: '18446744073709551615' } },
    };

    expect(parseChapter(serializeChapter(chapter))).toEqual(chapter);
    parsed.sources[0]!.manifest.name = 'Changed';
    expect(manifest.name).toBe('Controlled source');
  });
  it('decides compatibility only by manifestVersion when a manifest declares the removed sdkApiVersion', () => {
    for (const sdkApiVersion of [1, 2, null]) {
      const declared = { ...manifest, sdkApiVersion };

      expect(() => parseSourceManifest(declared)).not.toThrow();
      expect(sourceOfferCompatibility({ manifest: parseSourceManifest(declared), package: artifact })).toEqual({
        compatible: true,
      });
    }
  });
  it.each(['indexVersion', 'packageVersion', 'manifestVersion'])(
    'rejects unsupported %s before execution while preserving incompatible offer metadata',
    (contract) => {
      const input = structuredClone(index);

      if (contract === 'indexVersion') {
        input.indexVersion = 2;
      } else if (contract === 'packageVersion') {
        input.sources[0]!.package.packageVersion = 3;
      } else {
        input.sources[0]!.manifest.manifestVersion = 2;
      }

      const validate = () =>
        contract === 'indexVersion'
          ? parseSourceRepositoryIndex(input)
          : contract === 'packageVersion'
            ? parseSourcePackage(input.sources[0]!.package)
            : parseSourceManifest(input.sources[0]!.manifest);

      expect(validate).toThrowError(expect.objectContaining({ code: 'INCOMPATIBLE_SOURCE_CONTRACT', details: { contract } }));

      if (contract !== 'indexVersion') {
        expect(sourceOfferCompatibility(parseSourceRepositoryIndex(input).sources[0]!)).toEqual({
          compatible: false,
          errorCode: 'INCOMPATIBLE_SOURCE_CONTRACT',
          contract,
        });
      }
    },
  );
  it('orders SemVer without precision loss and ignores build metadata', () => {
    const ordered = [
      '1.0.0-alpha',
      '1.0.0-alpha.1',
      '1.0.0-alpha.beta',
      '1.0.0-beta',
      '1.0.0-beta.2',
      '1.0.0-beta.11',
      '1.0.0-rc.1',
      '1.0.0',
      '1.0.1',
      '2.0.0',
      '9007199254740992.0.0',
      '9007199254740993.0.0',
    ];

    for (let i = 1; i < ordered.length; i++) {
      expect(compareSourceVersions(ordered[i - 1]!, ordered[i]!)).toBe(-1);
      expect(compareSourceVersions(ordered[i]!, ordered[i - 1]!)).toBe(1);
    }

    expect(compareSourceVersions('1.0.0+build.1', '1.0.0+other.2')).toBe(0);
    expect(() => compareSourceVersions('01.0.0', '1.0.0')).toThrow();
  });
  it.each(['1', '1.2', 'v1.2.3', '01.2.3', '1.2.3-01', '1.2.3-', '1.2.3+', '^1.2.3', '', 1])(
    'rejects invalid source SemVer %s',
    (version) => {
      expect(isSourceVersion(version)).toBe(false);
      expect(() => parseSourceManifest({ ...manifest, version })).toThrowError(
        expect.objectContaining({ code: 'INVALID_SOURCE_MANIFEST' }),
      );
    },
  );
  it.each(['0.0.0', '1.2.3', '1.2.3-alpha.0', '1.2.3-0A', '1.2.3+01'])('accepts SemVer %s', (version) => {
    expect(isSourceVersion(version)).toBe(true);
  });
  it.each([
    '../entry.mjs',
    '/entry.mjs',
    'C:/entry.mjs',
    'dir\\entry.mjs',
    'a/../entry.js',
    'a//entry.js',
    '%2e%2e/entry.js',
    'entry.js:stream',
  ])('rejects nonportable entry %s', (entrypoint) => {
    expect(isSourcePackagePath(entrypoint)).toBe(false);
    expect(() => parseSourceManifest({ ...manifest, entrypoint })).toThrow();
  });
  it('rejects malformed identities capabilities provenance hashes URLs and conflicting offers', () => {
    for (const patch of [
      { id: 18446744073709551615n },
      { id: 'unknown' },
      { id: '' },
      { capabilities: {} },
      { upstream: { ...manifest.upstream, sourceId: 123 } },
    ]) {
      expect(() => parseSourceManifest({ ...manifest, ...patch })).toThrow();
    }

    for (const patch of [
      { bytes: 0 },
      { bytes: Number.MAX_SAFE_INTEGER + 1 },
      { sha256: 'bad' },
      { url: 'https://user:secret@example.test/package' },
      { url: 'file:///package' },
    ]) {
      expect(() => parseSourcePackage({ ...artifact, ...patch })).toThrow();
    }

    expect(() => parseSourceRepositoryIndex({ ...index, sources: [...index.sources, ...index.sources] })).toThrowError(
      expect.objectContaining({ code: 'INVALID_SOURCE_INDEX' }),
    );
    expect(
      parseSourceRepositoryIndex({
        indexVersion: 1,
        name: 'Controlled source repository',
        sources: [],
      }),
    ).toEqual({
      indexVersion: 1,
      name: 'Controlled source repository',
      sources: [],
    });
  });
});

it('requires an explicit bounded repository name and trims it', () => {
  for (const name of [undefined, '', '   ', 7, 'a'.repeat(161), 'bad\nname']) {
    expect(() => parseSourceRepositoryIndex({ indexVersion: 1, name, sources: [] })).toThrowError(
      expect.objectContaining({ code: 'INVALID_SOURCE_INDEX' }),
    );
  }

  expect(parseSourceRepositoryIndex({ indexVersion: 1, name: '  Peer sources  ', sources: [] }).name).toBe('Peer sources');
});

it('preserves optional NSFW metadata and rejects invalid classifications', () => {
  expect(parseSourceManifest(manifest).nsfw).toBeUndefined();
  expect(parseSourceManifest({ ...manifest, nsfw: true }).nsfw).toBe(true);
  expect(() => parseSourceManifest({ ...manifest, nsfw: 'true' })).toThrow();
});

it.each(['addon.node', 'build/Release/binding.NODE', 'lib/deep/x.node'])('recognizes the native addon %s', (path) => {
  expect(isNativeAddonPath(path)).toBe(true);
});

it.each(['index.mjs', 'node', 'node/index.js', 'lib/node.js', 'notes.nodes'])('does not treat %s as a native addon', (path) => {
  expect(isNativeAddonPath(path)).toBe(false);
});
