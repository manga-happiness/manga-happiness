import { readFileSync } from 'node:fs';
import { expect, test } from 'vitest';
import { parseSourceRepositoryIndex, sourceOfferCompatibility } from './source-contracts.js';

test('published distribution fixture preserves textual IDs and version components', () => {
  const fixture = new URL('../../../../../fixtures/distribution/repository-index.json', import.meta.url);
  const index = parseSourceRepositoryIndex(JSON.parse(readFileSync(fixture, 'utf8')));

  expect(index.name).toBe('Distribution fixture');
  expect(index.sources[0]?.manifest.id).toBe('9223372036854775807');
  expect(index.sources[0]?.manifest.version).toBe('9007199254740993.0.0-rc.1+fixture');
  expect(sourceOfferCompatibility(index.sources[0]!)).toEqual({ compatible: true });
});
