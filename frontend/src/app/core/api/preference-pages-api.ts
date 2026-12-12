import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { request } from './http-request.js';

/** The pages of "Preferências" saved by one aggregated request each, for the signed-in account. */
export const PREFERENCE_PAGES = ['interface', 'library', 'trackers', 'api-keys'] as const;

export type PreferencePageId = (typeof PREFERENCE_PAGES)[number];

/** Writes every preference of one page in a single server transaction and answers the confirmed state. */
@Injectable({ providedIn: 'root' })
export class PreferencePagesApi {
  private readonly http = inject(HttpClient);

  save(page: PreferencePageId, body: object) {
    return request(this.http.put<unknown>(`api/me/preferences/pages/${page}`, body));
  }
}
