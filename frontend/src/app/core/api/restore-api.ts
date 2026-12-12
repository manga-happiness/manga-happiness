import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { RestoreHeader, RestoreOptions, RestoreOverview } from './restore.models.js';
import { request, segment } from './http-request.js';

/** The restore wizard, administrators only; every answer is the whole session so a reopened browser resumes it. */
@Injectable({ providedIn: 'root' })
export class RestoreApi {
  private readonly http = inject(HttpClient);

  overview() {
    return request(this.http.get<RestoreOverview>('api/restore'));
  }

  start(keepDownloads: boolean) {
    return request(this.http.post<RestoreOverview>('api/restore', { keepDownloads }));
  }

  cancel() {
    return request(this.http.delete<null>('api/restore'));
  }

  upload(file: Blob) {
    return request(
      this.http.put<RestoreHeader>('api/restore/file', file, { headers: new HttpHeaders({ 'Content-Type': 'application/octet-stream' }) }),
    );
  }

  /** The password exactly as typed: never trimmed. */
  open(password: string | null) {
    return request(this.http.post<RestoreOverview>('api/restore/open', { password }));
  }

  /** Changes the restorer's choices; at the confirmation the server computes the impact again. */
  options(options: RestoreOptions) {
    return request(this.http.put<RestoreOverview>('api/restore/options', options));
  }

  reviewSources() {
    return request(this.http.post<RestoreOverview>('api/restore/sources/review', {}));
  }

  install(sourceIds: string[]) {
    return request(this.http.post<RestoreOverview>('api/restore/sources/install', { sourceIds }));
  }

  finishSources() {
    return request(this.http.post<RestoreOverview>('api/restore/sources/done', {}));
  }

  select(libraryId: string, selected: boolean) {
    return request(this.http.put<RestoreOverview>(`api/restore/works/${segment(libraryId)}`, { selected }));
  }

  replaceSource(libraryId: string, sourceId: string, mangaId: string) {
    return request(this.http.post<RestoreOverview>(`api/restore/works/${segment(libraryId)}/source`, { sourceId, mangaId }));
  }

  finishWorks() {
    return request(this.http.post<RestoreOverview>('api/restore/works/done', {}));
  }

  assign(jobIds: string[], libraryId: string | null, chapterId: string | null, remove = false) {
    return request(this.http.post<RestoreOverview>('api/restore/downloads/assign', { jobIds, libraryId, chapterId, delete: remove }));
  }

  acceptSuggestions() {
    return request(this.http.post<RestoreOverview>('api/restore/downloads/accept-suggestions', {}));
  }

  finishDownloads() {
    return request(this.http.post<RestoreOverview>('api/restore/downloads/done', {}));
  }

  apply() {
    return request(this.http.post<RestoreOverview>('api/restore/apply', {}));
  }

  undo() {
    return request(this.http.post<null>('api/restore/undo', {}));
  }
}
