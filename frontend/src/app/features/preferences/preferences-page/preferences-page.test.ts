import '@angular/compiler';
import { convertToParamMap } from '@angular/router';
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import english from '../../../../i18n/en-us.json';
import portuguese from '../../../../i18n/pt-br.json';
import { preferencesNavigation, resolvePreferencesLocation } from './preferences-navigation.js';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const locate = (params: Record<string, string> = {}, fragment: string | null = null) =>
  resolvePreferencesLocation(convertToParamMap(params), fragment);

it('lists three groups with six pages translated in both languages and opens Interface by default', () => {
  const pages = preferencesNavigation.flatMap(({ pages }) => [...pages]);

  expect(pages).toEqual(['interface', 'reader', 'library', 'trackers', 'webhooks', 'api-keys']);
  expect(locate()).toEqual({ page: 'interface', fragment: undefined, normalize: false });

  for (const messages of [english, portuguese] as Record<string, unknown>[]) {
    expect(messages['preferences.menu.label']).toEqual(expect.any(String));

    for (const { label, pages } of preferencesNavigation) {
      expect(messages[label]).toEqual(expect.any(String));

      for (const page of pages) {
        expect(messages[`preferences.pages.${page}`]).toEqual(expect.any(String));
        expect(messages[`preferences.intro.${page}`]).toEqual(expect.any(String));
      }
    }
  }
});

it.each(['trackers', 'general', 'unknown'])('ignores an old %s tab parameter and opens Interface', (tab) => {
  expect(locate({ tab })).toEqual({ page: 'interface', fragment: undefined, normalize: true });
});

it('keeps the tracker that just connected and the webhook of the subpage', () => {
  expect(locate({ page: 'trackers', connected: 'anilist' })).toEqual({
    page: 'trackers',
    fragment: undefined,
    normalize: false,
    kept: { connected: 'anilist' },
  });
  expect(locate({ page: 'webhooks', webhook: 'new' })).toEqual({
    page: 'webhooks',
    fragment: undefined,
    normalize: false,
    kept: { webhook: 'new' },
  });
  expect(locate({ page: 'interface', webhook: '7' })).toEqual({ page: 'interface', fragment: undefined, normalize: true });
  expect(locate({ page: 'api-keys' }, 'opds-readers').fragment).toBe('opds-readers');
});

it('uses the shared layout and save bar, and keeps every page out of the account and settings screens', () => {
  const template = read('./preferences-page.html');

  expect(template).toContain('<app-settings-layout');
  expect(template).toContain('menuId="preferences-navigation"');
  expect(template).toMatch(/<app-save-bar [^>]*\(save\)="form\.save\(page\(\)\)"/);
  expect(read('../../../app.routes.ts')).toMatch(/path: 'preferences',\s*canActivate: \[reader\]/);
  expect(read('../tracker-callback/tracker-callback.ts')).toContain("queryParams: { page: 'trackers', connected: provider }");
});

it('leaves no section saving on its own', () => {
  for (const path of [
    '../interface-settings/interface-settings.html',
    '../reader-settings/reader-settings.html',
    '../personal-library-settings/personal-library-settings.html',
    '../tracker-connections/tracker-connections.html',
    '../reading-api-keys/reading-api-keys.html',
    '../opds-key-options/opds-key-options.html',
  ]) {
    const template = read(path);

    expect(template, path).not.toMatch(/\(change\)="save|\(closed\)="save|setTriggers|saveOpds|nsfw\.save|language\.save/);
    expect(template, path).not.toContain('<app-save-bar');
  }
});
