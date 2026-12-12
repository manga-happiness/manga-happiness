import { describe, expect, it } from 'vitest';
import { SourceCatalog } from '@manga-happiness/extractor-sdk';
import { createSource } from './example-source.js';

describe('explicit standalone source catalog', () => {
  it('registers only the supplied factory without source network requests', () => {
    const manifest = createSource().manifest;
    const catalog = new SourceCatalog([{ manifest, factory: createSource }]);

    expect(catalog.list()).toEqual([manifest]);
    expect(catalog.create(manifest.id).manifest).toEqual(manifest);
    expect(new SourceCatalog([]).list()).toEqual([]);
    expect(() => catalog.create('not.installed')).toThrow();
  });
});
