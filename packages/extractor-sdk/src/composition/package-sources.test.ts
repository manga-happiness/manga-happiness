import { describe, expect, it } from 'vitest';
import { selectPackageSource } from './package-sources.js';
import { defineSource } from './define-source.js';
import type { SourceManifest } from '../domain/models/source/source-manifest.js';

const manifest = (id: string): SourceManifest => ({
  manifestVersion: 1,
  id,
  name: 'Shared fixture',
  language: id.split('.')[0]!,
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
const english = manifest('en.shared');
const exports = {
  sources: {
    'en.shared': { manifest: english, createSource: defineSource(english, () => ({}) as never) },
  },
};

describe('selectPackageSource', () => {
  it('returns the factory of the requested source', () => {
    const selected = selectPackageSource(exports, english);

    expect(selected.manifest).toEqual(english);
    expect(selected.createSource().manifest.id).toBe('en.shared');
  });

  it('rejects a source the entrypoint does not export', () => {
    expect(() => selectPackageSource(exports, manifest('pt.shared'))).toThrowError(
      expect.objectContaining({ code: 'INVALID_SOURCE_PACKAGE' }),
    );
  });

  it('rejects an exported manifest that differs from the declared one', () => {
    expect(() => selectPackageSource(exports, { ...english, name: 'Other' })).toThrowError(
      expect.objectContaining({ code: 'INVALID_SOURCE_PACKAGE' }),
    );
  });

  it('rejects modules without a sources record', () => {
    expect(() => selectPackageSource({ createSource: () => undefined }, english)).toThrowError(
      expect.objectContaining({ code: 'INVALID_SOURCE_PACKAGE' }),
    );
  });
});
