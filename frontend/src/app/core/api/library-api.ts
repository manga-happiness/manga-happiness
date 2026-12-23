import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { Details, Manga, RefreshPart, Source, WorkMetadataEdit } from './catalog.models.js';
import type { LibraryPageResult } from './library.models.js';
import { request, segment } from './http-request.js';

/** Durable library membership, canonical identity resolution and explicit migration. */
@Injectable({ providedIn: 'root' })
export class LibraryApi {
  private readonly http = inject(HttpClient);

  entries() {
    return request(this.http.get<Manga[]>('api/library'));
  }

  page(
    query: string,
    categories: readonly string[],
    page: number,
    signal: AbortSignal,
    statuses: readonly ChapterStatus[] = [],
    hideNsfw = false,
  ) {
    const params = new HttpParams({
      fromObject: { q: query, categories: categories.join(','), page, statuses: statuses.join(','), hideNsfw },
    });

    return request(this.http.get<LibraryPageResult<Manga>>('api/library', { params }), signal);
  }

  add(source: string, id: string) {
    return request(this.http.put<Details>(`api/library/${segment(source)}/${segment(id)}`, {}));
  }

  async findBinding(source: string, id: string, signal?: AbortSignal): Promise<Manga | undefined> {
    try {
      const details = await request(this.http.get<Details>(`api/library/${segment(source)}/${segment(id)}`), signal);

      return details.manga;
    } catch (error) {
      if (error instanceof HttpErrorResponse && error.status === 404 && error.error?.code === 'LIBRARY_NOT_FOUND') {
        return undefined;
      }

      throw error;
    }
  }

  /** Resolves a route identity (canonical or alias) to the current library entry. */
  resolve(source: string, id: string, signal?: AbortSignal) {
    return request(this.http.get<Details>(`api/library/resolve?source=${segment(source)}&id=${segment(id)}`), signal);
  }

  remove(libraryId: string) {
    return request(this.http.delete<void>(`api/library/entries/${segment(libraryId)}`));
  }

  affectedAccounts(libraryId: string) {
    return request(this.http.get<{ count: number }>(`api/library/entries/${segment(libraryId)}/affected-accounts`));
  }

  refresh(libraryId: string, expectedBindingRevision: number, part: RefreshPart = 'ALL') {
    return request(
      this.http.post<Details>(`api/library/entries/${segment(libraryId)}/details`, {
        expectedBindingRevision,
        part,
      }),
    );
  }

  revalidateChapters(libraryId: string, expectedBindingRevision: number, signal: AbortSignal) {
    return request(
      this.http.post<Details>(`api/library/entries/${segment(libraryId)}/details`, {
        expectedBindingRevision,
        ifChaptersStale: true,
      }),
      signal,
    );
  }

  /** Obtains the stored cover again from the source; a failure keeps the previous cover. */
  refreshCover(libraryId: string) {
    return request(this.http.post<{ coverUrl: string }>(`api/library/entries/${segment(libraryId)}/cover/refresh`, {}));
  }

  /** Stores [file] as the cover of the work; anything refused or interrupted keeps the previous one. */
  uploadCover(libraryId: string, file: Blob) {
    return request(this.http.put<{ coverUrl: string }>(`api/library/entries/${segment(libraryId)}/cover`, file));
  }

  /** Saves what a person chose for the work, unless another edit came first (`STALE_WORK_METADATA`). */
  editMetadata(libraryId: string, edit: WorkMetadataEdit) {
    return request(this.http.put<Details>(`api/library/entries/${segment(libraryId)}/metadata`, edit));
  }

  migrationTargets(libraryId: string) {
    return request(this.http.get<Source[]>(`api/library/entries/${segment(libraryId)}/migration/targets`));
  }

  /**
   * Binds the work to [mangaId] of [sourceId], a result of the catalog search. Without
   * [keepDownloads] its downloaded chapters are deleted once the migration commits; without
   * [useSourceTitle], [useSourceCover] or [useSourceDescription] the work keeps its current one.
   */
  confirmMigration(
    libraryId: string,
    expectedBindingRevision: number,
    sourceId: string,
    mangaId: string,
    options: { keepDownloads: boolean; useSourceTitle: boolean; useSourceCover: boolean; useSourceDescription: boolean },
  ) {
    return request(
      this.http.post<Details>(`api/library/entries/${segment(libraryId)}/migration/confirm`, {
        expectedBindingRevision,
        sourceId,
        mangaId,
        ...options,
      }),
    );
  }
}
import type { ChapterStatus } from './chapter-status.models.js';
