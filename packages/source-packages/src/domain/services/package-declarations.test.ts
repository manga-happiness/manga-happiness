import { describe, expect, it } from 'vitest';
import type { SourceManifest } from '@manga-happiness/extractor-sdk';
import { declaredManifests, declaresManifest, packageDeclarationPath } from './package-declarations.js';

const manifest = (id: string): SourceManifest => ({
  manifestVersion: 1,
  id,
  name: 'Fixture',
  language: 'en',
  version: '1.0.0',
  entrypoint: 'index.mjs',
  capabilities: {
    popular: false,
    latestUpdates: false,
    filters: false,
    dynamicFilters: false,
    preferences: false,
    browserVerification: false,
    imageUrlResolution: false,
  },
});

describe('package declarations', () => {
  it('names the declarative file of the supported package contract', () => {
    expect(packageDeclarationPath(1)).toBe('sources.json');
    expect(() => packageDeclarationPath(2)).toThrowError(expect.objectContaining({ code: 'INCOMPATIBLE_SOURCE_CONTRACT' }));
  });

  it('finds an installation manifest among the sources of a shared package', () => {
    const declaration = { sources: [manifest('en.shared'), manifest('pt.shared')] };

    expect(declaredManifests(1, declaration).map((entry) => entry.id)).toEqual(['en.shared', 'pt.shared']);
    expect(declaresManifest(1, declaration, manifest('pt.shared'))).toBe(true);
    expect(declaresManifest(1, declaration, manifest('fr.shared'))).toBe(false);
  });

  it('reads a package with a single source through the same list', () => {
    expect(declaresManifest(1, { sources: [manifest('pt.single')] }, manifest('pt.single'))).toBe(true);
    expect(declaresManifest(1, { sources: [manifest('pt.single')] }, manifest('pt.other'))).toBe(false);
    expect(() => declaredManifests(1, manifest('pt.single'))).toThrowError(expect.objectContaining({ code: 'INVALID_SOURCE_PACKAGE' }));
  });
});
