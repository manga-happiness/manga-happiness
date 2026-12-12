import assert from 'node:assert/strict';
import { test } from 'node:test';
import { ESLint } from 'eslint';
import { missingTranslationKeys, validateCatalogs } from './localization.mjs';

test('catalog parity rejects missing keys, empty strings and mismatched parameters', () => {
  assert.equal(validateCatalogs({ x: '{{count}} files' }, { x: '{{count}} arquivos' }), 1);
  assert.throws(() => validateCatalogs({ x: 'Text' }, {}), /keys differ/);
  assert.throws(() => validateCatalogs({ x: 'Text' }, { x: ' ' }), /Empty/);
  assert.throws(() => validateCatalogs({ x: '{{count}}' }, { x: '{{total}}' }), /parameters/);
});

test('keys used by templates and the translate service must exist in the catalog', () => {
  const catalog = { reader: { readChapter: 'Read {{name}}' }, storage: { size: 'Size' } };
  const sources = {
    'page.html': `<a>{{ 'reader.read' | translate }}</a><span>{{ 'reader.readChapter' | translate: { name } }}</span>`,
    'page.ts': `this.translate.instant('storage.size'); this.translate.get('storage.missing');`,
  };

  assert.deepEqual(missingTranslationKeys(sources, catalog), ['reader.read (page.html)', 'storage.missing (page.ts)']);
});

test('template lint rejects prose and accessible attributes but allows translation and source data', async () => {
  const lint = new ESLint();
  const [bad] = await lint.lintText('<button aria-label="Open settings">Settings</button>', {
    filePath: 'frontend/src/check.html',
  });

  assert.equal(bad.messages.filter((m) => m.ruleId === 'localization/translated-text').length, 2);
  const [good] = await lint.lintText('<p>{{ "settings.title" | translate }}</p><p>{{ manga.title }}</p><span aria-hidden="true">→</span>', {
    filePath: 'frontend/src/check.html',
  });

  assert.equal(good.errorCount, 0);
});
