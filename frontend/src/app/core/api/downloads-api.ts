import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type {
  ChapterVerification,
  DownloadedChapter,
  DownloadSettings,
  Job,
  JobAction,
  JobHistory,
  JobOrigin,
} from './downloads.models.js';
import type { Snapshot } from './runtime.models.js';
import { request, segment } from './http-request.js';

/** Durable download queue and global download settings. */
@Injectable({ providedIn: 'root' })
export class DownloadsApi {
  private readonly http = inject(HttpClient);

  snapshot() {
    return request(this.http.get<Snapshot>('api/downloads'));
  }

  submit(sourceId: string, mangaId: string, chapterIds: string[], libraryId?: string | null, expectedBindingRevision?: number | null) {
    return request(
      this.http.post<Job[]>('api/downloads', {
        sourceId,
        mangaId,
        chapterIds,
        ...(libraryId ? { libraryId, expectedBindingRevision } : {}),
      }),
    );
  }

  action(id: string, action: JobAction) {
    return request(this.http.post<Job>(`api/downloads/${segment(id)}/${action}`, {}));
  }

  actionAll(action: 'pause' | 'resume' | 'cancel') {
    return request(this.http.post<{ changed: number }>('api/downloads/actions', { action }));
  }

  /** One page of the execution queue and completion history. */
  history(
    page: number,
    size: number,
    origin: JobOrigin | null,
    signal?: AbortSignal,
    statuses: readonly ChapterStatus[] = [],
    hideNsfw = false,
  ) {
    const params: Record<string, string> = { page: String(page), size: String(size) };

    if (statuses.length) params['statuses'] = statuses.join(',');

    if (hideNsfw) params['hideNsfw'] = 'true';

    if (origin) {
      params['origin'] = origin;
    }

    return request(this.http.get<JobHistory>('api/downloads/history', { params }), signal);
  }

  /** Deletes a finished job from the history; its downloaded chapter stays. */
  remove(id: string) {
    return request(this.http.delete<void>(`api/downloads/${segment(id)}`));
  }

  /** Deletes every finished job from the history; unfinished jobs stay. */
  clearHistory() {
    return request(this.http.delete<{ deleted: number }>('api/downloads/history'));
  }

  /** The downloaded chapters of a work, from local data only. */
  downloadedChapters(sourceId: string, mangaId: string, signal?: AbortSignal) {
    return request(this.http.get<DownloadedChapter[]>('api/downloaded-chapters', { params: { sourceId, mangaId } }), signal);
  }

  /** Reads every file of a downloaded chapter on the server and compares it with its manifest's SHA-256. */
  verifyDownloadedChapter(downloadId: string) {
    return request(this.http.post<ChapterVerification>(`api/downloaded-chapters/${segment(downloadId)}/verify`, {}));
  }

  settings() {
    return request(this.http.get<DownloadSettings>('api/settings'));
  }

  saveSettings(value: DownloadSettings) {
    return request(this.http.put<DownloadSettings>('api/settings', value));
  }
}
import type { ChapterStatus } from './chapter-status.models.js';
