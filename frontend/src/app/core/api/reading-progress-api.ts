import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { ChapterIdentity } from './reader.models.js';
import type { LibraryReading, ProgressWrite, ReadingPosition, WorkProgress } from './reading-progress.models.js';
import { request, segment } from './http-request.js';

/** Path of the position save. */
export const POSITION_PATH = 'api/me/reading-progress/position';

/** The signed-in user's own reading progress, kept on the server. */
@Injectable({ providedIn: 'root' })
export class ReadingProgressApi {
  private readonly http = inject(HttpClient);

  work(sourceId: string, mangaId: string, signal?: AbortSignal) {
    return request(
      this.http.get<WorkProgress>(`api/me/reading-progress?sourceId=${segment(sourceId)}&mangaId=${segment(mangaId)}`),
      signal,
    );
  }

  library(signal: AbortSignal) {
    return request(this.http.get<Record<string, LibraryReading>>('api/me/reading-progress/library'), signal);
  }

  /** Answers `409 PROGRESS_CONFLICT` when [baseRevision] is not the stored one. */
  savePosition(chapter: ChapterIdentity, position: ReadingPosition, baseRevision: number) {
    return request(this.http.put<ProgressWrite>(POSITION_PATH, positionBody(chapter, position, baseRevision)));
  }

  complete(chapter: ChapterIdentity, baseRevision: number) {
    return request(this.http.post<ProgressWrite>('api/me/reading-progress/complete', { ...identity(chapter), baseRevision }));
  }

  /** A manual mark always applies; unread clears the saved position. */
  mark(chapter: ChapterIdentity, read: boolean) {
    return request(this.http.put<ProgressWrite>('api/me/reading-progress/state', { ...identity(chapter), read }));
  }

  markPrevious(chapter: ChapterIdentity) {
    return request(this.http.put<void>('api/me/reading-progress/state/previous', identity(chapter)));
  }
}

export function positionBody(chapter: ChapterIdentity, position: ReadingPosition, baseRevision: number) {
  return { ...identity(chapter), ...position, baseRevision };
}

function identity(chapter: ChapterIdentity): ChapterIdentity {
  return { sourceId: chapter.sourceId, mangaId: chapter.mangaId, chapterId: chapter.chapterId };
}
