import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { EffectiveReaderPreferences, ReaderOptions } from './reader.models.js';
import { request, segment } from './http-request.js';

/** The signed-in user's reader default and per-work customizations, kept on the server. */
@Injectable({ providedIn: 'root' })
export class ReaderPreferencesApi {
  private readonly http = inject(HttpClient);

  defaults() {
    return request(this.http.get<ReaderOptions>('api/me/reader-preferences'));
  }

  saveDefaults(options: ReaderOptions) {
    return request(this.http.put<ReaderOptions>('api/me/reader-preferences', options));
  }

  effective(sourceId: string, mangaId: string, signal?: AbortSignal) {
    return request(this.http.get<EffectiveReaderPreferences>(`api/me/reader-preferences/effective?${work(sourceId, mangaId)}`), signal);
  }

  customize(sourceId: string, mangaId: string, options: ReaderOptions) {
    return request(this.http.put<EffectiveReaderPreferences>(`api/me/reader-preferences/works?${work(sourceId, mangaId)}`, options));
  }

  useDefault(sourceId: string, mangaId: string) {
    return request(this.http.delete<EffectiveReaderPreferences>(`api/me/reader-preferences/works?${work(sourceId, mangaId)}`));
  }

  /** Discards every customization of the signed-in user. */
  useDefaultEverywhere() {
    return request(this.http.delete<{ deleted: number }>('api/me/reader-preferences/works/all'));
  }
}

function work(sourceId: string, mangaId: string) {
  return `sourceId=${segment(sourceId)}&mangaId=${segment(mangaId)}`;
}
