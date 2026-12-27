import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import { pendingItemMessage } from './restore.models.js';

it('names the account of a second factor the restore turned off', () => {
  expect(pendingItemMessage('trackers')).toEqual({ key: 'restore.pending.trackers' });
  expect(pendingItemMessage('second-factor:ana.m')).toEqual({ key: 'restore.pending.second-factor', params: { username: 'ana.m' } });

  for (const locale of ['pt-br', 'en-us']) {
    const catalog = JSON.parse(readFileSync(new URL(`../../../i18n/${locale}.json`, import.meta.url), 'utf8')) as Record<string, string>;

    expect(catalog['restore.pending.second-factor'], locale).toContain('{{username}}');
  }

  const template = readFileSync(new URL('../../features/restore/restore-page/restore-page.html', import.meta.url), 'utf8');

  expect(template.match(/@let pending = pendingMessage\(item\);/g)).toHaveLength(2);
  expect(template).not.toContain("'restore.pending.' + item");
});
