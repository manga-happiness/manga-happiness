import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import type { LibraryFilters, LibraryFilterSnapshot } from './library-filters.models.js';
import { request } from './http-request.js';

@Injectable({ providedIn: 'root' })
export class LibraryFiltersApi {
  private readonly http = inject(HttpClient);

  filters(personal: boolean) {
    return request(this.http.get<LibraryFilterSnapshot>(this.path(personal)));
  }

  save(personal: boolean, changes: Partial<LibraryFilters>) {
    return request(this.http.patch<LibraryFilterSnapshot>(this.path(personal), changes));
  }

  private path(personal: boolean) {
    return personal ? 'api/me/library/filters' : 'api/library/filters';
  }
}
