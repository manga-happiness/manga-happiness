import type { ParamMap } from '@angular/router';
import { resolvePageLocation, type PageCatalog } from '../../../shared/ui/settings-layout/page-location.js';

export const preferencesNavigation = [
  { label: 'preferences.menu.interfaceGroup', pages: ['interface', 'reader'] },
  { label: 'preferences.menu.libraryGroup', pages: ['library'] },
  { label: 'preferences.menu.integrationsGroup', pages: ['trackers', 'webhooks', 'api-keys'] },
] as const;

/** The pages of "Preferências". */
export const preferencesCatalog: PageCatalog = {
  groups: preferencesNavigation,
  defaultPage: 'interface',
  fragments: { 'api-keys': ['opds-readers'] },
  kept: { trackers: ['connected'], webhooks: ['webhook'] },
};

export function resolvePreferencesLocation(params: ParamMap, fragment: string | null) {
  return resolvePageLocation(preferencesCatalog, params, fragment);
}
