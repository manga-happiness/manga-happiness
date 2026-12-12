import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { ChapterIdentity, ReaderChapter, ReaderVerification } from './reader.models.js';
import { request, segment } from './http-request.js';

/** Chapters opened in the reader, their images and the verifications they meet. */
@Injectable({ providedIn: 'root' })
export class ReaderApi {
  private readonly http = inject(HttpClient);

  chapter(identity: ChapterIdentity, signal?: AbortSignal) {
    const query = `sourceId=${segment(identity.sourceId)}&mangaId=${segment(identity.mangaId)}&chapterId=${segment(identity.chapterId)}`;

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

  /** The reader closed: the server runs the removals the reading left pending. */
  close() {
    return request(this.http.post<null>('api/reader/close', {}, { observe: 'body' }));
  }

  /** The page is going away: the same notice, sent even while the page unloads. */
  closeOnUnload(navigator: Navigator | undefined) {
    navigator?.sendBeacon?.('api/reader/close');
  }

  verification(id: string, signal?: AbortSignal) {
    return request(this.http.get<ReaderVerification>(`api/reader/verifications/${segment(id)}`), signal);
  }
}
