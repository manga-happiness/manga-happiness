import { inject } from '@angular/core';
import { SETTINGS_PAGES, SettingsPagesApi, type SettingsPageId } from '../../../core/api/settings-pages-api.js';
import { PAGE_FORM_PAGES, PAGE_FORM_SAVE, PageForm } from '../../../shared/ui/page-form.js';

/** "Configurações do servidor" saves each editable page with one `PUT /api/settings/pages/<page>`. */
export const settingsPageFormProviders = [
  SettingsPagesApi,
  PageForm,
  { provide: PAGE_FORM_PAGES, useValue: new Set<string>(SETTINGS_PAGES) },
  {
    provide: PAGE_FORM_SAVE,
    useFactory: () => {
      const api = inject(SettingsPagesApi);

      return (page: string, body: object) => api.save(page as SettingsPageId, body);
    },
  },
];
