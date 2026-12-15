import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { ChapterIdentity, ReaderChapter, ReaderVerification } from './reader.models.js';
import { request, segment } from './http-request.js';

/** Chapters opened in the reader, their images and the verifications they meet. */
@Injectable({ providedIn: 'root' })
export class ReaderApi {
  private readonly http = inject(HttpClient);

  chapter(identity: ChapterIdentity, signal?: AbortSignal, visitId?: string) {
    const visit = visitId ? `&visitId=${segment(visitId)}` : '';
    const query = `sourceId=${segment(identity.sourceId)}&mangaId=${segment(identity.mangaId)}&chapterId=${segment(identity.chapterId)}${visit}`;

    return request(this.http.get<ReaderChapter>(`api/reader/chapters?${query}`), signal);
  }

  imageUrl(readingId: string, index: number): string {
    return `api/reader/readings/${segment(readingId)}/images/${index}`;
  }

  /** Image bytes, for online readings whose transfer is cancelled with [signal]. */
  image(readingId: string, index: number, signal?: AbortSignal) {
    return request(this.http.get(this.imageUrl(readingId, index), { responseType: 'blob' }), signal);
  }

  /**
   * The reader gave up on an online image: the server cancels its source operation, ready or not.
   * Best effort; a failure changes nothing for the reader.
   */
  abandonImage(readingId: string, index: number) {
    return request(this.http.delete(this.imageUrl(readingId, index), { observe: 'response' })).then(
      () => undefined,
      () => undefined,
    );
  }

  /** Cancels this chapter's source work when the reader switches chapters. */
  abandonVisit(visitId: string) {
    return request(this.http.post<null>(`api/reader/visits/${segment(visitId)}/cancel`, {})).catch(() => undefined);
  }

  /** The reader closed: cancel its visit and run the removals left pending. */
  close(visitId?: string) {
    return request(this.http.post<null>(this.closeUrl(visitId), {}, { observe: 'body' })).catch(() => undefined);
  }

  /** The page is going away: the same notice, sent even while the page unloads. */
  closeOnUnload(navigator: Navigator | undefined, visitId?: string) {
    if (!navigator?.sendBeacon?.(this.closeUrl(visitId))) {
      void this.close(visitId);
    }
  }

  verification(id: string, signal?: AbortSignal) {
    return request(this.http.get<ReaderVerification>(`api/reader/verifications/${segment(id)}`), signal);
  }

  private closeUrl(visitId?: string): string {
    return visitId ? `api/reader/close?visitId=${segment(visitId)}` : 'api/reader/close';
  }
}
