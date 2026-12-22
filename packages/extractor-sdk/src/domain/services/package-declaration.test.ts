import { describe, expect, it } from 'vitest';
import {
  parseSourcePackageDeclaration,
  parseSourceRepositoryIndex,
  sameSourceManifest,
  sourceOfferCompatibility,
} from './source-contracts.js';
import type { SourceManifest } from '../models/source/source-manifest.js';

const variant = (id: string, language: string): SourceManifest => ({
  manifestVersion: 1,
  id,
  name: 'Shared fixture',
  language,
  version: '1.0.0',
  entrypoint: 'index.mjs',
  capabilities: {
    popular: true,
    latestUpdates: false,
    filters: false,
    dynamicFilters: false,
    preferences: false,
    browserVerification: false,
    imageUrlResolution: false,
  },
});
const english = variant('en.shared', 'en');
const portuguese = variant('pt.shared', 'pt-BR');
const shared = {
  packageVersion: 1,
  url: 'https://example.test/releases/all.shared/1.0.0/source.tar.gz',
  bytes: 4096,
  sha256: 'b'.repeat(64),
};
const single = {
  packageVersion: 1,
  url: 'https://example.test/releases/pt.single/1.0.0/source.tar.gz',
  bytes: 2048,
  sha256: 'c'.repeat(64),
};
const index = (sources: unknown[]) => ({ indexVersion: 1, name: 'Shared repository', sources });

describe('package declarations', () => {
  it('reads every source of a package without running code', () => {
    expect(parseSourcePackageDeclaration({ sources: [english, portuguese] })).toEqual({ sources: [english, portuguese] });
  });

  it('preserves the optional minimum SDK and compares it as part of the manifest identity', () => {
    const manifest = { ...english, minimumSdk: '1.2.0+build-info' };

    expect(parseSourcePackageDeclaration({ sources: [manifest] }).sources).toEqual([manifest]);
    expect(sameSourceManifest(manifest, english)).toBe(false);
  });

  it.each([null, 1, '1.2', '01.2.0', '1.2.0-edge.42', '1.2.0\n'])('rejects %j as a minimum SDK version', (minimumSdk) => {
    expect(() => parseSourcePackageDeclaration({ sources: [{ ...english, minimumSdk }] })).toThrowError(
      expect.objectContaining({ code: 'INVALID_SOURCE_MANIFEST' }),
    );
  });

  it('requires a minimum SDK of at least 1.2.0 with browser automation', () => {
    const automated = { ...english, capabilities: { ...english.capabilities, browserAutomation: true } };

    for (const minimumSdk of [undefined, '1.1.0', '1.1.9']) {
      const manifest = minimumSdk === undefined ? automated : { ...automated, minimumSdk };

      expect(() => parseSourcePackageDeclaration({ sources: [manifest] })).toThrowError(
        expect.objectContaining({ code: 'INVALID_SOURCE_MANIFEST' }),
      );
    }

    for (const minimumSdk of ['1.2.0', '1.3.0', '2.0.0+build']) {
      expect(parseSourcePackageDeclaration({ sources: [{ ...automated, minimumSdk }] }).sources[0]?.capabilities.browserAutomation).toBe(
        true,
      );
    }

    const declined = { ...english, capabilities: { ...english.capabilities, browserAutomation: false } };

    expect(parseSourcePackageDeclaration({ sources: [declined] }).sources).toEqual([declined]);
    expect(() =>
      parseSourcePackageDeclaration({ sources: [{ ...english, capabilities: { ...english.capabilities, browserAutomation: 'yes' } }] }),
    ).toThrowError(expect.objectContaining({ code: 'INVALID_SOURCE_MANIFEST' }));
  });

  it.each([
    ['an empty list', { sources: [] }],
    ['a repeated ID', { sources: [english, english] }],
    ['mixed versions', { sources: [english, { ...portuguese, version: '1.0.1' }] }],
    ['mixed entrypoints', { sources: [english, { ...portuguese, entrypoint: 'other.mjs' }] }],
    ['a missing list', {}],
  ])('rejects %s as an invalid package', (_, input) => {
    expect(() => parseSourcePackageDeclaration(input)).toThrowError(expect.objectContaining({ code: 'INVALID_SOURCE_PACKAGE' }));
  });

  it('compares manifests as contracts, ignoring key order', () => {
    const reordered = Object.fromEntries(Object.entries(english).reverse()) as unknown as SourceManifest;

    expect(sameSourceManifest(reordered, english)).toBe(true);
    expect(sameSourceManifest(english, portuguese)).toBe(false);
  });
});

describe('offers sharing a package', () => {
  it('accepts one offer per source of a shared package alongside single-source packages', () => {
    const parsed = parseSourceRepositoryIndex(
      index([
        { manifest: english, package: shared },
        { manifest: portuguese, package: shared },
        { manifest: variant('pt.single', 'pt-BR'), package: single },
      ]),
    );

    expect(parsed.sources.map((offer) => offer.manifest.id)).toEqual(['en.shared', 'pt.shared', 'pt.single']);
    expect(parsed.sources.every((offer) => sourceOfferCompatibility(offer).compatible)).toBe(true);
  });

  it.each([
    ['size', { ...shared, bytes: 1 }],
    ['hash', { ...shared, sha256: 'd'.repeat(64) }],
    ['URL', { ...shared, url: 'https://example.test/elsewhere.tar.gz' }],
    ['package version', { ...shared, packageVersion: 3 }],
  ])('rejects offers that share a package but disagree on its %s', (_, other) => {
    expect(() =>
      parseSourceRepositoryIndex(
        index([
          { manifest: english, package: shared },
          { manifest: portuguese, package: other },
        ]),
      ),
    ).toThrowError(expect.objectContaining({ code: 'INVALID_SOURCE_INDEX' }));
  });

  it('rejects shared offers that disagree on the source version', () => {
    expect(() =>
      parseSourceRepositoryIndex(
        index([
          { manifest: english, package: shared },
          { manifest: { ...portuguese, version: '1.0.1' }, package: shared },
        ]),
      ),
    ).toThrowError(expect.objectContaining({ code: 'INVALID_SOURCE_INDEX' }));
  });

  it('lets offers share any package that agrees on version and entrypoint', () => {
    const parsed = parseSourceRepositoryIndex(
      index([
        { manifest: english, package: single },
        { manifest: portuguese, package: single },
      ]),
    );

    expect(parsed.sources.map((offer) => offer.manifest.id)).toEqual(['en.shared', 'pt.shared']);
  });
});
