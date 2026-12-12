import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { request } from './http-request.js';

/** The editable pages of "Configurações do servidor" saved by one request each, for administrators. */
export const SETTINGS_PAGES = ['library', 'chapter-updates', 'downloads', 'catalog', 'runner', 'integrations', 'backup'] as const;

export type SettingsPageId = (typeof SETTINGS_PAGES)[number];

/** Writes every setting of one page in a single server transaction and answers the confirmed state. */
@Injectable({ providedIn: 'root' })
export class SettingsPagesApi {
  private readonly http = inject(HttpClient);

  save(page: SettingsPageId, body: object) {
    return request(this.http.put<unknown>(`api/settings/pages/${page}`, body));
  }
}
