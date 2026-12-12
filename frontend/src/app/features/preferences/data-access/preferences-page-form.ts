import { inject } from '@angular/core';
import { PREFERENCE_PAGES, PreferencePagesApi, type PreferencePageId } from '../../../core/api/preference-pages-api.js';
import { ReaderPreferencesApi } from '../../../core/api/reader-preferences-api.js';
import type { ReaderOptions } from '../../../core/api/reader.models.js';
import { PAGE_FORM_PAGES, PAGE_FORM_SAVE, PageForm } from '../../../shared/ui/page-form.js';

/**
 * "Preferências" saves each editable page with one request: the aggregated preference pages, and the
 * reader defaults through their own endpoint, which already writes the whole "Leitor" page.
 */
export const preferencesPageFormProviders = [
  PreferencePagesApi,
  ReaderPreferencesApi,
  PageForm,
  { provide: PAGE_FORM_PAGES, useValue: new Set<string>([...PREFERENCE_PAGES, 'reader']) },
  {
    provide: PAGE_FORM_SAVE,
    useFactory: () => {
      const pages = inject(PreferencePagesApi);
      const reader = inject(ReaderPreferencesApi);

      return async (page: string, body: object) =>
        page === 'reader'
          ? { reader: await reader.saveDefaults((body as { reader: ReaderOptions }).reader) }
          : pages.save(page as PreferencePageId, body);
    },
  },
];
