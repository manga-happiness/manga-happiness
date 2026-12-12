import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { TrackerEntry, TrackerLink, TrackerSyncResult, TrackerWork } from './trackers.models.js';
import { request, segment } from './http-request.js';

/** The signed-in user's links of one work and their synchronization; providers are called by the server. */
@Injectable({ providedIn: 'root' })
export class TrackerLinksApi {
  private readonly http = inject(HttpClient);

  links(sourceId: string, mangaId: string, signal?: AbortSignal) {
    return request(this.http.get<{ links: TrackerLink[] }>(`api/me/tracker-links?${work(sourceId, mangaId)}`), signal);
  }

  /** Links the work to the chosen result, replacing the connection's previous link. */
  link(sourceId: string, mangaId: string, connectionId: string, result: TrackerWork) {
    return request(
      this.http.put<TrackerLink>(`api/me/tracker-links?${work(sourceId, mangaId)}`, {
        connectionId,
        remoteId: result.remoteId,
        title: result.title,
        url: result.url,
        chapters: result.chapters,
      }),
    );
  }

  unlink(sourceId: string, mangaId: string, connectionId: string) {
    return request(this.http.delete<null>(`api/me/tracker-links?${work(sourceId, mangaId)}&connectionId=${segment(connectionId)}`));
  }

  /**
   * The linked work in the account's list, or null when it is not in the list yet, and the counter
   * the user's local reading gives the work.
   */
  entry(sourceId: string, mangaId: string, connectionId: string) {
    return request(
      this.http.get<{ entry: TrackerEntry | null; localChapters: number | null }>(
        `api/me/tracker-links/entry?${work(sourceId, mangaId)}&connectionId=${segment(connectionId)}`,
      ),
    );
  }

  /** A manual edit of the linked work in the account's list; it may lower the counter. */
  saveEntry(sourceId: string, mangaId: string, connectionId: string, entry: TrackerEntry) {
    return request(
      this.http.put<{ entry: TrackerEntry }>(
        `api/me/tracker-links/entry?${work(sourceId, mangaId)}&connectionId=${segment(connectionId)}`,
        entry,
      ),
    );
  }

  /** Synchronizes, both ways, the connections that ask for it when a library work is opened. */
  synchronize(sourceId: string, mangaId: string) {
    return request(this.http.post<{ results: TrackerSyncResult[] }>(`api/me/tracker-links/sync?${work(sourceId, mangaId)}`, {}));
  }
}

function work(sourceId: string, mangaId: string) {
  return `sourceId=${segment(sourceId)}&mangaId=${segment(mangaId)}`;
}
