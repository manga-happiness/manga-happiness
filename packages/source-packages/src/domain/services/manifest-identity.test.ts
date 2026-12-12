import { expect, test } from 'vitest';
import type { SourceManifest } from '@manga-happiness/extractor-sdk';
import { canonicalJson } from './canonical-json.js';
import { manifestIdentity } from './manifest-identity.js';

const manifest: SourceManifest = {
  manifestVersion: 1,
  id: 'test.package',
  name: 'Controlled package',
  language: 'en-us',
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
};

test('canonical JSON sorts object keys at every depth and keeps array order', () => {
  expect(canonicalJson({ b: [2, { d: 1, c: null }], a: 'x' })).toBe('{"a":"x","b":[2,{"c":null,"d":1}]}');
});

test('manifest identity ignores key order', () => {
  const reordered = Object.fromEntries(Object.entries(manifest).reverse()) as SourceManifest;

  expect(manifestIdentity(reordered)).toBe(manifestIdentity(manifest));
  expect(manifestIdentity({ ...manifest, version: '1.0.1' })).not.toBe(manifestIdentity(manifest));
});
