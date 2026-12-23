import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { CheckRun } from './automation.models.js';
import { request } from './http-request.js';
import type { UpdateErrorsFilter, UpdateErrorsPage } from './library-update-errors.models.js';

/** The library works with a failed chapter check, for curators and administrators. */
@Injectable({ providedIn: 'root' })
export class LibraryUpdateErrorsApi {
  private readonly http = inject(HttpClient);

  /** Up to [limit] works that pass [filter], after the page [cursor] names. */
  page(filter: UpdateErrorsFilter, cursor: string | null, limit: number, signal?: AbortSignal) {
    const params = new HttpParams({
      fromObject: { statuses: filter.statuses.join(','), hideNsfw: filter.hideNsfw, limit, ...(cursor === null ? {} : { cursor }) },
    });

    return request(this.http.get<UpdateErrorsPage>('api/library/update-errors', { params }), signal);
  }

  /** How many works failed, whatever the filters. */
  count() {
    return request(this.http.get<{ total: number }>('api/library/update-errors/count'));
  }

  /** Checks the works that pass [filter] again in one run; 409 `CHECK_ALREADY_RUNNING` while another is in progress. */
  retryAll(filter: UpdateErrorsFilter) {
    return request(this.http.post<CheckRun>('api/library/update-errors/retry', filter));
  }

  /** Checks one work again. */
  retry(libraryId: string) {
    return request(this.http.post<CheckRun>('api/library/update-errors/retry', { libraryId }));
  }

  /** Forgets the failures up to [asOf] of the works that pass [filter]. */
  clear(filter: UpdateErrorsFilter, asOf: number) {
    return request(this.http.post<{ cleared: number }>('api/library/update-errors/clear', { ...filter, asOf }));
  }
}
