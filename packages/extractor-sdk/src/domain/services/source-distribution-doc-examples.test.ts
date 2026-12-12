import { readFileSync } from 'node:fs';
import { expect, test } from 'vitest';
import { parseSourceManifest } from './source-contracts.js';

const documentation = readFileSync(new URL('../../../README.md', import.meta.url), 'utf8');

function example(name: string): unknown {
  const marker = `<!-- manifest-example: ${name} -->`;
  const start = documentation.indexOf(marker);

  expect(start, `manifest example ${name}`).toBeGreaterThanOrEqual(0);

  const match = /```json\r?\n([\s\S]*?)```/.exec(documentation.slice(start + marker.length));

  expect(match, `manifest example ${name}`).not.toBeNull();

  return JSON.parse(match![1]!);
}

test('the adapted manifest example keeps upstream.sourceId and accepts older IDs', () => {
  const manifest = parseSourceManifest(example('adapted'));

  expect(manifest.upstream?.sourceId).toBe('2253598980094211710');
  expect(manifest.acceptedUpstreamSourceIds).toEqual(['3930085636692943299', '3636158728504296715']);
});

test('the original manifest example accepts IDs without declaring upstream', () => {
  const manifest = parseSourceManifest(example('original'));

  expect(manifest.upstream).toBeUndefined();
  expect(manifest.acceptedUpstreamSourceIds).toEqual(['784276282691018699', '2254206691424219256']);
});
