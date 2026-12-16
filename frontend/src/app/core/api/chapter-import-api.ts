import { HttpClient, HttpHeaders, type HttpEvent } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { Observable } from 'rxjs';
import type {
  ImportChapter,
  ImportLimits,
  ImportLocalChapter,
  ImportSession,
  ImportSettings,
  ImportUpload,
  ImportWork,
} from './chapter-import.models.js';
import { request, segment } from './http-request.js';

const base = 'api/imports/chapters';

/** The chapter import of curators and administrators: a durable session per user. */
@Injectable({ providedIn: 'root' })
export class ChapterImportApi {
  private readonly http = inject(HttpClient);

  /** The caller's session that was not discarded, or null. */
  async current(signal?: AbortSignal): Promise<ImportSession | null> {
    return (await request(this.http.get<ImportSession | null>(`${base}/current`), signal)) ?? null;
  }

  /** The published limits, also before a session exists. */
  limits(signal?: AbortSignal) {
    return request(this.http.get<ImportLimits>(`${base}/limits`), signal);
  }

  /** The configured upload limits (administrators). */
  settings(signal?: AbortSignal) {
    return request(this.http.get<ImportSettings>('api/settings/imports'), signal);
  }

  saveSettings(settings: ImportSettings) {
    return request(this.http.put<ImportSettings>('api/settings/imports', settings));
  }

  start() {
    return request(this.http.post<ImportSession>(base, {}));
  }

  session(id: string, signal?: AbortSignal) {
    return request(this.http.get<ImportSession>(`${base}/${segment(id)}`), signal);
  }

  /**
   * Streams one file with its relative path; the events report the upload progress, and
   * unsubscribing cancels the transfer.
   */
  upload(id: string, path: string, file: Blob): Observable<HttpEvent<ImportUpload>> {
    const headers = new HttpHeaders({ 'Content-Type': 'application/octet-stream', 'X-Import-Path': encodeURIComponent(path) });

    return this.http.put<ImportUpload>(`${base}/${segment(id)}/files`, file, { headers, reportProgress: true, observe: 'events' });
  }

  analyze(id: string) {
    return request(this.http.post<ImportSession>(`${base}/${segment(id)}/analyze`, {}));
  }

  works(signal?: AbortSignal) {
    return request(this.http.get<ImportWork[]>(`${base}/works`), signal);
  }

  chapters(libraryId: string, signal?: AbortSignal) {
    return request(this.http.get<ImportChapter[]>(`${base}/works/${segment(libraryId)}/chapters`), signal);
  }

  assign(id: string, itemIds: string[], libraryId: string) {
    return request(this.http.post<ImportSession>(`${base}/${segment(id)}/items/assign`, { itemIds, libraryId }));
  }

  acceptSuggestions(id: string, itemIds: string[]) {
    return request(this.http.post<ImportSession>(`${base}/${segment(id)}/items/accept-suggestions`, { itemIds }));
  }

  clear(id: string, itemIds: string[]) {
    return request(this.http.post<ImportSession>(`${base}/${segment(id)}/items/clear`, { itemIds }));
  }

  mark(id: string, itemIds: string[], marked: boolean) {
    return request(this.http.post<ImportSession>(`${base}/${segment(id)}/items/mark`, { itemIds, marked }));
  }

  chooseChapter(id: string, itemId: string, libraryId: string, chapterId: string) {
    return request(this.http.post<ImportSession>(`${base}/${segment(id)}/items/${segment(itemId)}/chapter`, { libraryId, chapterId }));
  }

  /** Imports the item into a local chapter of the work, for a chapter its source does not list. */
  chooseLocal(id: string, itemId: string, libraryId: string, local: ImportLocalChapter) {
    return request(this.http.post<ImportSession>(`${base}/${segment(id)}/items/${segment(itemId)}/chapter`, { libraryId, local }));
  }

  replaceExisting(id: string, replaceExisting: boolean) {
    return request(this.http.post<ImportSession>(`${base}/${segment(id)}/options`, { replaceExisting }));
  }

  confirm(id: string, replaceExisting: boolean) {
    return request(this.http.post<ImportSession>(`${base}/${segment(id)}/confirm`, { replaceExisting }));
  }

  discard(id: string) {
    return request(this.http.post<null>(`${base}/${segment(id)}/discard`, {}));
  }
}
