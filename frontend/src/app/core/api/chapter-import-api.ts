import { HttpClient, HttpHeaders, type HttpEvent } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { Observable } from 'rxjs';
import type {
  ImportBatch,
  ImportChapter,
  ImportDrafts,
  ImportHistory,
  ImportLimits,
  ImportQueueAction,
  ImportLocalChapter,
  ImportSession,
  ImportSettings,
  ImportUpload,
  ImportWork,
} from './chapter-import.models.js';
import { request, segment } from './http-request.js';

const base = 'api/imports/chapters';

/**
 * The chapter import of curators and administrators: private drafts per user, and the server queue
 * and history every curator and administrator shares.
 */
@Injectable({ providedIn: 'root' })
export class ChapterImportApi {
  private readonly http = inject(HttpClient);

  /** The queue in the order it applies imports. */
  queue(signal?: AbortSignal) {
    return request(this.http.get<ImportBatch[]>(`${base}/queue`), signal);
  }

  /** One page of the history, newest finished first. */
  history(page: number, size: number, signal?: AbortSignal) {
    return request(this.http.get<ImportHistory>(`${base}/history`, { params: { page, size } }), signal);
  }

  /** The caller's drafts and the space every pending import takes. */
  drafts(signal?: AbortSignal) {
    return request(this.http.get<ImportDrafts>(`${base}/drafts`), signal);
  }

  /** Moves an import of the queue right after [after], or to the start when it is null. */
  move(id: string, after: string | null) {
    return request(this.http.post<null>(`${base}/${segment(id)}/move`, { after }));
  }

  pause(id: string) {
    return request(this.http.post<null>(`${base}/${segment(id)}/pause`, {}));
  }

  resume(id: string) {
    return request(this.http.post<null>(`${base}/${segment(id)}/resume`, {}));
  }

  /** Puts a finished import back in the queue with only the chapters that failed. */
  retry(id: string) {
    return request(this.http.post<null>(`${base}/${segment(id)}/retry`, {}));
  }

  cancel(id: string) {
    return request(this.http.post<null>(`${base}/${segment(id)}/cancel`, {}));
  }

  /** Pauses, resumes or cancels every import of the queue the action applies to. */
  changeAll(action: ImportQueueAction) {
    return request(this.http.post<{ changed: number }>(`${base}/actions`, { action }));
  }

  /** Removes a finished import from the history; its chapters stay downloaded. */
  remove(id: string) {
    return request(this.http.delete<null>(`${base}/${segment(id)}`));
  }

  clearHistory() {
    return request(this.http.delete<{ removed: number }>(`${base}/history`));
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
