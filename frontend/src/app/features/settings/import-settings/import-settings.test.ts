import '@angular/compiler';
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import { GIB, validImportSettings } from '../../../core/api/chapter-import.models.js';
import { fromForm, toForm } from './import-settings.js';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

it('edits the import limits in GB and saves them in bytes', () => {
  const defaults = { maxFileBytes: 2 * GIB, maxSessionBytes: 20 * GIB, maxFiles: 20_000, maxPendingBytes: 100 * GIB };

  expect(toForm(defaults)).toEqual({ fileGb: 2, sessionGb: 20, files: 20_000, pendingGb: 100 });
  expect(fromForm({ fileGb: 0.5, sessionGb: 10, files: 100, pendingGb: 50 })).toEqual({
    maxFileBytes: GIB / 2,
    maxSessionBytes: 10 * GIB,
    maxFiles: 100,
    maxPendingBytes: 50 * GIB,
  });
  expect(fromForm(toForm(defaults))).toEqual(defaults);
});

it('accepts only limits the server accepts', () => {
  const pending = 100 * GIB;

  expect(validImportSettings({ maxFileBytes: 2 * GIB, maxSessionBytes: 20 * GIB, maxFiles: 20_000, maxPendingBytes: pending })).toBe(true);
  expect(validImportSettings({ maxFileBytes: 4096, maxSessionBytes: 20 * GIB, maxFiles: 10, maxPendingBytes: pending })).toBe(false);
  expect(validImportSettings({ maxFileBytes: 2 * GIB, maxSessionBytes: GIB, maxFiles: 10, maxPendingBytes: pending })).toBe(false);
  expect(validImportSettings({ maxFileBytes: GIB, maxSessionBytes: GIB, maxFiles: 0, maxPendingBytes: pending })).toBe(false);
  expect(validImportSettings({ maxFileBytes: GIB, maxSessionBytes: GIB, maxFiles: 1.5, maxPendingBytes: pending })).toBe(false);
  // The shared pending space is never below one import.
  expect(validImportSettings({ maxFileBytes: GIB, maxSessionBytes: 20 * GIB, maxFiles: 10, maxPendingBytes: 19 * GIB })).toBe(false);
});

it('labels every limit field and shows the section on the server settings', () => {
  const html = read('./import-settings.html');

  for (const id of ['import-file-limit', 'import-session-limit', 'import-files-limit', 'import-pending-limit']) {
    expect(html).toContain(`<label for="${id}">`);
  }

  expect(read('../settings-page/settings-page.html')).toContain('<app-import-settings />');
});
