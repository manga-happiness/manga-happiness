import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { ChapterStatus, StatusLookup } from './chapter-status.models.js';
import { request } from './http-request.js';

@Injectable({ providedIn: 'root' })
export class ChapterStatusApi {
  private readonly http = inject(HttpClient);

  async resolve(items: readonly StatusLookup[], signal: AbortSignal): Promise<ChapterStatus[][]> {
    const results: ChapterStatus[][] = [];

    for (let start = 0; start < items.length && !signal.aborted; start += 100) {
      const batch = items.slice(start, start + 100).map((item) => ({
        sourceId: item.sourceId,
        mangaId: item.mangaId,
        chapterId: item.chapterId,
        libraryId: 'libraryId' in item ? item.libraryId : undefined,
      }));
      const statuses = await request(this.http.post<ChapterStatus[][]>('api/me/reading-progress/statuses', batch), signal);

      results.push(...statuses);
    }

    return results;
  }
}
