import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { StorageCleanup, StorageUsage } from './storage.models.js';
import { request, segment } from './http-request.js';

/** Storage usage and the user-confirmed removal of covers, chapter thumbnails and downloaded chapters. */
@Injectable({ providedIn: 'root' })
export class StorageApi {
  private readonly http = inject(HttpClient);

  usage(signal?: AbortSignal) {
    return request(this.http.get<StorageUsage>('api/storage'), signal);
  }

  deleteCovers() {
    return request(this.http.post<StorageCleanup>('api/storage/covers/delete', {}));
  }

  /** Deletes every stored chapter thumbnail; covers, chapter lists and downloads stay. */
  deleteThumbnails() {
    return request(this.http.post<StorageCleanup>('api/storage/thumbnails/delete', {}));
  }

  deleteChapters() {
    return request(this.http.post<StorageCleanup>('api/storage/chapters/delete', {}));
  }

  /** Deletes the files of one downloaded chapter, then its record; the job that produced it stays in the history. */
  deleteChapter(downloadId: string) {
    return request(this.http.post<StorageCleanup>(`api/storage/chapters/${segment(downloadId)}/delete`, {}));
  }
}
