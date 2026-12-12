import '@angular/compiler';
import { convertToParamMap } from '@angular/router';
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import english from '../../../../i18n/en-us.json';
import portuguese from '../../../../i18n/pt-br.json';
import { resolveSettingsLocation, settingsNavigation } from './settings-navigation.js';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const template = read('./settings-page.html');
const locate = (params: Record<string, string> = {}, fragment: string | null = null) =>
  resolveSettingsLocation(convertToParamMap(params), fragment);

it('lists four groups with eleven unique pages translated in both languages', () => {
  const pages = settingsNavigation.flatMap(({ pages }) => [...pages]);

  expect(settingsNavigation).toHaveLength(4);
  expect(new Set(pages).size).toBe(11);
  expect(locate()).toEqual({ page: 'downloads', fragment: undefined, normalize: false });

  for (const { label, pages } of settingsNavigation) {
    for (const messages of [english, portuguese] as Record<string, unknown>[]) {
      expect(messages[label]).toEqual(expect.any(String));

      for (const page of pages) {
        expect(messages[`settings.pages.${page}`]).toEqual(expect.any(String));
        expect(messages[`settings.intro.${page}`]).toEqual(expect.any(String));
      }
    }
  }
});

it.each(['runner', 'general', 'unknown'])('ignores an old %s tab parameter and opens Downloads e importação', (tab) => {
  expect(locate({ tab })).toEqual({ page: 'downloads', fragment: undefined, normalize: true });
});

it.each(['manual', 'automatic', 'restore'])('links to the %s anchor of the backup page', (section) => {
  expect(locate({ page: 'backup' }, section)).toEqual({ page: 'backup', fragment: section, normalize: false });
  expect(locate({ page: 'backup', section })).toEqual({ page: 'backup', fragment: undefined, normalize: true });
});

it('honors the explicit page and allows only its sections as focus destinations', () => {
  expect(locate({ page: 'integrations', tab: 'images' }, 'trackers')).toEqual({
    page: 'integrations',
    fragment: 'trackers',
    normalize: true,
  });
  expect(locate({ page: 'runner' }, 'restore').fragment).toBeUndefined();
  expect(locate({ page: 'unknown' }).page).toBe('downloads');
});

it('keeps the new links relative to the administered settings route', () => {
  const layout = read('../../../shared/ui/settings-layout/settings-layout.html');

  expect(layout).toContain('[routerLink]="[]"');
  expect(layout).toContain('[queryParams]="{ page: item }"');
  expect(layout).toContain('[attr.aria-current]="item === page() ? \'page\' : null"');
  expect(layout).toContain('[attr.aria-controls]="menuId()"');
  expect(template).toContain('menuId="settings-navigation"');
  expect(read('../../../app.routes.ts')).toMatch(/path: 'settings',\s*canActivate: \[admin\]/);
});

it('puts the operations and integration controls in the right pages', () => {
  expect(template).toMatch(/@case \('maintenance'\) \{\s*<app-storage-settings>\s*<app-chapter-maintenance-settings \/>/);
  expect(template).toMatch(/@case \('image-delivery'\) \{\s*<app-real-time-conversion-settings \/>/);
  expect(template).toMatch(/@case \('integrations'\) \{\s*<app-tracker-clients[^>]*>\s*<app-opds-settings \/>\s*<app-webhooks-overview/);
  expect(template.match(/<app-storage-settings\b/g)).toHaveLength(1);
  expect(template.match(/<app-real-time-conversion-settings\b/g)).toHaveLength(1);

  const storage = read('../storage-settings/storage-settings.html');

  expect(storage).toContain('data-storage="total"');
  expect(storage).toContain('(click)="ask(kind)"');
  expect(storage.indexOf('<ng-content')).toBeLessThan(storage.indexOf('headingId="storage-bulk-title"'));
});
