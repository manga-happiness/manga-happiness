import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { request, segment } from './http-request.js';
import type { ReadingHistoryPage } from './reading-history.models.js';

const HISTORY_PATH = 'api/me/reading-history';

@Injectable({ providedIn: 'root' })
export class ReadingHistoryApi {
  private readonly http = inject(HttpClient);

  page(cursor: string | null, signal?: AbortSignal) {
    const path = cursor === null ? HISTORY_PATH : `${HISTORY_PATH}?cursor=${segment(cursor)}`;

    return request(this.http.get<ReadingHistoryPage>(path), signal);
  }

  remove(libraryId: string) {
    return request(this.http.delete<void>(`${HISTORY_PATH}/${segment(libraryId)}`));
  }

  clear() {
    return request(this.http.delete<void>(HISTORY_PATH));
  }
}
