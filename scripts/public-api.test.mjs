import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { differences, publicApi, render, surfaceOf } from './public-api.mjs';

function fixture(files) {
  const directory = mkdtempSync(join(tmpdir(), 'public-api-'));

  mkdirSync(join(directory, 'src'));
  writeFileSync(join(directory, 'package.json'), JSON.stringify({ name: '@test/fixture' }));

  for (const [path, content] of Object.entries(files)) {
    writeFileSync(join(directory, path), content);
  }

  return directory;
}

test('surface lists named and wildcard exports as values or types', (t) => {
  const directory = fixture({
    'src/a.ts': 'export class A {}\nexport interface B { b: string }\nexport const c = 1;\n',
    'src/d.ts': 'export function d() {}\nexport type E = string;\n',
    'src/index.ts': "export { A, c } from './a.js';\nexport type { B } from './a.js';\nexport * from './d.js';\n",
  });

  t.after(() => rmSync(directory, { recursive: true, force: true }));
  assert.deepEqual(surfaceOf(join(directory, 'src/index.ts')), {
    A: 'value',
    B: 'type',
    c: 'value',
    d: 'value',
    E: 'type',
  });
});

test('differences report added, removed and changed names', () => {
  assert.deepEqual(differences({ a: 'value', b: 'type', c: 'type' }, { a: 'value', c: 'value', d: 'type' }), [
    '- b (type)',
    '~ c (type -> value)',
    '+ d (type)',
  ]);
});

test('check reports a divergent surface without rewriting the committed list', (t) => {
  const directory = fixture({
    'src/index.ts': 'export const kept = 1;\nexport const added = 2;\n',
    'public-api.json': render('@test/fixture', { kept: 'value' }),
  });

  t.after(() => rmSync(directory, { recursive: true, force: true }));
  const before = readFileSync(join(directory, 'public-api.json'), 'utf8');
  const report = publicApi([directory], { check: true });

  assert.equal(report.length, 1);
  assert.match(report[0], /\+ added \(value\)/);
  assert.equal(readFileSync(join(directory, 'public-api.json'), 'utf8'), before);
});

test('check reports a missing list and sync writes it', (t) => {
  const directory = fixture({ 'src/index.ts': 'export const only = 1;\n' });

  t.after(() => rmSync(directory, { recursive: true, force: true }));
  assert.match(publicApi([directory], { check: true }).join(), /missing/);
  assert.deepEqual(publicApi([directory], { check: false }), []);
  assert.deepEqual(publicApi([directory], { check: true }), []);
});
