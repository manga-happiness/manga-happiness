import '@angular/compiler';
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import { LOG_BUFFER_MAX, LOG_BUFFER_MIN, validBufferSize } from '../../../core/api/logs.models.js';
import { errorCodeMessage } from '../../../core/api/api-errors.js';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

it('accepts only buffer sizes the server accepts', () => {
  expect([LOG_BUFFER_MIN, LOG_BUFFER_MAX]).toEqual([1, 64]);

  for (const valid of [1, 4, 64]) {
    expect(validBufferSize(valid)).toBe(true);
  }

  for (const invalid of [0, 65, 1.5, Number.NaN, -1]) {
    expect(validBufferSize(invalid)).toBe(false);
  }
});

it('shows a translated range error and links the Diagnostics page to Logs', () => {
  const html = read('./log-settings.html');

  expect(html).toContain('<label for="log-buffer-size">');
  expect(html).toContain("'logs.errors.LOG_SETTINGS_INVALID' | translate");
  expect(errorCodeMessage('LOG_SETTINGS_INVALID')).toBe('logs.errors.LOG_SETTINGS_INVALID');

  const settings = read('../settings-page/settings-page.html');

  expect(settings).toMatch(/@case \('diagnostics'\) \{\s*<a[^>]+routerLink="\/logs"[^>]*>[^<]*<\/a>\s*<app-log-settings \/>/);
});
