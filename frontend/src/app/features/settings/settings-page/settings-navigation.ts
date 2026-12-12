import type { ParamMap } from '@angular/router';
import { resolvePageLocation, type PageCatalog } from '../../../shared/ui/settings-layout/page-location.js';

export const settingsNavigation = [
  { label: 'settings.navigation.libraryGroup', pages: ['library', 'chapter-updates', 'downloads'] },
  { label: 'settings.navigation.sourcesGroup', pages: ['catalog', 'runner', 'proxies'] },
  { label: 'settings.navigation.readingGroup', pages: ['image-delivery', 'integrations'] },
  { label: 'settings.navigation.operationsGroup', pages: ['maintenance', 'backup', 'diagnostics'] },
] as const;

/** The pages of "Configurações do servidor". */
export const settingsCatalog: PageCatalog = {
  groups: settingsNavigation,
  defaultPage: 'downloads',
  fragments: {
    backup: ['manual', 'automatic', 'restore'],
    integrations: ['trackers', 'webhooks'],
  },
};

export function resolveSettingsLocation(params: ParamMap, fragment: string | null) {
  return resolvePageLocation(settingsCatalog, params, fragment);
}
