import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { CatalogCacheSettings, Definition, Details, Preferences, RefreshPart, SearchResult, Source } from './catalog.models.js';
import { request, segment } from './http-request.js';

/** Installed sources, their preferences/filters and transient catalog reads. */
@Injectable({ providedIn: 'root' })
export class CatalogApi {
  private readonly http = inject(HttpClient);

  sources() {
    return request(this.http.get<Source[]>('api/sources'));
  }

  preferences(id: string) {
    return request(this.http.get<Preferences>(`api/sources/${segment(id)}/preferences`));
  }

  savePreferences(id: string, values: Record<string, unknown>) {
    return request(this.http.put<Record<string, unknown>>(`api/sources/${segment(id)}/preferences`, values));
  }

  filters(id: string, signal?: AbortSignal) {
    return request(this.http.get<Definition[]>(`api/sources/${segment(id)}/filters`), signal);
  }

  search(
    id: string,
    query: string,
    page: number,
    filters: Record<string, unknown>,
    forceRefresh = false,
    signal?: AbortSignal,
    requestId?: string,
  ) {
    return request(
      this.http.post<SearchResult>(`api/catalog/${segment(id)}/search`, {
        query,
        page,
        filters,
        forceRefresh,
        ...(requestId ? { requestId } : {}),
      }),
      signal,
    );
  }

  /** Cancels a pending search end to end; finished or unknown searches are ignored. */
  cancelSearch(requestId: string) {
    return request(this.http.post<void>(`api/catalog/searches/${segment(requestId)}/cancel`, {}));
  }

  details(source: string, id: string, forceRefresh = false, part: RefreshPart = 'ALL', signal?: AbortSignal) {
    const partQuery = part === 'ALL' ? '' : `&part=${part}`;

    return request(
      this.http.post<Details>(`api/catalog/${segment(source)}/${segment(id)}/details?forceRefresh=${forceRefresh}${partQuery}`, {}),
      signal,
    );
  }

  cacheSettings() {
    return request(this.http.get<CatalogCacheSettings>('api/settings/catalog-cache'));
  }

  saveCacheSettings(value: CatalogCacheSettings) {
    return request(this.http.put<CatalogCacheSettings>('api/settings/catalog-cache', value));
  }
}
